package ir.motioncam;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The camera initiates all connections; images are produced only while watched. */
final class RelayClient implements AutoCloseable {
    static boolean supportsProtocol(URL url) {
        return "http".equalsIgnoreCase(url.getProtocol()) || "https".equalsIgnoreCase(url.getProtocol());
    }
    static final Object SETTINGS_LOCK = new Object();
    private final SharedPreferences settings, state;
    private final Context context;
    private final SharedPreferences uploads;
    private final String baseUrl, deviceToken;
    private final ExecutorService archive = Executors.newSingleThreadExecutor();
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private android.media.MediaPlayer speaker;
    private final LiveFrames frames;
    private final Runnable settingsChanged;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private boolean joined;
    private volatile long motionTime = -10000;
    private volatile String motionId = "";
    void motionDetected(long time) {
        if (time - motionTime > 3500) motionId = java.util.UUID.randomUUID().toString();
        motionTime = time;
    }
    RelayClient(Context context, LiveFrames frames, Runnable settingsChanged) {
        settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        this.context = context.getApplicationContext();
        baseUrl = settings.getString("relayUrl", "").trim();
        deviceToken = settings.getString("relayToken", "").trim();
        uploads = context.getSharedPreferences("archive_" + java.util.UUID.nameUUIDFromBytes((baseUrl + "|" + deviceToken).getBytes(java.nio.charset.StandardCharsets.UTF_8)), Context.MODE_PRIVATE);
        state = context.getSharedPreferences("state", Context.MODE_PRIVATE);
        this.frames = frames;
        this.settingsChanged = settingsChanged;
    }
    void start() { worker.execute(this::run); archive.execute(this::sendArchive); }
    void enqueue(java.io.File saved) { uploads.edit().putBoolean(saved.getName(), true).commit(); }
    private void sendArchive() {
        while (!closed) {
            try {
                java.util.TreeSet<String> names = new java.util.TreeSet<>(uploads.getAll().keySet());
                for (String name : names) {
                    if (closed) return;
                    java.io.File file = new java.io.File(ClipStore.directory(context), name);
                    if (file.exists()) {
                        HttpURLConnection c = connection("/api/device/clips/" + name);
                        try {
                            c.setRequestMethod("POST"); c.setDoOutput(true); c.setFixedLengthStreamingMode(file.length());
                            c.setRequestProperty("Content-Type", "video/mp4");
                            try (InputStream in = new java.io.FileInputStream(file); java.io.OutputStream out = c.getOutputStream()) {
                                byte[] block = new byte[32768]; int count;
                                while ((count = in.read(block)) != -1) out.write(block, 0, count);
                            }
                            if (c.getResponseCode() != 204) throw new IOException("HTTP " + c.getResponseCode());
                        } finally { c.disconnect(); }
                    }
                    uploads.edit().remove(name).apply();
                }
                Thread.sleep(400);
            } catch (Exception error) {
                if (!closed) status("ارسال آرشیو در انتظار تلاش مجدد: " + error.getMessage());
                try { Thread.sleep(4000); } catch (InterruptedException interrupted) { return; }
            }
        }
    }
    private void receiveVoice() throws IOException {
        HttpURLConnection c = connection("/api/device/voice");
        try {
            if (c.getResponseCode()!=200) return;
            int length=c.getContentLength(); if(length<=0 || length>262144) return;
            java.io.File file=java.io.File.createTempFile("voice", ".audio", context.getCacheDir());
            try {
                try(InputStream in=c.getInputStream(); java.io.FileOutputStream out=new java.io.FileOutputStream(file)){
                    byte[] block=new byte[4096]; int left=length;
                    while(left>0){int n=in.read(block,0,Math.min(left,block.length)); if(n<0) throw new IOException(); out.write(block,0,n); left-=n;}
                }
                main.post(()->{
                    try {
                        if (closed) return;
                        if(speaker!=null) speaker.release();
                        speaker=new android.media.MediaPlayer();
                        speaker.setDataSource(file.getPath()); speaker.setOnPreparedListener(android.media.MediaPlayer::start);
                        speaker.prepareAsync();
                    } catch(Exception error){status("پخش پیام صوتی انجام نشد");}
                    finally {file.delete();}
                });
            } catch(IOException error){file.delete(); throw error;}
        } finally {c.disconnect();}
    }
    private void status(String text) { state.edit().putString("relayStatus", text).apply(); }
    private HttpURLConnection connection(String path) throws IOException {
        String base = baseUrl;
        String token = deviceToken;
        URL url = new URL(base + path);
        if (!RelayClient.supportsProtocol(url) || url.getUserInfo() != null || token.isEmpty()) throw new IOException("آدرس HTTP یا HTTPS و کلید دوربین را بررسی کنید");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(5000); c.setReadTimeout(5000); c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }
    private JSONObject poll() throws Exception {
        int threshold = settings.getInt("thresholdTenths", settings.getInt("threshold", 8) * 10);
        int tail = settings.getInt("tailSeconds", 10);
        String path = "/api/device/poll?allow=" + (settings.getBoolean("relayAllowSettings", false) ? "1" : "0")
                + "&threshold=" + threshold + "&tail=" + tail + "&ack=" + settings.getInt("relayAck", 0) + "&epoch=" + settings.getLong("relayConsentEpoch", 0);
        if (android.os.SystemClock.elapsedRealtime() - motionTime < 10000) path += "&motion=" + motionId;
        HttpURLConnection c = connection(path);
        try {
            if (c.getResponseCode() != 200) throw new IOException("پاسخ سرور: " + c.getResponseCode());
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] data = new byte[1024]; int read;
                while ((read = in.read(data)) != -1) { if (out.size() + read > 16384) throw new IOException("پاسخ نامعتبر سرور"); out.write(data, 0, read); }
                return new JSONObject(out.toString("UTF-8"));
            }
        } finally { c.disconnect(); }
    }
    private void upload(byte[] jpeg) throws IOException {
        HttpURLConnection c = connection("/api/device/frame");
        try {
            c.setRequestMethod("POST"); c.setDoOutput(true); c.setRequestProperty("Content-Type", "image/jpeg"); c.setFixedLengthStreamingMode(jpeg.length);
            try (java.io.OutputStream out = c.getOutputStream()) { out.write(jpeg); }
            if (c.getResponseCode() != 204) throw new IOException("ارسال تصویر: " + c.getResponseCode());
        } finally { c.disconnect(); }
    }
    private synchronized void watching(boolean value) {
        if (value && !closed && !joined) { frames.join(); joined = true; }
        else if (!value && joined) { frames.leave(); joined = false; }
    }
    private void run() {
        long lastPoll = 0, sequence = -1;
        try {
            while (!closed) {
                try {
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - lastPoll >= 2000 || lastPoll == 0) {
                        long epochAtPoll = settings.getLong("relayConsentEpoch", 0);
                        JSONObject result = poll(); lastPoll = now;
                        if (closed) break;
                        String cameraName = result.optString("name", "").trim();
                        if (!cameraName.isEmpty() && cameraName.length() <= 80 && !cameraName.equals(settings.getString("cameraName", ""))) {
                            settings.edit().putString("cameraName", cameraName).apply();
                        }
                        synchronized (SETTINGS_LOCK) {
                        if (settings.getBoolean("relayAllowSettings", false) && settings.getLong("relayConsentEpoch", 0) == epochAtPoll && !result.isNull("threshold") && !result.isNull("tailSeconds")) {
                            int threshold = result.getInt("threshold"), tail = result.getInt("tailSeconds"), revision = result.getInt("revision");
                            if (threshold >= 1 && threshold <= 200 && tail >= 1 && tail <= 86400) {
                                settings.edit().putInt("thresholdTenths", threshold).putInt("tailSeconds", tail).putInt("relayAck", revision).apply();
                                settingsChanged.run();
                            }
                        }
                        }
                        watching(result.optBoolean("watching", false));
                        receiveVoice();
                        status(joined ? "متصل به سرور؛ در حال ارسال تصویر" : "متصل به سرور؛ بدون بیننده");
                    }
                    if (joined) { LiveFrames.Frame frame = frames.await(sequence); if (frame != null && !closed) { upload(frame.jpeg); sequence = frame.sequence; } }
                    else Thread.sleep(300);
                } catch (Exception error) {
                    watching(false); lastPoll = 0;
                    if (!closed) status("اتصال سرور برقرار نیست: " + error.getClass().getSimpleName());
                    try { Thread.sleep(3000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); break; }
                }
            }
        } finally { watching(false); status("اتصال سرور متوقف است"); }
    }
    @Override public void close() { closed = true; watching(false); worker.shutdownNow(); archive.shutdownNow(); main.post(()->{if(speaker!=null){speaker.release();speaker=null;}}); }
}
