package ir.motioncam;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ServerSocketFactory;
import javax.net.ssl.SSLSocket;

/** Authenticated HTTPS live stream. JPEG frames are produced only for active viewers. */
final class LiveServer implements AutoCloseable {
    private final ServerSocket server;
    private final LiveFrames frames;
    private final String username, salt, hash;
    private final Set<Socket> sockets = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor();
    private final ConcurrentHashMap<String, Long> activeViewers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Socket, Long> lastProgress = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, long[]> failures = new LinkedHashMap<>();
    private volatile byte[] cachedValidAuthDigest;
    private volatile boolean closed;

    LiveServer(ServerSocketFactory factory, int port, LiveFrames frames, String username, String salt, String hash) throws IOException {
        this.frames = frames;
        this.username = username;
        this.salt = salt;
        this.hash = hash;
        server = factory.createServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress("0.0.0.0", port), 16);

        Thread accept = new Thread(this::acceptLoop, "live-accept");
        accept.setDaemon(true);
        accept.start();

        reaper.scheduleWithFixedDelay(this::cleanupViewers, 1, 1, TimeUnit.SECONDS);
    }

    int port() {
        return server.getLocalPort();
    }


    private void cleanupViewers() {
        long now = System.nanoTime();
        synchronized (activeViewers) {
            for (Map.Entry<String, Long> entry : activeViewers.entrySet()) {
                if (now - entry.getValue() > TimeUnit.SECONDS.toNanos(4)
                        && activeViewers.remove(entry.getKey(), entry.getValue())) frames.leave();
            }
        }
        for (Map.Entry<Socket, Long> entry : lastProgress.entrySet()) {
            if (now - entry.getValue() > TimeUnit.SECONDS.toNanos(12)) closeSocket(entry.getKey());
        }
    }

    private void touchViewer(String clientKey) {
        synchronized (activeViewers) {
            Long prev = activeViewers.put(clientKey, System.nanoTime());
            if (prev == null) frames.join();
        }
    }

    private void removeViewer(String clientKey) {
        synchronized (activeViewers) {
            if (activeViewers.remove(clientKey) != null) frames.leave();
        }
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket socket = server.accept();
                sockets.add(socket);
                lastProgress.put(socket, System.nanoTime());
                try { workers.execute(() -> serve(socket)); }
                catch (RejectedExecutionException e) { closeSocket(socket); }
            } catch (IOException e) {
                if (!closed) close();
            }
        }
    }

    private boolean isAuthorized(String authHeader) {
        if (authHeader == null) return false;
        byte[] digest;
        try { digest = java.security.MessageDigest.getInstance("SHA-256").digest(authHeader.getBytes(StandardCharsets.UTF_8)); }
        catch (java.security.NoSuchAlgorithmException e) { return false; }
        if (cachedValidAuthDigest != null && java.security.MessageDigest.isEqual(digest, cachedValidAuthDigest)) return true;
        boolean ok = StreamAuth.accepts(authHeader, username, salt, hash);
        if (ok) cachedValidAuthDigest = digest;
        return ok;
    }

    private synchronized boolean throttled(String ip, boolean failed) {
        long now = System.nanoTime();
        long[] value = failures.get(ip);
        if (value == null || now - value[0] > TimeUnit.MINUTES.toNanos(1)) {
            if (failures.size() >= 256) failures.remove(failures.keySet().iterator().next());
            value = new long[]{now, 0}; failures.put(ip, value);
        }
        if (failed) value[1]++;
        return value[1] >= 8;
    }

    private void serve(Socket socket) {
        try {
            socket.setSoTimeout(8000);
            socket.setTcpNoDelay(true);
            if (socket instanceof SSLSocket) ((SSLSocket) socket).startHandshake();
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            String request = readHeaders(in);
            if (request.isEmpty()) return;
            String[] lines = request.split("\r\n");
            if (lines.length == 0) return;

            String[] first = lines[0].split(" ");
            if (first.length < 2 || !first[0].equals("GET")) {
                response(out, 405, "text/plain; charset=utf-8", "Method not allowed", "");
                return;
            }

            String path = first[1];
            int qIndex = path.indexOf('?');
            String query = qIndex >= 0 ? path.substring(qIndex + 1) : "";
            if (qIndex >= 0) path = path.substring(0, qIndex);

            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(lines[i].substring(0, colon).toLowerCase(Locale.ROOT).trim(),
                            lines[i].substring(colon + 1).trim());
                }
            }

            if ("cross-site".equalsIgnoreCase(headers.get("sec-fetch-site"))) {
                response(out, 403, "text/plain; charset=utf-8", "Forbidden", ""); return;
            }
            String clientIp = socket.getInetAddress().getHostAddress();
            if (throttled(clientIp, false)) { response(out, 429, "text/plain", "Try again later", "Retry-After: 60\r\n"); return; }
            if (!isAuthorized(headers.get("authorization"))) {
                if (headers.containsKey("authorization")) throttled(clientIp, true);
                response(out, 401, "text/plain; charset=utf-8", "Authentication required",
                        "WWW-Authenticate: Basic realm=\"Motion Camera\", charset=\"UTF-8\"\r\n");
                return;
            }

            String session = "default";
            for (String param : query.split("&")) if (param.startsWith("session=") && param.substring(8).matches("[a-zA-Z0-9_-]{1,64}")) session = param.substring(8);
            String viewerKey = clientIp + ":" + session;

            if (path.equals("/") || path.equals("/index.html")) {
                response(out, 200, "text/html; charset=utf-8", PAGE, "");
                return;
            }

            if (path.equals("/stop")) {
                removeViewer(viewerKey);
                response(out, 200, "text/plain; charset=utf-8", "stopped", "");
                return;
            }

            if (path.equals("/frame.jpg")) {
                touchViewer(viewerKey);
                LiveFrames.Frame frame = frames.latestFrame();
                if (frame == null) {
                    frame = frames.await(-1);
                }
                if (frame == null || frame.jpeg == null) {
                    response(out, 503, "text/plain; charset=utf-8", "Waiting for camera frame...", "");
                    return;
                }
                writeHeaders(out, 200, "image/jpeg", frame.jpeg.length, "");
                out.write(frame.jpeg);
                out.flush();
                return;
            }

            if (path.equals("/stream")) {
                write(out, "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: multipart/x-mixed-replace; boundary=motionframe\r\n"
                        + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                        + "Connection: close\r\n\r\n");
                out.flush();
                frames.join();
                long sequence = -1;
                try {
                    while (!closed && !socket.isClosed()) {
                        LiveFrames.Frame frame = frames.await(sequence);
                        if (frame == null) continue;
                        write(out, "--motionframe\r\nContent-Type: image/jpeg\r\nContent-Length: "
                                + frame.jpeg.length + "\r\n\r\n");
                        out.write(frame.jpeg);
                        write(out, "\r\n");
                        out.flush();
                        sequence = frame.sequence;
                        lastProgress.put(socket, System.nanoTime());
                    }
                } finally {
                    frames.leave();
                }
                return;
            }

            response(out, 404, "text/plain; charset=utf-8", "Not found", "");
        } catch (javax.net.ssl.SSLException error) {
            System.err.println("MotionCamLive: TLS handshake failed: " + error.getClass().getSimpleName() + ": " + error.getMessage());
        } catch (Exception ignored) {
        } finally {
            closeSocket(socket);
        }
    }

    static String readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int matched = 0;
        byte[] ending = {'\r', '\n', '\r', '\n'};
        while (bytes.size() < 8192) {
            int c = in.read();
            if (c < 0) break;
            bytes.write(c);
            matched = (c == ending[matched]) ? matched + 1 : (c == '\r' ? 1 : 0);
            if (matched == 4) return bytes.toString(StandardCharsets.US_ASCII.name());
        }
        throw new IOException("Incomplete or oversized headers");
    }

    private static void writeHeaders(OutputStream out, int code, String type, int length, String extra) throws IOException {
        String statusText = (code == 200) ? "OK" : (code == 401 ? "Unauthorized" : "Error");
        write(out, "HTTP/1.1 " + code + " " + statusText + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + length + "\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate, max-age=0\r\n"
                + "X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n"
                + "Content-Security-Policy: default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-ancestors 'none'\r\n"
                + "Connection: close\r\n"
                + extra + "\r\n");
    }

    private static void response(OutputStream out, int code, String type, String body, String extra) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        writeHeaders(out, code, type, bytes.length, extra);
        out.write(bytes);
        out.flush();
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.US_ASCII));
    }

    private void closeSocket(Socket socket) {
        sockets.remove(socket);
        lastProgress.remove(socket);
        try { socket.close(); } catch (IOException ignored) {}
    }

    @Override
    public void close() {
        closed = true;
        try { server.close(); } catch (IOException ignored) {}
        for (Socket socket : sockets) closeSocket(socket);
        synchronized (activeViewers) {
            for (int i = 0; i < activeViewers.size(); i++) frames.leave();
            activeViewers.clear();
        }
        workers.shutdownNow();
        reaper.shutdownNow();
    }

    private static final String PAGE = "<!doctype html><html lang='fa' dir='rtl'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'><title>دوربین حرکت · پخش زنده</title>"
            + "<style>body{background:#0c1523;color:#e7eef8;font-family:system-ui,sans-serif;max-width:860px;margin:auto;padding:16px}"
            + "section{background:#182638;padding:20px;border-radius:20px;border:1px solid #24374e;text-align:center}"
            + ".btns{display:flex;gap:10px;justify-content:center;margin:14px 0}"
            + "button{background:#42dfc0;color:#081b26;font-weight:bold;border:0;border-radius:12px;padding:12px 24px;font-size:15px;cursor:pointer}"
            + "button.stop{background:#FF6B6B;color:#fff}"
            + "img{display:none;width:100%;max-height:72vh;object-fit:contain;background:#080e17;border-radius:14px;margin-top:12px}"
            + "p{line-height:1.8;color:#a7b6cb;margin:6px 0}#state{color:#42dfc0;font-weight:bold}</style></head><body>"
            + "<section><h2>دوربین حرکت · پخش زنده</h2>"
            + "<p>تا زمانی که روی «شروع پخش زنده» نزنید، هیچ فریمی از دوربین ارسال نمی‌شود.</p>"
            + "<div class='btns'><button id='play'>شروع پخش زنده</button><button id='stop' class='stop'>توقف پخش</button></div>"
            + "<p id='state'>آمادهٔ اتصال؛ تصویری ارسال نمی‌شود</p>"
            + "<img id='video' alt='تصویر زنده دوربین'></section>"
            + "<script>"
            + "var v=document.getElementById('video'),s=document.getElementById('state');"
            + "var active=false;"
            + "v.onload=function(){if(active)s.textContent='در حال پخش زنده';};"
            + "v.onerror=function(){if(active){stop();s.textContent='اتصال قطع شد؛ دوباره شروع کنید';}};"
            + "function stop(){"
            + "  active=false;"
            + "  v.removeAttribute('src');"
            + "  v.style.display='none';"
            + "  s.textContent='پخش متوقف شد؛ هیچ داده‌ای ارسال نمی‌شود.';"
            + "}"
            + "document.getElementById('play').onclick=function(){"
            + "  if(active)return;"
            + "  active=true;"
            + "  v.style.display='block';"
            + "  s.textContent='در حال اتصال به دوربین...';"
            + "  v.src='/stream';"
            + "};"
            + "document.getElementById('stop').onclick=stop;"
            + "document.addEventListener('visibilitychange',function(){if(document.hidden)stop();});"
            + "window.addEventListener('pagehide',stop);"
            + "</script></body></html>";
}
