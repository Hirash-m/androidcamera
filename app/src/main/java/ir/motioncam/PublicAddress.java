package ir.motioncam;

import android.content.Context;
import android.net.*;
import android.os.SystemClock;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

final class PublicAddress implements AutoCloseable {
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final ConnectivityManager connectivity;
    private volatile String ip = "";
    private volatile long checked;
    private volatile boolean closed;
    private volatile int generation;

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { changed(); }
        @Override public void onLost(Network network) { changed(); }
    };

    PublicAddress(Context context) {
        connectivity = context.getSystemService(ConnectivityManager.class);
        if (android.os.Build.VERSION.SDK_INT >= 24) connectivity.registerDefaultNetworkCallback(callback);
        else connectivity.registerNetworkCallback(new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback);
        worker.scheduleWithFixedDelay(this::refresh, 0, 15, TimeUnit.MINUTES);
    }

    private void changed() {
        generation++;
        ip = "";
        if (!closed) try { worker.execute(this::refresh); } catch (RejectedExecutionException ignored) {}
    }

    private void refresh() {
        int token = generation;
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) new URL("https://api.ipify.org").openConnection();
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(4000);
            connection.setInstanceFollowRedirects(false);
            if (connection.getResponseCode() != 200) return;
            String value;
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                int b;
                while (bytes.size() < 64 && (b = in.read()) != -1) bytes.write(b);
                value = bytes.toString("US-ASCII").trim();
            }
            if (validIpv4(value) && token == generation && !closed) {
                ip = value;
                checked = SystemClock.elapsedRealtime();
            }
        } catch (Exception ignored) {
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static boolean validIpv4(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            try {
                if (!part.matches("[0-9]{1,3}") || Integer.parseInt(part) > 255) return false;
            } catch (NumberFormatException e) { return false; }
        }
        return !parts[0].equals("0") && !parts[0].equals("127") && Integer.parseInt(parts[0]) < 224;
    }

    String current() {
        return SystemClock.elapsedRealtime() - checked <= 20 * 60000L ? ip : "";
    }

    static String localAddresses(int port) {
        StringBuilder out = new StringBuilder();
        try {
            for (NetworkInterface adapter : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!adapter.isUp() || adapter.isLoopback()) continue;
                for (InetAddress address : Collections.list(adapter.getInetAddresses())) {
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        if (out.length() > 0) out.append('\n');
                        out.append("https://").append(address.getHostAddress()).append(':').append(port);
                    }
                }
            }
        } catch (Exception ignored) {}
        return out.length() == 0 ? "شبکه‌ای در دسترس نیست" : out.toString();
    }

    @Override
    public void close() {
        closed = true;
        ip = "";
        try { connectivity.unregisterNetworkCallback(callback); } catch (Exception ignored) {}
        worker.shutdownNow();
    }
}
