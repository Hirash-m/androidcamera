package ir.motioncam;

import java.io.File;
import java.util.Arrays;


final class ClipRetention {
    interface LongSupplier { long getAsLong(); }
    static boolean ensure(File directory, long reserve, boolean enabled, LongSupplier freeBytes) {
        if (freeBytes.getAsLong() >= reserve) return true;
        if (!enabled) return false;
        File[] files = directory.listFiles(f -> f.isFile() && f.getName().endsWith(".mp4"));
        if (files == null) return false;
        Arrays.sort(files, (a,b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File file : files) {
            if (freeBytes.getAsLong() >= reserve) return true;
            file.delete();
        }
        return freeBytes.getAsLong() >= reserve;
    }
}
