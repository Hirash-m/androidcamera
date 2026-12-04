package ir.motioncam;

import android.media.MediaMetadataRetriever;
import java.io.File;
import java.util.Locale;

final class ClipMetadata {
    static long duration(File file) {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            reader.setDataSource(file.getAbsolutePath());
            String value = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return value == null ? -1 : Long.parseLong(value);
        } catch (Exception e) { return -1; }
        finally { try { reader.release(); } catch (Exception ignored) {} }
    }
    static String format(long milliseconds) {
        if (milliseconds < 0) return "مدت نامشخص";
        long s = milliseconds / 1000;
        return s >= 3600 ? String.format(Locale.US,"%d:%02d:%02d",s/3600,(s/60)%60,s%60)
                : String.format(Locale.US,"%02d:%02d",s/60,s%60);
    }
}
