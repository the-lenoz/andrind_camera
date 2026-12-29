package com.genymobile.scrcpy.video;

import com.genymobile.scrcpy.util.Ln;

import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.os.Handler;
import android.os.SystemClock;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static android.hardware.camera2.CaptureRequest.*;

final class CameraMonitor extends CameraCaptureSession.CaptureCallback {
    private final CameraSettings settings;
    private final CaptureRequest.Builder builder;
    private final Handler handler;
    private final Runnable abort;
    private final boolean stats;
    private final boolean focusOnce;
    private final boolean lockAe;
    private final boolean lockWb;
    private final Runnable timeout = () -> fail("Camera did not stabilize within five seconds");
    private boolean focusStarted;
    private boolean pending;
    private boolean reported;
    private int frames;
    private int failedFrames;
    private long lastWarning;
    private long start = SystemClock.elapsedRealtimeNanos();

    CameraMonitor(CameraSettings settings, CaptureRequest.Builder builder,
            Handler handler, Runnable abort, boolean stats) {
        this.settings = settings;
        this.builder = builder;
        this.handler = handler;
        this.abort = abort;
        this.stats = stats;
        focusOnce = "once".equals(settings.config.optString("focus"));
        lockAe = settings.config.has("ae-lock");
        lockWb = settings.config.has("wb-lock");
        pending = focusOnce || lockAe || lockWb;
        if (pending) {
            handler.postDelayed(timeout, 5000);
        }
    }

    private void fail(String message) {
        handler.removeCallbacks(timeout);
        Ln.cameraMessage("CAM_ERROR " + message);
        abort.run();
    }

    @Override
    public void onCaptureFailed(CameraCaptureSession session, CaptureRequest request, CaptureFailure failure) {
        if (failure.getReason() == CaptureFailure.REASON_FLUSHED) {
            return;
        }
        ++failedFrames;
        long now = SystemClock.elapsedRealtime();
        if (lastWarning == 0 || now - lastWarning >= 5000) {
            Ln.w("Camera missed " + failedFrames + " frame(s). Check the phone or lower --fps.");
            lastWarning = now;
            failedFrames = 0;
        }
    }

    private boolean stabilize(CameraCaptureSession session, CaptureResult result) throws CameraAccessException {
        if (focusOnce && !focusStarted) {
            builder.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_START);
            session.capture(builder.build(), this, handler);
            builder.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_IDLE);
            focusStarted = true;
            return false;
        }
        Integer af = result.get(CaptureResult.CONTROL_AF_STATE);
        Integer ae = result.get(CaptureResult.CONTROL_AE_STATE);
        Integer wb = result.get(CaptureResult.CONTROL_AWB_STATE);
        if (focusOnce && Objects.equals(af, CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)) {
            fail("Single autofocus did not find focus");
            return false;
        }
        if ((focusOnce && !Objects.equals(af, CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED))
                || (lockAe && !Objects.equals(ae, CaptureResult.CONTROL_AE_STATE_CONVERGED))
                || (lockWb && !Objects.equals(wb, CaptureResult.CONTROL_AWB_STATE_CONVERGED))) {
            return false;
        }
        if (lockAe) {
            builder.set(CONTROL_AE_LOCK, true);
        }
        if (lockWb) {
            builder.set(CONTROL_AWB_LOCK, true);
        }
        if (lockAe || lockWb) {
            session.setRepeatingRequest(builder.build(), this, handler);
        }
        handler.removeCallbacks(timeout);
        pending = false;
        return true;
    }

    private static String actual(Object value) {
        return value == null ? "unverified" : value.toString();
    }

    private void report(CaptureResult result) {
        for (Map.Entry<CaptureRequest.Key<?>, Object> entry : settings.controls.values.entrySet()) {
            String name = entry.getKey().getName();
            Object value = null;
            for (CaptureResult.Key<?> key : result.getKeys()) {
                if (key.getName().equals(name)) {
                    value = result.get(key);
                    break;
                }
            }
            if (!Objects.deepEquals(value, entry.getValue())) {
                Ln.w(name + " requested " + entry.getValue() + ", actual " + actual(value));
            }
        }
        Ln.i("Camera: ISO " + actual(result.get(CaptureResult.SENSOR_SENSITIVITY))
                + ", shutter ns " + actual(result.get(CaptureResult.SENSOR_EXPOSURE_TIME))
                + ", focus " + actual(result.get(CaptureResult.LENS_FOCUS_DISTANCE)));
    }

    @Override
    public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult total) {
        CaptureResult result = settings.lens == null ? total : total.getPhysicalCameraTotalResults().get(settings.lens);
        if (result == null) {
            if (!reported) {
                Ln.w("Physical camera results unavailable");
                reported = true;
            }
            return;
        }
        if (pending) {
            try {
                if (!stabilize(session, result)) {
                    return;
                }
            } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
                fail("Cannot lock camera settings: " + e.getMessage());
                return;
            }
        }
        ++frames;
        long now = SystemClock.elapsedRealtimeNanos();
        if (now - start < 1000000000L) {
            return;
        }
        if (!reported) {
            report(result);
            if (lockAe && !Boolean.TRUE.equals(result.get(CaptureResult.CONTROL_AE_LOCK))) {
                Ln.w("AE lock not confirmed");
            }
            if (lockWb && !Boolean.TRUE.equals(result.get(CaptureResult.CONTROL_AWB_LOCK))) {
                Ln.w("WB lock not confirmed");
            }
            reported = true;
        }
        if (stats) {
            Ln.cameraMessage(String.format(Locale.ROOT, "CAM_STATS camera %.1f FPS | ISO %s | shutter %s ns | focus %s",
                    frames * 1e9 / (now - start), actual(result.get(CaptureResult.SENSOR_SENSITIVITY)),
                    actual(result.get(CaptureResult.SENSOR_EXPOSURE_TIME)), actual(result.get(CaptureResult.LENS_FOCUS_DISTANCE))));
        }
        start = now;
        frames = 0;
    }
}
