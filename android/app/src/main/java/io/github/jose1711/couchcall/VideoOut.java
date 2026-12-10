package io.github.jose1711.couchcall;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Own camera: frames go straight into the hardware H.264 encoder and the preview. */
final class VideoOut {
    private static final String TAG = "Couchcall";
    private final HandlerThread thread = new HandlerThread("camera");
    private final Handler handler;
    private MediaCodec encoder;
    private Surface input;
    private CameraDevice camera;
    private byte[] config;
    private volatile boolean running = true;

    VideoOut(Context context, Core core, Surface preview) {
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> start(context, core, preview));
    }

    void keyframe() {
        handler.post(() -> {
            if (encoder == null) return;
            Bundle request = new Bundle();
            request.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(request);
        });
    }

    void stop() {
        running = false;
        handler.post(() -> {
            if (camera != null) camera.close();
            if (encoder != null) encoder.release();
            if (input != null) input.release();
            encoder = null;
        });
        thread.quitSafely();
    }

    @SuppressLint("MissingPermission")
    private void start(Context context, Core core, Surface preview) {
        try {
            CameraManager manager = context.getSystemService(CameraManager.class);
            String[] ids = manager.getCameraIdList();
            if (ids.length == 0) return;
            Size size = pickSize(manager.getCameraCharacteristics(ids[0])
                    .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(MediaCodec.class));
            Log.i(TAG, "camera " + ids[0] + " " + size);

            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                    size.getWidth(), size.getHeight());
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 500_000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 15);
            format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 15);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            format.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31);
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.setCallback(callback(core), handler);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = encoder.createInputSurface();
            encoder.start();

            manager.openCamera(ids[0], new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) {
                    if (!running) { device.close(); return; }
                    camera = device;
                    capture(preview);
                }
                @Override public void onDisconnected(CameraDevice device) { device.close(); }
                @Override public void onError(CameraDevice device, int error) {
                    Log.e(TAG, "camera " + error);
                    device.close();
                }
            }, handler);
        } catch (CameraAccessException | IOException | RuntimeException e) {
            Log.e(TAG, "camera", e);
        }
    }

    @SuppressWarnings("deprecation")
    private void capture(Surface preview) {
        try {
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            request.addTarget(input);
            request.addTarget(preview);
            camera.createCaptureSession(Arrays.asList(input, preview), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession session) {
                    try {
                        if (running) session.setRepeatingRequest(request.build(), null, handler);
                    } catch (CameraAccessException | IllegalStateException e) {
                        Log.e(TAG, "capture", e);
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession session) {
                    Log.e(TAG, "capture not configured");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            Log.e(TAG, "capture", e);
        }
    }

    private static Size pickSize(Size[] sizes) {
        Size best = sizes[0];
        for (Size s : sizes) {
            if (Math.abs(s.getWidth() * s.getHeight() - 640 * 480)
                    < Math.abs(best.getWidth() * best.getHeight() - 640 * 480)) best = s;
        }
        return best;
    }

    private MediaCodec.Callback callback(Core core) {
        return new MediaCodec.Callback() {
            @Override public void onInputBufferAvailable(MediaCodec codec, int index) {}

            @Override public void onOutputBufferAvailable(MediaCodec codec, int index, MediaCodec.BufferInfo info) {
                if (!running) return;
                ByteBuffer buffer = codec.getOutputBuffer(index);
                byte[] data = new byte[info.size];
                buffer.position(info.offset);
                buffer.get(data);
                codec.releaseOutputBuffer(index, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    config = data;
                    return;
                }
                // Every key frame must carry SPS/PPS, the peer may join later.
                if ((info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 && config != null) {
                    byte[] whole = Arrays.copyOf(config, config.length + data.length);
                    System.arraycopy(data, 0, whole, config.length, data.length);
                    data = whole;
                }
                core.camVideo(data);
            }

            @Override public void onError(MediaCodec codec, MediaCodec.CodecException e) {
                Log.e(TAG, "encoder", e);
            }

            @Override public void onOutputFormatChanged(MediaCodec codec, MediaFormat format) {}
        };
    }
}
