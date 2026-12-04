package ir.motioncam;

import android.content.Context;
import android.os.Environment;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;

public final class ClipStore {
    private ClipStore() {}
    public static File directory(Context context) {
        File root = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        return new File(root != null ? root : context.getFilesDir(), "clips");
    }
    public static File create(Context context) throws IOException {
        File dir = directory(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("ساخت پوشه ممکن نشد");
        if (!ensureSpace(context)) throw new IOException("فضای آزاد کافی نیست؛ تنظیمات ذخیره‌سازی را بررسی کنید");
        return File.createTempFile("motion_" + System.currentTimeMillis() + "_", ".pending", dir);
    }
    public static File[] list(Context context) {
        File[] files = directory(context).listFiles(file -> file.isFile() && file.getName().endsWith(".mp4"));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return files;
    }
    public static boolean ensureSpace(Context context) {
        File dir = directory(context);
        if (!dir.exists() && !dir.mkdirs()) return false;
        android.content.SharedPreferences p = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        long reserve = Math.max(200, p.getInt("reserveMb", 1024)) * 1048576L;
        return ClipRetention.ensure(dir, reserve, p.getBoolean("cleanup", true), dir::getUsableSpace);
    }
}
