import ir.motioncam.EventWindow;
import ir.motioncam.MotionDetector;
import java.util.Arrays;

public final class CoreChecks {
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        EventWindow window = new EventWindow();
        check(!window.active(0), "No recording before event");
        window.trigger(1000);
        check(window.active(1000), "Immediate start");
        check(window.active(10999), "Keep full tail");
        check(!window.active(11000), "Stop at ten seconds");
        window.trigger(20000); window.trigger(29000);
        check(window.active(38999), "Repeated motion extends tail");
        check(!window.active(39000), "Extended tail expires");
        window.trigger(50000);
        check(window.active(50000), "New event after idle");
        window.reset(); check(!window.active(50001), "Manual stop resets window");
        MotionDetector detector = new MotionDetector(0.08);
        int[] frame = new int[100]; Arrays.fill(frame, 50);
        check(!detector.update(frame), "First frame is baseline");
        check(!detector.update(frame), "Static scene");
        Arrays.fill(frame, 100); check(!detector.update(frame), "Uniform exposure change");
        frame[0] = 255; check(!detector.update(frame), "Isolated noise");
        frame[0] = 100; check(!detector.update(frame), "Noise return");
        Arrays.fill(frame, 0, 20, 200); check(!detector.update(frame), "First movement sample is debounced");
        Arrays.fill(frame, 0, 20, 100); check(detector.update(frame), "Sustained local movement triggers");
        check(!detector.update(frame), "Stationary again");
        check(!detector.update(new int[50]), "Resolution change resets baseline");
        System.out.println("PASS: " + checks + " core checks");
    }
}
