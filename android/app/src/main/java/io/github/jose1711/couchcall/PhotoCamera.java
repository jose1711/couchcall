package io.github.jose1711.couchcall;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;
import java.util.Collections;

/** Camera preview for taking a contact picture; the picture is grabbed from the preview. */
final class PhotoCamera {
    private static final String TAG = "Couchcall";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private CameraDevice camera;
    private boolean closed;

    @SuppressLint("MissingPermission")
    PhotoCamera(Context context, Surface preview) {
        try {
            CameraManager manager = context.getSystemService(CameraManager.class);
            String[] ids = manager.getCameraIdList();
            if (ids.length == 0) return;
            manager.openCamera(ids[0], new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) {
                    if (closed) { device.close(); return; }
                    camera = device;
                    start(preview);
                }
                @Override public void onDisconnected(CameraDevice device) { device.close(); }
                @Override public void onError(CameraDevice device, int error) {
                    Log.e(TAG, "camera " + error);
                    device.close();
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            Log.e(TAG, "camera", e);
        }
    }

    @SuppressWarnings("deprecation")
    private void start(Surface preview) {
        try {
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(preview);
            camera.createCaptureSession(Collections.singletonList(preview), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession session) {
                    try {
                        if (!closed) session.setRepeatingRequest(request.build(), null, handler);
                    } catch (CameraAccessException | IllegalStateException e) {
                        Log.e(TAG, "preview", e);
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession session) {
                    Log.e(TAG, "preview not configured");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            Log.e(TAG, "preview", e);
        }
    }

    void close() {
        closed = true;
        if (camera != null) camera.close();
        camera = null;
    }
}
