package ir.motioncam;

import android.os.SystemClock;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

final class FrameAnalyzer implements ImageAnalysis.Analyzer {
    interface Listener { void onEvent(long time); void onFrame(ImageProxy frame) throws Exception; void onFailure(Exception error); }
    private MotionDetector motion;
    private double sensitivity;
    private String regionKey = "";
    private final FaceDetector faces = FaceDetection.getClient(new FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).setMinFaceSize(0.15f).build());
    private final Executor main;
    private final Listener listener;
    private final boolean detectFaces;
    private final AtomicBoolean closed = new AtomicBoolean();
    private long lastFrame = -1;
    private long startedAt = -1;
    private long lastFaceSeen = -1;
    private boolean facePresent;
    private int failures;
    private final android.content.SharedPreferences settings;

    FrameAnalyzer(double sensitivity, boolean detectFaces, Executor main, Listener listener, android.content.SharedPreferences settings) {
        this.settings = settings;
        this.sensitivity = sensitivity;
        this.motion = new MotionDetector(sensitivity);
        this.detectFaces = detectFaces;
        this.main = main;
        this.listener = listener;
    }

    @Override
    @androidx.camera.core.ExperimentalGetImage
    public void analyze(ImageProxy frame) {
        long now = SystemClock.elapsedRealtime();
        if (closed.get()) { frame.close(); return; }
        try { listener.onFrame(frame); }
        catch (Exception error) {
            frame.close();
            main.execute(() -> { if (!closed.get()) listener.onFailure(error); });
            return;
        }
        if (lastFrame >= 0 && now - lastFrame < 1000 / Math.max(1, settings.getInt("analysisFps", 5))) { frame.close(); return; }
        lastFrame = now;
        double configured = Math.max(1, Math.min(200, settings.getInt("thresholdTenths", settings.getInt("threshold", 8) * 10))) / 1000.0;
        if (configured != sensitivity) { sensitivity = configured; motion = new MotionDetector(sensitivity); startedAt = now; }
        if (startedAt < 0) startedAt = now;
        try {
            ImageProxy.PlaneProxy plane = frame.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int base = buffer.position();
            DetectionRegion region = new DetectionRegion(settings.getFloat("left", 0), settings.getFloat("top", 0), settings.getFloat("right", 1), settings.getFloat("bottom", 1));
            int rotation = frame.getImageInfo().getRotationDegrees();
            String key = region.left+":"+region.top+":"+region.right+":"+region.bottom+":"+rotation;
            if (!key.equals(regionKey)) {
                regionKey = key; motion = new MotionDetector(sensitivity); startedAt = now;
                facePresent = false; lastFaceSeen = -1;
            }
            boolean warming = now - startedAt < 1500;
            float[] a = DetectionRegion.toSensor(region.left, region.top, rotation);
            float[] b = DetectionRegion.toSensor(region.right, region.bottom, rotation);
            int left = (int)(Math.min(a[0], b[0]) * frame.getWidth());
            int top = (int)(Math.min(a[1], b[1]) * frame.getHeight());
            int width = Math.max(1, (int)Math.ceil(Math.max(a[0], b[0]) * frame.getWidth()) - left);
            int height = Math.max(1, (int)Math.ceil(Math.max(a[1], b[1]) * frame.getHeight()) - top);
            boolean moved = motion.updatePlane(buffer.duplicate(), base + top * plane.getRowStride() + left * plane.getPixelStride(),
                    plane.getRowStride(), plane.getPixelStride(), width, height);
            if (moved && !warming) main.execute(() -> { if (!closed.get()) listener.onEvent(now); });
            if (!detectFaces || frame.getImage() == null) { frame.close(); return; }
            InputImage image = InputImage.fromMediaImage(frame.getImage(), frame.getImageInfo().getRotationDegrees());
            faces.process(image).addOnCompleteListener(main, task -> {
                try {
                    if (closed.get()) return;
                    if (!task.isSuccessful()) {
                        if (++failures >= 5) listener.onFailure(new IllegalStateException("تشخیص چهره در دسترس نیست", task.getException()));
                        return;
                    }
                    failures = 0;
                    int uprightW = rotation % 180 == 0 ? frame.getWidth() : frame.getHeight();
                    int uprightH = rotation % 180 == 0 ? frame.getHeight() : frame.getWidth();
                    boolean present = false;
                    for (com.google.mlkit.vision.face.Face face : task.getResult()) {
                        android.graphics.Rect box = face.getBoundingBox();
                        if (region.contains(box.exactCenterX()/uprightW, box.exactCenterY()/uprightH)) { present = true; break; }
                    }
                    if (present) {
                        if (!facePresent && !warming) listener.onEvent(now);
                        // Leave presence unlatched during camera warm-up.
                        if (!warming) facePresent = true;
                        lastFaceSeen = now;
                    } else if (lastFaceSeen >= 0 && now - lastFaceSeen > 1500) {
                        facePresent = false;
                    }
                } finally { frame.close(); }
            });
        } catch (Exception error) {
            frame.close();
            main.execute(() -> { if (!closed.get()) listener.onFailure(error); });
        }
    }
    void close() { closed.set(true); faces.close(); }
}
