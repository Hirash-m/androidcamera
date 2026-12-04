package ir.motioncam;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Size;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.CameraState;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.resolutionselector.AspectRatioStrategy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleService;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MonitorService extends LifecycleService {
    static volatile boolean previewRequested;
    static volatile android.graphics.Bitmap preview;
    static volatile boolean active;
    static volatile boolean monitoring;
    static volatile long countdown;
    private final LiveFrames liveFrames = new LiveFrames();
    private RelayClient relay;
    private android.media.ToneGenerator siren;
    private long lastSiren = -3000;
    private RelayClient clipDestination;
    private final Object liveLock = new Object();
    public static final String PREVIEW = "ir.motioncam.PREVIEW";
    public static final String STOP_PREVIEW = "ir.motioncam.STOP_PREVIEW";
    private final ArmDelay armDelay = new ArmDelay();
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean encodingFrame = new AtomicBoolean();
    private volatile LiveServer liveServer;
    private PublicAddress publicAddress;
    private long lastPreviewAt, lastStreamAt, lastUiTick;
    private boolean cameraReady;
    private android.content.SharedPreferences settings;
    private SmsAlerts sms;
    private long lastSpaceCheck;
    private long clipStarted;
    public static final String STOP = "ir.motioncam.STOP";
    private static final String CHANNEL = "monitor";
    private static final int NOTIFICATION = 1;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService analysisExecutor = Executors.newSingleThreadExecutor();
    private final EventWindow events = new EventWindow();
    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private FrameAnalyzer analyzer;
    private volatile FrameRecorder recording;
    private File pendingClip;
    private PowerManager.WakeLock wakeLock;
    private boolean started, finishing;
    private volatile boolean closing, destroyed;
    private boolean cameraProviderRetried;
    private boolean diagnostic;
    private String finalMessage = "پایش متوقف است";

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        String action = intent == null ? PREVIEW : intent.getAction();
        if (STOP.equals(action)) { stopMonitoring("پایش متوقف است"); return START_NOT_STICKY; }
        if (STOP_PREVIEW.equals(action)) { if (!monitoring) stopMonitoring("پیش‌نمایش متوقف است"); return START_NOT_STICKY; }
        if (closing) return START_NOT_STICKY;
        boolean previewOnly = PREVIEW.equals(action);
        if (previewOnly && !monitoring) getSharedPreferences("state", MODE_PRIVATE).edit()
                .putString("streamStatus", "پخش زنده متوقف است").remove("publicUrl").remove("localUrls").apply();
        if (started) {
            if (!previewOnly && !monitoring) try { beginMonitoring(); } catch (Exception e) { fail(e); }
            return START_NOT_STICKY;
        }
        started = true;
        active = true;
        settings = getSharedPreferences("settings", MODE_PRIVATE);
        sms = new SmsAlerts(this);
        events.setTailSeconds(settings.getInt("tailSeconds", 10));
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("مجوز دوربین داده نشده است");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(new NotificationChannel(CHANNEL, "پایش دوربین", NotificationManager.IMPORTANCE_LOW));
            Notification notification = notification("در حال آماده‌سازی دوربین");
            int types = Build.VERSION.SDK_INT >= 30 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA : 0;
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification, types);
            else startForeground(NOTIFICATION, notification);
            if (previewOnly && !previewRequested) {
                stopMonitoring("پیش‌نمایش متوقف است");
                return START_NOT_STICKY;
            }
            wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "motioncam:monitor");
            wakeLock.acquire();
            publish("در حال آماده‌سازی دوربین");
            if (!previewOnly) beginMonitoring();
            openCamera();
        } catch (Exception error) { fail(error); }
        return START_NOT_STICKY;
    }

    private void beginMonitoring() {
        int types = Build.VERSION.SDK_INT >= 30 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA : 0;
        if (settings.getBoolean("audio", true) && !settings.getBoolean("diagnostic", false)) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw new SecurityException("مجوز میکروفن لازم است");
            if (Build.VERSION.SDK_INT >= 30) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification("آماده‌سازی پایش"), types);
        monitoring = true;
        if (cameraReady) startCountdown();
        if (settings.getBoolean("streamEnabled", false)) startLiveServer();
        if (settings.getBoolean("relayEnabled", false)) {
            relay = new RelayClient(this, liveFrames, () -> handler.post(() -> events.setTailSeconds(settings.getInt("tailSeconds", 10))));
            relay.start();
        }
    }

    private void startCountdown() {
        armDelay.start(SystemClock.elapsedRealtime(), settings.getInt("armSeconds", 15));
        countdown = armDelay.remainingSeconds(SystemClock.elapsedRealtime());
    }

    private void startLiveServer() {
        getSharedPreferences("state", MODE_PRIVATE).edit().putString("streamStatus", "در حال راه‌اندازی سرور پخش زنده…").apply();
        try { publicAddress = new PublicAddress(this); }
        catch (Exception e) { getSharedPreferences("state", MODE_PRIVATE).edit().putString("streamStatus", "استعلام IP در دسترس نیست").apply(); }
        networkExecutor.execute(() -> {
            try {
                String user = settings.getString("streamUser", ""), hash = settings.getString("streamHash", ""), salt = settings.getString("streamSalt", "");
                if (user.isEmpty() || hash.isEmpty() || salt.isEmpty())
                    throw new IllegalStateException("ابتدا نام کاربری و رمز پخش زنده را ذخیره کنید");
                int port = settings.getInt("streamPort", 8443);
                LiveServer server = new LiveServer(StreamTls.context().getServerSocketFactory(), port, liveFrames, user, salt, hash);
                String localUrls = PublicAddress.localAddresses(server.port());
                String fingerprint = StreamTls.fingerprint();
                synchronized (liveLock) {
                    if (closing || destroyed) { server.close(); return; }
                    liveServer = server;
                }
                handler.post(() -> {
                    if (closing || destroyed) return;
                    getSharedPreferences("state", MODE_PRIVATE).edit()
                            .putString("streamStatus", "آمادهٔ اتصال روی پورت " + server.port() + " (تصویر فقط هنگام تماشا ارسال می‌شود)")
                            .putString("localUrls", localUrls).putString("tlsFingerprint", fingerprint).apply();
                });
            } catch (Exception e) {
                getSharedPreferences("state", MODE_PRIVATE).edit().putString("streamStatus", "پخش زنده آماده نشد: " + e.getMessage()).apply();
            }
        });
    }

    private String publicUrl() {
        if (liveServer == null || publicAddress == null) return "";
        String ip = publicAddress.current();
        return ip.isEmpty() ? "" : "https://" + ip + ":" + settings.getInt("streamPort", 8443);
    }

    private void openCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            if (closing || destroyed) return;
            try {
                provider = future.get();
                boolean front = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("front", false);
                diagnostic = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("diagnostic", false);
                CameraSelector selector = front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA;
                if (!provider.hasCamera(selector)) {
                    if (!cameraProviderRetried) {
                        cameraProviderRetried = true;
                        publish("در حال بازیابی دوربین…");
                        ListenableFuture<Void> reset = provider.shutdownAsync();
                        provider = null;
                        reset.addListener(() -> {
                            if (closing || destroyed) return;
                            try { reset.get(); openCamera(); }
                            catch (Exception error) { fail(error); }
                        }, ContextCompat.getMainExecutor(this));
                        return;
                    }
                    throw new IllegalStateException("دوربین انتخاب‌شده در دسترس نیست؛ دوربین دیگر را امتحان کنید");
                }
                boolean wide = settings.getBoolean("wideCamera", true);
                ResolutionSelector resolution = new ResolutionSelector.Builder()
                        .setAspectRatioStrategy(wide ? AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY : AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(new ResolutionStrategy(wide ? new Size(1280, 720) : new Size(960, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build();
                analysis = new ImageAnalysis.Builder().setResolutionSelector(resolution)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build();
                double threshold = Math.max(1, Math.min(200, settings.getInt("thresholdTenths", settings.getInt("threshold", 8) * 10))) / 1000.0;
                analyzer = new FrameAnalyzer(threshold,
                        getSharedPreferences("settings", MODE_PRIVATE).getBoolean("faces", true),
                        ContextCompat.getMainExecutor(this), new FrameAnalyzer.Listener() {
                    @Override public void onEvent(long time) {
                        if (closing || destroyed || !monitoring || !armDelay.allows(time)) return;
                        if (diagnostic) {
                            publish("آزمایش دوربین فعال؛ حرکت تشخیص داده شد (بدون ضبط)");
                            return;
                        }
                        events.trigger(time);
                        if (relay != null) relay.motionDetected(time);
                        if (settings.getBoolean("siren", false) && time - lastSiren >= 3000) {
                            try {
                                if (siren == null) siren = new android.media.ToneGenerator(android.media.AudioManager.STREAM_ALARM, 95);
                                siren.startTone(android.media.ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 2500);
                                lastSiren = time;
                            } catch (RuntimeException ignored) { }
                        }
                        String url = publicUrl();
                        sms.onMotion(url, settings.getBoolean("streamEnabled", false));
                        if (recording == null && !finishing && events.active(SystemClock.elapsedRealtime())) startClip();
                    }
                    @Override public void onFrame(androidx.camera.core.ImageProxy frame) throws Exception {
                        FrameRecorder current = recording;
                        if (current != null) current.addFrame(frame);
                        long now = SystemClock.elapsedRealtime();
                        int fps = Math.max(1, Math.min(10, settings.getInt("streamFps", 4)));
                        boolean localDue = previewRequested && now - lastPreviewAt >= 200;
                        boolean remoteDue = liveFrames.viewers() > 0 && now - lastStreamAt >= 1000 / fps
                                && encodingFrame.compareAndSet(false, true);
                        if (!localDue && !remoteDue) return;
                        if (localDue) lastPreviewAt = now;
                        if (remoteDue) lastStreamAt = now;
                        android.graphics.Bitmap image;
                        try { image = FrameImages.upright(frame, remoteDue ? Math.max(320, Math.min(1280, settings.getInt("streamEdge", 960))) : 720); }
                        catch (Exception e) { if (remoteDue) encodingFrame.set(false); throw e; }
                        if (localDue) preview = image;
                        if (remoteDue) {
                            final boolean displayed = localDue;
                            try {
                                imageExecutor.execute(() -> {
                                    try {
                                        if (liveFrames.viewers() > 0) {
                                            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                                            int quality = Math.max(30, Math.min(90, settings.getInt("streamQuality", 70)));
                                            if (image.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, bytes)) liveFrames.publish(bytes.toByteArray());
                                        }
                                    } finally { if (!displayed) image.recycle(); encodingFrame.set(false); }
                                });
                            } catch (java.util.concurrent.RejectedExecutionException e) {
                                if (!displayed) image.recycle(); encodingFrame.set(false);
                            }
                        }
                    }
                    @Override public void onFailure(Exception error) { fail(error); }
                }, settings);
                analysis.setAnalyzer(analysisExecutor, analyzer);
                Camera camera = provider.bindToLifecycle(this, selector, analysis);
                camera.getCameraInfo().getCameraState().observe(this, state -> {
                    CameraState.StateError error = state.getError();
                    if (error != null && !closing) fail(new IllegalStateException("دوربین قطع یا توسط برنامهٔ دیگری اشغال شد (" + error.getCode() + ")"));
                });
                if (closing) return;
                cameraReady = true;
                if (monitoring) startCountdown();
                publish(monitoring ? "در حال آماده‌سازی پایش" : "پیش‌نمایش؛ ضبط و پیامک خاموش است");
                handler.post(tick);
            } catch (Exception error) { fail(error); }
        }, ContextCompat.getMainExecutor(this));
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (closing || destroyed) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastUiTick >= 1000) {
                lastUiTick = now;
                long previous = countdown;
                countdown = monitoring ? armDelay.remainingSeconds(now) : 0;
                if (monitoring && countdown > 0) publish("فرصت خروج: " + countdown + " ثانیه؛ ضبط و هشدار خاموش است");
                else if (monitoring && (previous > 0 || (!finishing && recording == null)))
                    publish(diagnostic ? "آزمایش دوربین؛ بدون ضبط و پیامک" : "پایش فعال؛ منتظر حرکت");
                String url = publicUrl();
                getSharedPreferences("state", MODE_PRIVATE).edit().putString("publicUrl", url).apply();
                if (liveServer != null) {
                    getSharedPreferences("state", MODE_PRIVATE).edit()
                            .putString("localUrls", PublicAddress.localAddresses(liveServer.port())).apply();
                }
                sms.onAddressReady(url);
            }
            if (SystemClock.elapsedRealtime() - lastSpaceCheck > 5000) {
                lastSpaceCheck = SystemClock.elapsedRealtime();
                if (monitoring && armDelay.allows(now) && !diagnostic && !ClipStore.ensureSpace(MonitorService.this)) {
                    stopMonitoring("پایش متوقف شد؛ فضای آزاد از حد تنظیم‌شده کمتر است"); return;
                }
            }
            if (recording != null && !finishing) {
                if (ClipStore.directory(MonitorService.this).getUsableSpace() < 100L * 1024 * 1024) {
                    stopMonitoring("پایش متوقف شد؛ فضای ذخیره‌سازی کافی نیست"); return;
                }
                if (!events.active(SystemClock.elapsedRealtime()) || SystemClock.elapsedRealtime() - clipStarted >= Math.min(relay == null ? Integer.MAX_VALUE : 3, settings.getInt("maxClipSeconds", 60)) * 1000L) {
                    finishing = true;
                    publish("در حال ذخیرهٔ کلیپ");
                    finishRecording();
                }
            }
            handler.postDelayed(this, 250);
        }
    };

    private void startClip() {
        if (closing || destroyed) return;
        try {
            pendingClip = ClipStore.create(this);
            clipDestination = relay;
            recording = new FrameRecorder(pendingClip, settings.getInt("fps", 15), settings.getBoolean("audio", true));
            clipStarted = SystemClock.elapsedRealtime();
            publish("در حال ضبط؛ توقف " + settings.getInt("tailSeconds", 10) + " ثانیه بعد از آخرین حرکت");
        } catch (Exception error) { fail(error); }
    }

    private void finishRecording() {
        FrameRecorder current = recording;
        File pending = pendingClip;
        RelayClient destination = clipDestination;
        recording = null;
        pendingClip = null;
        if (current == null) { if (closing) shutdown(); return; }
        analysisExecutor.execute(() -> {
            Exception failure = null;
            try {
                current.finish();
                File saved = new File(pending.getParentFile(), pending.getName().replace(".pending", ".mp4"));
                if (!pending.renameTo(saved)) throw new java.io.IOException("نام‌گذاری کلیپ انجام نشد؛ فایل موقت حفظ شد");
                if (destination != null) destination.enqueue(saved);
            } catch (Exception error) {
                failure = error;
                if (pending.length() == 0) pending.delete();
            }
            Exception result = failure;
            handler.post(() -> {
                finishing = false;
                if (destroyed) return;
                if (result != null) { fail(result); return; }
                if (closing) { shutdown(); return; }
                if (events.active(SystemClock.elapsedRealtime())) startClip();
                else publish("پایش فعال؛ منتظر حرکت یا ورود چهره");
            });
        });
    }

    private void fail(Exception error) {
        stopMonitoring("خطا: " + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
    }

    private void stopMonitoring(String message) {
        if (destroyed) return;
        finalMessage = message;
        closing = true;
        armDelay.cancel();
        countdown = 0;
        if (relay != null) { relay.close(); relay = null; }
        synchronized (liveLock) { if (liveServer != null) { liveServer.close(); liveServer = null; } }
        if (publicAddress != null) { publicAddress.close(); publicAddress = null; }
        events.reset();
        handler.removeCallbacks(tick);
        if (analysis != null) analysis.clearAnalyzer();
        if (recording != null) {
            publish("در حال ذخیره و توقف…");
            if (!finishing) { finishing = true; finishRecording(); }
        } else if (!finishing) shutdown();
    }

    private void shutdown() {
        getSharedPreferences("state", MODE_PRIVATE).edit().putString("status", finalMessage).putBoolean("running", false).apply();
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        stopSelf();
    }

    private void publish(String message) {
        getSharedPreferences("state", MODE_PRIVATE).edit().putString("status", message).putBoolean("running", true).apply();
        if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(this,
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(message));
        }
    }

    private Notification notification(String message) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, MonitorService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_camera)
                .setContentTitle("دوربین حرکت فعال است").setContentText(message).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true).addAction(android.R.drawable.ic_media_pause, "توقف پایش", stop).build();
    }

    @Override public void onDestroy() {
        if (siren != null) siren.release();
        destroyed = true;
        active = false;
        monitoring = false;
        countdown = 0;
        if (relay != null) { relay.close(); relay = null; }
        synchronized (liveLock) { if (liveServer != null) { liveServer.close(); liveServer = null; } }
        if (publicAddress != null) publicAddress.close();
        networkExecutor.shutdownNow();
        imageExecutor.shutdown();
        getSharedPreferences("state", MODE_PRIVATE).edit().putString("streamStatus", "پخش زنده متوقف است").remove("publicUrl").remove("localUrls").apply();
        preview = null;
        if (sms != null) sms.close();
        handler.removeCallbacksAndMessages(null);
        if (analysis != null) analysis.clearAnalyzer();
        if (recording != null) {
            FrameRecorder abandoned = recording;
            recording = null;
            analysisExecutor.execute(abandoned::release);
        }
        if (provider != null && analysis != null) provider.unbind(analysis);
        if (analyzer != null) analyzer.close();
        analysisExecutor.shutdown();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        getSharedPreferences("state", MODE_PRIVATE).edit().putBoolean("running", false).putString("status", finalMessage).apply();
        super.onDestroy();
    }
}
