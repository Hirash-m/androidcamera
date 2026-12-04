package ir.motioncam;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import javax.net.ssl.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class LiveServerTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void tlsAuthenticationAndOnDemandFrames() throws Exception {
        File keystore = new File(temp.getRoot(), "test-only.p12");
        File keytool = new File(System.getProperty("java.home"), "bin/keytool" + (System.getProperty("os.name").startsWith("Windows") ? ".exe" : ""));
        Process tool = new ProcessBuilder(keytool.getAbsolutePath(), "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost", "-validity", "1", "-storetype", "PKCS12", "-keystore", keystore.getAbsolutePath(), "-storepass", "testpass", "-keypass", "testpass", "-noprompt").redirectErrorStream(true).start();
        byte[] output = tool.getInputStream().readAllBytes();
        assertTrue(tool.waitFor(20, TimeUnit.SECONDS));
        assertEquals(new String(output, StandardCharsets.UTF_8), 0, tool.exitValue());
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore.toPath())) { keys.load(in, "testpass".toCharArray()); }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, "testpass".toCharArray());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(keys);
        SSLContext serverContext = SSLContext.getInstance("TLS"); serverContext.init(kmf.getKeyManagers(), null, null);
        SSLContext clientContext = SSLContext.getInstance("TLS"); clientContext.init(null, tmf.getTrustManagers(), null);
        String salt = StreamAuth.salt();
        LiveFrames frames = new LiveFrames();
        try (LiveServer server = new LiveServer(serverContext.getServerSocketFactory(), 0, frames, "admin", salt, StreamAuth.hash("strong-test-password", salt))) {
            assertTrue(request(clientContext, server.port(), "/", null).startsWith("HTTP/1.1 401"));
            assertTrue(request(clientContext, server.port(), "/", auth("wrong")).startsWith("HTTP/1.1 401"));
            String page = request(clientContext, server.port(), "/", auth("strong-test-password"));
            assertTrue(page.startsWith("HTTP/1.1 200"));
            assertTrue(page.contains("document.getElementById('stop').onclick=stop"));
            frames.publish(new byte[]{1});
            assertEquals(0, frames.viewers()); assertNull(frames.latestFrame());

            ExecutorService client = Executors.newSingleThreadExecutor();
            try {
                Future<String> first = client.submit(() -> request(clientContext, server.port(), "/frame.jpg?session=one", auth("strong-test-password")));
                long wait = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (frames.viewers() == 0 && System.nanoTime() < wait) Thread.sleep(10);
                frames.publish(new byte[]{65,66,67});
                assertTrue(first.get(5, TimeUnit.SECONDS).startsWith("HTTP/1.1 200"));
                assertTrue(request(clientContext, server.port(), "/frame.jpg?session=two", auth("strong-test-password")).startsWith("HTTP/1.1 200"));
                assertEquals(2, frames.viewers());
                request(clientContext, server.port(), "/stop?session=one", auth("strong-test-password"));
                assertEquals(1, frames.viewers());
                request(clientContext, server.port(), "/stop?session=two", auth("strong-test-password"));
                assertEquals(0, frames.viewers());
            } finally { client.shutdownNow(); }

            try (SSLSocket socket = (SSLSocket)clientContext.getSocketFactory().createSocket("127.0.0.1", server.port())) {
                socket.setSoTimeout(5000);
                socket.getOutputStream().write(("GET /stream HTTP/1.1\r\nHost: localhost\r\nAuthorization: " + auth("strong-test-password") + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                String headers = LiveServer.readHeaders(socket.getInputStream());
                assertTrue(headers.contains("multipart/x-mixed-replace"));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (frames.viewers() == 0 && System.nanoTime() < deadline) Thread.sleep(10);
                assertEquals(1, frames.viewers());
                frames.publish(new byte[]{1,2,3});
                String part = LiveServer.readHeaders(socket.getInputStream());
                assertTrue(part.contains("Content-Length: 3"));
                assertEquals(1, socket.getInputStream().read());
                assertEquals(2, socket.getInputStream().read());
                assertEquals(3, socket.getInputStream().read());
            }
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (frames.viewers() != 0 && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(0, frames.viewers());
    }
    private static String auth(String password) {
        return "Basic " + Base64.getEncoder().encodeToString(("admin:" + password).getBytes(StandardCharsets.UTF_8));
    }
    private static String request(SSLContext ssl, int port, String path, String authorization) throws IOException {
        try (SSLSocket socket = (SSLSocket) ssl.getSocketFactory().createSocket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            String header = "GET " + path + " HTTP/1.1\r\nHost: localhost\r\n" + (authorization == null ? "" : "Authorization: " + authorization + "\r\n") + "\r\n";
            socket.getOutputStream().write(header.getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
