package ir.motioncam;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class DetectionTest {
    @Test public void nativePlaneFindsThreeMovingPixelsOnlyAtHighSensitivity() {
        for (double threshold : new double[]{0.001, 0.08}) {
            MotionDetector detector = new MotionDetector(threshold);
            java.nio.ByteBuffer pixels = java.nio.ByteBuffer.allocate(328 * 240);
            for (int frame = 0; frame < 5; frame++) {
                for (int x = 0; x < 3; x++) pixels.put(42 * 328 + 51 + frame * 3 + x, (byte)32);
                boolean detected = detector.updatePlane(pixels, 0, 328, 1, 320, 240);
                assertEquals(frame >= 2 && threshold == 0.001, detected);
            }
        }
    }
    @Test public void startsOnEventAndStopsExactlyTenSecondsLater() {
        EventWindow window = new EventWindow();
        assertFalse(window.active(0));
        window.trigger(1000);
        assertTrue(window.active(1000));
        assertTrue(window.active(10999));
        assertFalse(window.active(11000));
    }
    @Test public void eachEventExtendsTheTailAndNextEventStartsAgain() {
        EventWindow window = new EventWindow();
        window.trigger(1000); window.trigger(9000);
        assertTrue(window.active(18000)); assertFalse(window.active(19000));
        window.trigger(30000); assertTrue(window.active(30000));
        window.reset(); assertFalse(window.active(30001));
    }
    @Test public void stationaryImageAndUniformExposureDoNotTrigger() {
        MotionDetector detector = new MotionDetector(0.08);
        int[] image = new int[100]; Arrays.fill(image, 50);
        assertFalse(detector.update(image)); assertFalse(detector.update(image));
        Arrays.fill(image, 100); assertFalse(detector.update(image));
        Arrays.fill(image, 150); assertFalse(detector.update(image));
    }
    @Test public void sustainedLocalMotionTriggersButSingleFlashDoesNot() {
        MotionDetector detector = new MotionDetector(0.08);
        int[] image = new int[100]; Arrays.fill(image, 50);
        detector.update(image);
        Arrays.fill(image, 0, 20, 150); assertFalse(detector.update(image));
        Arrays.fill(image, 0, 20, 50); assertTrue(detector.update(image));
        assertFalse(detector.update(image));
    }
    @Test public void isolatedNoiseDoesNotTrigger() {
        MotionDetector detector = new MotionDetector(0.08);
        int[] image = new int[100]; detector.update(image);
        image[0] = 255; assertFalse(detector.update(image));
        image[0] = 0; assertFalse(detector.update(image));
    }
    @Test public void increasedSensitivityDetectsSmallDistantMovement() {
        MotionDetector sensitive = new MotionDetector(0.001);
        MotionDetector normal = new MotionDetector(0.08);
        int[] image = new int[1000]; sensitive.update(image); normal.update(image);
        image[0] = 255; assertFalse(sensitive.update(image)); assertFalse(normal.update(image));
        image[0] = 0; assertTrue(sensitive.update(image)); assertFalse(normal.update(image));
    }
}
