package ir.motioncam;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.math.BigInteger;
import java.net.Socket;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.Date;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;

final class StreamTls {
    private static final String ALIAS="motioncam-live-tls-v3";
    static SSLContext context() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if(!store.containsAlias(ALIAS)) {
            KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY|KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048).setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE,KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setCertificateSubject(new X500Principal("CN=Motion Camera"))
                    .setCertificateSerialNumber(new BigInteger(96,new SecureRandom()))
                    .setCertificateNotBefore(new Date(System.currentTimeMillis()-86400000L))
                    .setCertificateNotAfter(new Date(System.currentTimeMillis()+315360000000L)).build());
            generator.generateKeyPair();
        }
        PrivateKey key=(PrivateKey)store.getKey(ALIAS,null);
        X509Certificate cert=(X509Certificate)store.getCertificate(ALIAS);
        X509KeyManager manager=new X509KeyManager() {
            public String[] getClientAliases(String k,Principal[] i) { return null; }
            public String chooseClientAlias(String[] k,Principal[] i,Socket s) { return null; }
            public String[] getServerAliases(String k,Principal[] i) { return "RSA".equals(k)?new String[]{ALIAS}:null; }
            public String chooseServerAlias(String k,Principal[] i,Socket s) { return "RSA".equals(k)?ALIAS:null; }
            public X509Certificate[] getCertificateChain(String alias) { return ALIAS.equals(alias)?new X509Certificate[]{cert}:null; }
            public PrivateKey getPrivateKey(String alias) { return ALIAS.equals(alias)?key:null; }
        };
        SSLContext context=SSLContext.getInstance("TLSv1.2"); context.init(new KeyManager[]{manager},null,new SecureRandom()); return context;
    }
    static String fingerprint() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if(!store.containsAlias(ALIAS)) return "پس از شروع پایش ساخته می‌شود";
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(store.getCertificate(ALIAS).getEncoded());
        StringBuilder out=new StringBuilder(); for(byte b:digest) { if(out.length()>0) out.append(':'); out.append(String.format(java.util.Locale.US,"%02X",b&255)); } return out.toString();
    }
}
