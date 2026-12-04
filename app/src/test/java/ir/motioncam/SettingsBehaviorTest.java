package ir.motioncam;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class SettingsBehaviorTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    @Test public void configurableTailAndBounds() {
        EventWindow w = new EventWindow(); w.setTailSeconds(30); w.trigger(100);
        assertTrue(w.active(30099)); assertFalse(w.active(30100));
        w.setTailSeconds(-1); assertFalse(w.active(3100));
    }
    @Test public void regionCoordinatesFollowEveryCameraRotation() {
        assertArrayEquals(new float[]{.2f,.3f},DetectionRegion.toSensor(.2f,.3f,0),.0001f);
        assertArrayEquals(new float[]{.3f,.8f},DetectionRegion.toSensor(.2f,.3f,90),.0001f);
        assertArrayEquals(new float[]{.8f,.7f},DetectionRegion.toSensor(.2f,.3f,180),.0001f);
        assertArrayEquals(new float[]{.7f,.2f},DetectionRegion.toSensor(.2f,.3f,270),.0001f);
    }
    @Test public void backwardsDragAndTinyRegionsAreValid() {
        DetectionRegion r=new DetectionRegion(.8f,.9f,.2f,.1f);
        assertTrue(r.contains(.5f,.5f)); assertFalse(r.contains(.1f,.5f));
        r=new DetectionRegion(1,1,1,1); assertEquals(1,r.right,.0001); assertTrue(r.right>r.left);
    }
    @Test public void cleanupOldestOnlyAndNeverPending() throws Exception {
        File oldest=temp.newFile("old.mp4"), newest=temp.newFile("new.mp4"), pending=temp.newFile("active.pending"), audio=temp.newFile("active.pending.audio");
        oldest.setLastModified(1000); newest.setLastModified(2000);
        assertTrue(ClipRetention.ensure(temp.getRoot(),100,true,()->oldest.exists()?0:100));
        assertFalse(oldest.exists()); assertTrue(newest.exists()); assertTrue(pending.exists()); assertTrue(audio.exists());
    }
    @Test public void cleanupDisabledAndInsufficientSpace() throws Exception {
        File clip=temp.newFile("clip.mp4");
        assertFalse(ClipRetention.ensure(temp.getRoot(),100,false,()->0)); assertTrue(clip.exists());
        assertFalse(ClipRetention.ensure(temp.getRoot(),100,true,()->0)); assertFalse(clip.exists());
    }
    @Test public void enoughSpacePreservesVideos() throws Exception {
        File clip=temp.newFile("clip.mp4"); assertTrue(ClipRetention.ensure(temp.getRoot(),100,true,()->200)); assertTrue(clip.exists());
    }
    @Test public void numbersNormalizePersianDigitsAndRemoveDuplicates() {
        assertEquals(java.util.Arrays.asList("09123456789","+989123456789"),SmsAlerts.numbers("۰۹۱۲۳۴۵۶۷۸۹\n09123456789،+989123456789"));
    }
    @Test(expected=IllegalArgumentException.class) public void invalidPhoneIsRejected() { SmsAlerts.numbers("123abc"); }
    @Test public void previewKeepsCameraAspectAndCapsTallFrames() {
        assertEquals(225,PreviewGeometry.height(400,16,9,700));
        assertEquals(300,PreviewGeometry.height(400,4,3,700));
        assertEquals(700,PreviewGeometry.height(400,9,16,700));
    }
    @Test public void armingDoesNotAcceptEventsBeforeCountdownFinishes() {
        ArmDelay arm = new ArmDelay(); arm.start(1000, 15);
        assertFalse(arm.allows(15999)); assertTrue(arm.allows(16000));
        assertEquals(1,arm.remainingSeconds(15999)); arm.cancel(); assertFalse(arm.allows(999999));
    }
}
