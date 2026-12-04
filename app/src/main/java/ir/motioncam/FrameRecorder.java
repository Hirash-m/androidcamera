package ir.motioncam;

import android.graphics.ImageFormat;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import androidx.camera.core.ImageProxy;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Encodes the analysis frames without opening a second camera stream. */
final class FrameRecorder {
    private static final String MIME = "video/avc";
    private final File file;
    private final int fps;
    private final boolean withAudio;
    private AudioCapture audio;
    private int rotation;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private boolean muxerStarted;
    private int track = -1, width, height, frames;
    private long firstUs = -1, lastUs = -1, lastAcceptedNs = -1;

    FrameRecorder(File file, int fps, boolean withAudio) { this.file = file; this.fps = Math.max(5, Math.min(30, fps)); this.withAudio = withAudio; }

    void addFrame(ImageProxy frame) throws IOException {
        long timestamp = frame.getImageInfo().getTimestamp();
        if (lastAcceptedNs >= 0 && timestamp - lastAcceptedNs < 1_000_000_000L / fps) return;
        if (codec == null) init(frame);
        if (frame.getWidth() != width || frame.getHeight() != height) throw new IOException("اندازه تصویر دوربین تغییر کرد");
        int input = codec.dequeueInputBuffer(0);
        if (input < 0) { drain(false); return; }
        Image image = codec.getInputImage(input);
        if (image == null || image.getFormat() != ImageFormat.YUV_420_888) throw new IOException("رمزگذار تصویر YUV را پشتیبانی نمی‌کند");
        Image.Plane[] dest = image.getPlanes();
        ImageProxy.PlaneProxy[] src = frame.getPlanes();
        for (int p = 0; p < 3; p++) {
            int w = p == 0 ? width : width / 2;
            int h = p == 0 ? height : height / 2;
            ByteBuffer from = src[p].getBuffer().duplicate();
            ByteBuffer to = dest[p].getBuffer().duplicate();
            int srcBase = from.position(), dstBase = to.position();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int a = srcBase + y * src[p].getRowStride() + x * src[p].getPixelStride();
                    int b = dstBase + y * dest[p].getRowStride() + x * dest[p].getPixelStride();
                    to.put(b, from.get(a));
                }
            }
        }
        long timeUs = timestamp / 1000;
        if (firstUs < 0) firstUs = timeUs;
        long pts = Math.max(timeUs - firstUs, lastUs + 1);
        codec.queueInputBuffer(input, 0, width * height * 3 / 2, pts, 0);
        lastUs = pts;
        lastAcceptedNs = timestamp;
        frames++;
        drain(false);
    }

    private void init(ImageProxy frame) throws IOException {
        width = frame.getWidth(); height = frame.getHeight();
        if ((width & 1) != 0 || (height & 1) != 0) throw new IOException("اندازه تصویر برای ضبط قابل استفاده نیست");
        MediaFormat format = MediaFormat.createVideoFormat(MIME, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        format.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(1_000_000, width * height * 4));
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        codec = MediaCodec.createEncoderByType(MIME);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        muxer = new MediaMuxer(file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        muxer.setOrientationHint(frame.getImageInfo().getRotationDegrees());
        codec.start();
        rotation = frame.getImageInfo().getRotationDegrees();
        if (withAudio) audio = new AudioCapture(file);
    }

    private void drain(boolean end) throws IOException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (true) {
            int output = codec.dequeueOutputBuffer(info, end ? 10_000 : 0);
            if (output == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!end) return;
                if (System.nanoTime() >= deadline) throw new IOException("پایان ضبط به موقع انجام نشد");
            } else if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) throw new IOException("قالب ویدئو تغییر کرد");
                track = muxer.addTrack(codec.getOutputFormat());
                muxer.start(); muxerStarted = true;
            } else if (output >= 0) {
                ByteBuffer data = codec.getOutputBuffer(output);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0) {
                    if (!muxerStarted || data == null) throw new IOException("داده ویدئو در دسترس نیست");
                    data.position(info.offset); data.limit(info.offset + info.size);
                    muxer.writeSampleData(track, data, info);
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(output, false);
                if (eos) return;
            }
        }
    }

    void finish() throws IOException {
        try {
            if (codec == null || frames == 0) throw new IOException("تصویری برای ذخیره دریافت نشد");
            int input;
            long deadline = System.nanoTime() + 5_000_000_000L;
            while ((input = codec.dequeueInputBuffer(10_000)) < 0) {
                drain(false);
                if (System.nanoTime() >= deadline) throw new IOException("رمزگذار برای پایان ضبط آماده نشد");
            }
            codec.queueInputBuffer(input, 0, 0, lastUs + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(true);
            if (!muxerStarted) throw new IOException("ویدئو ساخته نشد");
            muxer.stop(); muxerStarted = false;
            muxer.release(); muxer = null;
            if (audio != null) { audio.finish(file, rotation); audio = null; }
        } finally { release(); }
    }

    void release() {
        if (audio != null) { audio.release(); audio = null; }
        if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} codec.release(); codec = null; }
        if (muxer != null) { if (muxerStarted) { try { muxer.stop(); } catch (Exception ignored) {} } muxer.release(); muxer = null; muxerStarted = false; }
    }
}
