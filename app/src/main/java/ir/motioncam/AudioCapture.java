package ir.motioncam;

import android.media.*;
import java.io.*;
import java.nio.ByteBuffer;

/** Records AAC alongside the single camera stream, then combines both tracks. */
final class AudioCapture {
    private MediaRecorder recorder;
    private final File audio;
    AudioCapture(File video) throws IOException {
        audio = new File(video.getPath() + ".audio");
        recorder = new MediaRecorder();
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(44100);
            recorder.setAudioEncodingBitRate(96000);
            recorder.setOutputFile(audio.getPath());
            recorder.prepare(); recorder.start();
        } catch (IOException | RuntimeException e) { release(); throw e; }
    }
    void finish(File video, int rotation) throws IOException {
        File merged = new File(video.getPath() + ".merge");
        MediaExtractor v = new MediaExtractor(), a = new MediaExtractor();
        MediaMuxer out = null;
        try {
            recorder.stop(); recorder.release(); recorder = null;
            v.setDataSource(video.getPath()); a.setDataSource(audio.getPath());
            out = new MediaMuxer(merged.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            out.setOrientationHint(rotation);
            int vi = findTrack(v, "video/"), ai = findTrack(a, "audio/");
            int vt = out.addTrack(v.getTrackFormat(vi)), at = out.addTrack(a.getTrackFormat(ai));
            out.start();
            copy(v, vi, out, vt); copy(a, ai, out, at);
            out.stop(); out.release(); out = null;
            // Same directory: atomic replacement, keeping the original on failure.
            try { android.system.Os.rename(merged.getAbsolutePath(), video.getAbsolutePath()); }
            catch (android.system.ErrnoException e) { throw new IOException("Could not replace video", e); }
        } finally {
            v.release(); a.release();
            if (out != null) { try { out.release(); } catch (Exception ignored) {} }
            release(); merged.delete();
        }
    }
    private static int findTrack(MediaExtractor e, String prefix) throws IOException {
        for (int i = 0; i < e.getTrackCount(); i++)
            if (e.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith(prefix)) return i;
        throw new IOException("مسیر صدا یا تصویر پیدا نشد");
    }
    private static void copy(MediaExtractor e, int source, MediaMuxer out, int target) throws IOException {
        e.selectTrack(source);
        MediaFormat format = e.getTrackFormat(source);
        int capacity = format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) ? format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) : 0;
        ByteBuffer data = ByteBuffer.allocateDirect(Math.max(capacity, 4 * 1024 * 1024));
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long first = e.getSampleTime();
        while (e.getSampleTime() >= 0) {
            data.clear(); int size = e.readSampleData(data, 0);
            if (size < 0) break;
            if (size > data.capacity()) throw new IOException("اندازه نمونه بیش از ظرفیت است");
            info.set(0, size, Math.max(0, e.getSampleTime() - first),
                    (e.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
            out.writeSampleData(target, data, info); e.advance();
        }
    }
    void release() {
        if (recorder != null) { try { recorder.stop(); } catch (Exception ignored) {} recorder.release(); recorder = null; }
        audio.delete();
    }
}
