package ir.motioncam;

import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class StreamAuth {
    static String salt() { byte[] bytes=new byte[16]; new SecureRandom().nextBytes(bytes); return CompatBase64.encode(bytes); }
    static String hash(String password,String salt) throws GeneralSecurityException {
        PBEKeySpec spec=new PBEKeySpec(password.toCharArray(),CompatBase64.decode(salt),120000,256);
        try {
            try { return CompatBase64.encode(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded()); }
            catch (NoSuchAlgorithmException e) { return CompatBase64.encode(legacyDerive(password, CompatBase64.decode(salt))); }
        }
        finally { spec.clearPassword(); }
    }
    static byte[] legacyDerive(String password, byte[] salt) throws GeneralSecurityException {
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(password.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] block = java.util.Arrays.copyOf(salt, salt.length + 4);
        block[block.length - 1] = 1;
        byte[] u = mac.doFinal(block), result = u.clone();
        for (int i = 1; i < 120000; i++) {
            u = mac.doFinal(u);
            for (int j = 0; j < result.length; j++) result[j] ^= u[j];
        }
        return result;
    }
    static boolean accepts(String header,String username,String salt,String hash) {
        if(header==null||!header.startsWith("Basic ")||header.length()>1024||username.isEmpty()||salt.isEmpty()||hash.isEmpty()) return false;
        try {
            String value=new String(CompatBase64.decode(header.substring(6)),StandardCharsets.UTF_8);
            int colon=value.indexOf(':'); if(colon<0) return false;
            if(!MessageDigest.isEqual(value.substring(0,colon).getBytes(StandardCharsets.UTF_8),username.getBytes(StandardCharsets.UTF_8))) return false;
            return MessageDigest.isEqual(hash(value.substring(colon+1),salt).getBytes(StandardCharsets.US_ASCII),hash.getBytes(StandardCharsets.US_ASCII));
        } catch(Exception e) { return false; }
    }
}
