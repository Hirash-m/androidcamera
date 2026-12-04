package ir.motioncam;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import static org.junit.Assert.*;

public class CompatibilityTest {
    @Test public void base64MatchesStandard() {
        for (String value : new String[]{"", "a", "ab", "abc", "admin:secret", "فارسی"}) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            String encoded = Base64.getEncoder().encodeToString(bytes);
            assertEquals(encoded, CompatBase64.encode(bytes));
            assertArrayEquals(bytes, CompatBase64.decode(encoded));
        }
    }
    @Test public void legacyPasswordDerivationMatchesExistingHashes() throws Exception {
        String salt = StreamAuth.salt();
        for (String password : new String[]{"strong-password", "رمزعبور۱۲۳"})
            assertEquals(StreamAuth.hash(password, salt), CompatBase64.encode(StreamAuth.legacyDerive(password, CompatBase64.decode(salt))));
    }
    @Test public void longDurationsAreNotCapped() {
        ArmDelay delay = new ArmDelay(); delay.start(1000, 3600);
        assertFalse(delay.allows(601000)); assertTrue(delay.allows(3601000));
        EventWindow window = new EventWindow(); window.setTailSeconds(3600); window.trigger(1000);
        assertTrue(window.active(121000)); assertFalse(window.active(3601000));
    }
}
