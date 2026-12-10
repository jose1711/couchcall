package io.github.jose1711.couchcall;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The peer's video: H.264 Annex-B into the hardware decoder and onto a Surface. */
final class VideoIn {
    interface SizeListener { void onSize(int width, int height); }

    private static final String TAG = "Couchcall";
    private final ArrayBlockingQueue<byte[]> units = new ArrayBlockingQueue<>(30);
    private final Thread thread;
    private volatile boolean running = true, needKeyframe = true;

    VideoIn(Surface surface, SizeListener listener) {
        thread = new Thread(() -> decode(surface, listener), "video-in");
        thread.start();
    }

    void received(byte[] unit) {
        // The decoder must start at a frame with SPS; after a drop wait for the next one.
        if (needKeyframe) {
            if (!hasSps(unit)) return;
            needKeyframe = false;
        }
        if (!units.offer(unit)) {
            units.clear();
            needKeyframe = true;
        }
    }

    void stop() {
        running = false;
        thread.interrupt();
        try {
            thread.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean hasSps(byte[] unit) {
        for (int i = 0; i + 3 < unit.length; i++) {
            if (unit[i] == 0 && unit[i + 1] == 0 && unit[i + 2] == 1 && (unit[i + 3] & 0x1f) == 7) return true;
        }
        return false;
    }

    private void decode(Surface surface, SizeListener listener) {
        MediaCodec codec = null;
        try {
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 640, 480);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 << 20);
            codec.configure(format, surface, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] pending = null;
            long time = 0;
            while (running) {
                if (pending == null) pending = units.poll(10, TimeUnit.MILLISECONDS);
                if (pending != null) {
                    int in = codec.dequeueInputBuffer(10_000);
                    if (in >= 0) {
                        ByteBuffer buffer = codec.getInputBuffer(in);
                        buffer.clear();
                        buffer.put(pending);
                        codec.queueInputBuffer(in, 0, pending.length, time += 66_000, 0);
                        pending = null;
                    }
                }
                int out;
                while ((out = codec.dequeueOutputBuffer(info, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (out >= 0) {
                        codec.releaseOutputBuffer(out, true);
                    } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat f = codec.getOutputFormat();
                        int width = f.getInteger(MediaFormat.KEY_WIDTH), height = f.getInteger(MediaFormat.KEY_HEIGHT);
                        if (f.containsKey("crop-right")) {
                            width = f.getInteger("crop-right") - f.getInteger("crop-left") + 1;
                            height = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1;
                        }
                        listener.onSize(width, height);
                    }
                }
            }
        } catch (InterruptedException e) {
            // call ended
        } catch (IOException | IllegalStateException | IllegalArgumentException e) {
            Log.e(TAG, "decoder", e);
        } finally {
            if (codec != null) codec.release();
        }
    }
}
