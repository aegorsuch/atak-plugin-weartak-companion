package com.weartak.atak.weartak_companion.plugin;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class PdlQrScanner extends Dialog {
    interface Listener {
        void onCode(String value);
        void onError(String message);
    }

    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable scan = this::scanFrame;
    private TextureView preview;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private Surface surface;
    private ExecutorService decoder;
    private Size previewSize;
    private int sensorOrientation;
    private boolean continuousFocus;
    private boolean active;
    private boolean opening;

    PdlQrScanner(Context context, Listener listener) {
        super(context);
        this.listener = listener;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Window window = getWindow();
        if (window != null) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE,
                    WindowManager.LayoutParams.FLAG_SECURE);
        }
        LinearLayout content = new LinearLayout(getContext());
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (16 * getContext().getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView instructions = new TextView(getContext());
        instructions.setText("Point camera at the Ditto PDL QR code.");
        content.addView(instructions);
        preview = new TextureView(getContext());
        content.addView(preview, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        Button cancel = new Button(getContext());
        cancel.setText("Cancel");
        cancel.setOnClickListener(v -> dismiss());
        content.addView(cancel);
        setContentView(content);
        if (window != null) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
            window.setGravity(Gravity.CENTER);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        active = true;
        decoder = Executors.newSingleThreadExecutor();
        preview.setSurfaceTextureListener(textureListener);
        if (preview.isAvailable()) openCamera();
    }

    @Override protected void onStop() {
        active = false;
        main.removeCallbacks(scan);
        closeCamera();
        preview.setSurfaceTextureListener(null);
        if (decoder != null) {
            decoder.shutdownNow();
            decoder = null;
        }
        super.onStop();
    }

    private final TextureView.SurfaceTextureListener textureListener =
            new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
                    openCamera();
                }
                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int w, int h) {
                    configureTransform();
                }
                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                    closeCamera();
                    return true;
                }
                @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) { }
            };

    @SuppressLint("MissingPermission")
    private void openCamera() {
        if (!active || opening || camera != null) return;
        CameraManager manager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            fail("Camera is unavailable.");
            return;
        }
        try {
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(id);
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                Size[] sizes = map == null ? null : map.getOutputSizes(SurfaceTexture.class);
                if (sizes == null || sizes.length == 0) continue;
                previewSize = selectSize(sizes);
                Integer orientation = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
                sensorOrientation = orientation == null ? 0 : orientation;
                int[] focusModes = info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                if (focusModes != null) {
                    for (int mode : focusModes) {
                        if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                            continuousFocus = true;
                            break;
                        }
                    }
                }
                configureTransform();
                opening = true;
                manager.openCamera(id, cameraCallback, main);
                return;
            }
            fail("No rear camera is available.");
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            opening = false;
            fail("Could not open camera. Check camera permission and try again.");
        }
    }

    private static Size selectSize(Size[] sizes) {
        Size best = sizes[0];
        long bestScore = Long.MAX_VALUE;
        for (Size size : sizes) {
            long pixels = (long) size.getWidth() * size.getHeight();
            long score = Math.abs(pixels - 1280L * 720L);
            if (score < bestScore) {
                best = size;
                bestScore = score;
            }
        }
        return best;
    }

    private final CameraDevice.StateCallback cameraCallback = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice opened) {
            opening = false;
            if (!active || !preview.isAvailable()) {
                opened.close();
                return;
            }
            camera = opened;
            startPreview();
        }
        @Override public void onDisconnected(CameraDevice disconnected) {
            opening = false;
            disconnected.close();
            if (camera == disconnected) camera = null;
            if (active) fail("Camera disconnected. Try scanning again.");
        }
        @Override public void onError(CameraDevice failed, int error) {
            opening = false;
            failed.close();
            if (camera == failed) camera = null;
            if (active) fail("Camera failed. Try scanning again.");
        }
    };

    private void startPreview() {
        SurfaceTexture texture = preview.getSurfaceTexture();
        if (camera == null || texture == null) {
            fail("Camera preview is unavailable.");
            return;
        }
        texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
        surface = new Surface(texture);
        CameraDevice opened = camera;
        Surface target = surface;
        try {
            opened.createCaptureSession(Collections.singletonList(target),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession configured) {
                            if (!active || camera != opened || surface != target) {
                                configured.close();
                                return;
                            }
                            session = configured;
                            try {
                                CaptureRequest.Builder request =
                                        opened.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                request.addTarget(target);
                                if (continuousFocus) {
                                    request.set(CaptureRequest.CONTROL_AF_MODE,
                                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                }
                                session.setRepeatingRequest(request.build(), null, main);
                                main.postDelayed(scan, 300);
                            } catch (CameraAccessException | IllegalStateException e) {
                                fail("Could not start camera preview.");
                            }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession configured) {
                            configured.close();
                            if (active && camera == opened && surface == target) {
                                fail("Could not start camera preview.");
                            }
                        }
                    }, main);
        } catch (CameraAccessException | IllegalStateException e) {
            fail("Could not start camera preview.");
        }
    }

    private void configureTransform() {
        if (previewSize == null || preview.getWidth() == 0 || preview.getHeight() == 0
                || getWindow() == null) return;
        int rotation = getWindow().getWindowManager().getDefaultDisplay().getRotation();
        int displayDegrees = rotation == Surface.ROTATION_90 ? 90
                : rotation == Surface.ROTATION_180 ? 180 : rotation == Surface.ROTATION_270 ? 270 : 0;
        int degrees = (sensorOrientation - displayDegrees + 360) % 360;
        float width = preview.getWidth();
        float height = preview.getHeight();
        float imageWidth = previewSize.getWidth();
        float imageHeight = previewSize.getHeight();
        boolean swapped = degrees == 90 || degrees == 270;
        float fit = Math.min(width / (swapped ? imageHeight : imageWidth),
                height / (swapped ? imageWidth : imageHeight));
        Matrix transform = new Matrix();
        transform.postScale(imageWidth * fit / width, imageHeight * fit / height,
                width / 2, height / 2);
        transform.postRotate(degrees, width / 2, height / 2);
        preview.setTransform(transform);
    }

    private void scanFrame() {
        if (!active || session == null || decoder == null || !preview.isAvailable()) return;
        int width = preview.getWidth();
        int height = preview.getHeight();
        if (width <= 0 || height <= 0) {
            main.postDelayed(scan, 300);
            return;
        }
        float scale = Math.min(1f, 1280f / Math.max(width, height));
        Bitmap frame = preview.getBitmap(Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)));
        if (frame == null) {
            main.postDelayed(scan, 300);
            return;
        }
        decoder.execute(() -> {
            String result = null;
            boolean decodeError = false;
            int frameWidth = frame.getWidth();
            int frameHeight = frame.getHeight();
            int[] pixels = new int[frameWidth * frameHeight];
            try {
                frame.getPixels(pixels, 0, frameWidth, 0, 0, frameWidth, frameHeight);
                result = PdlQrDecoder.decode(frameWidth, frameHeight, pixels);
            } catch (RuntimeException e) {
                decodeError = true;
            } finally {
                Arrays.fill(pixels, 0);
                frame.recycle();
            }
            String decoded = result;
            boolean failed = decodeError;
            main.post(() -> {
                if (!active) return;
                if (failed) {
                    fail("Could not read camera image. Try scanning again.");
                } else if (decoded == null) {
                    main.postDelayed(scan, 300);
                } else {
                    dismiss();
                    listener.onCode(decoded);
                }
            });
        });
    }

    private void closeCamera() {
        main.removeCallbacks(scan);
        if (session != null) {
            session.close();
            session = null;
        }
        if (camera != null) {
            camera.close();
            camera = null;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
    }

    private void fail(String message) {
        if (!active) return;
        dismiss();
        listener.onError(message);
    }
}
