package com.genymobile.scrcpy;

import com.genymobile.scrcpy.device.DesktopConnection;
import com.genymobile.scrcpy.device.Device;
import com.genymobile.scrcpy.device.Streamer;
import com.genymobile.scrcpy.opengl.OpenGLRunner;
import com.genymobile.scrcpy.util.Ln;
import com.genymobile.scrcpy.video.CameraCapture;
import com.genymobile.scrcpy.video.CameraSettings;
import com.genymobile.scrcpy.video.SurfaceEncoder;

import android.hardware.camera2.CameraAccessException;
import android.os.Build;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

public final class CamServer {
    private CamServer() {
    }

    private static void run(String[] args) throws Exception {
        if (Build.VERSION.SDK_INT < 31) {
            throw new IllegalArgumentException("cam requires Android 12 or later");
        }
        Server.dropRootPrivileges();
        Server.prepareMainLooper();
        Options options = Options.parse(args);
        Ln.disableSystemStreams();
        Ln.initLogLevel(options.getLogLevel());
        Workarounds.apply();
        String payload = options.getCameraPayload();
        JSONObject config = new JSONObject(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8));
        if (config.getInt("version") != 1) {
            throw new IllegalArgumentException("Unsupported camera protocol");
        }
        if (!"run".equals(config.getString("command"))) {
            CameraSettings.describe(config);
            return;
        }

        CameraSettings settings = new CameraSettings(config, options);
        options.configureCamera(settings);
        CameraCapture capture = new CameraCapture(options);
        DesktopConnection connection = DesktopConnection.openCamera(options.getScid(), options.isTunnelForward(),
                options.getSendDummyByte());
        try {
            connection.sendDeviceMeta(Device.getDeviceName());
            Streamer streamer = new Streamer(connection.getVideoFd(), options.getVideoCodec(), true, true);
            SurfaceEncoder encoder = new SurfaceEncoder(capture, streamer, options);
            encoder.start(fatal -> { });
            encoder.join();
        } finally {
            OpenGLRunner.shutdown();
            connection.close();
        }
    }

    public static void reportError(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        if (cause instanceof CameraAccessException) {
            int reason = ((CameraAccessException) cause).getReason();
            if (reason == CameraAccessException.CAMERA_IN_USE || reason == CameraAccessException.MAX_CAMERAS_IN_USE) {
                message = "Camera is busy. Close other camera apps on the phone and retry.";
            } else if (reason == CameraAccessException.CAMERA_DISABLED) {
                message = "Camera access is disabled. Check the phone's privacy settings.";
            } else if (reason == CameraAccessException.CAMERA_DISCONNECTED) {
                message = "Camera disconnected. Reconnect the phone and restart cam.";
            }
        } else if (cause instanceof SecurityException) {
            message = "Camera access denied. Unlock the phone and check camera permissions.";
        } else if (cause instanceof NumberFormatException) {
            message = "Invalid numeric setting. " + message + ". See cam --help for examples.";
        }
        if (message == null || message.isEmpty()) {
            message = cause.getClass().getSimpleName();
        }
        Ln.cameraMessage("CAM_ERROR " + message.replace('\n', ' ').replace('\r', ' '));
        if (Ln.isEnabled(Ln.Level.DEBUG)) {
            Ln.e("Details", error);
        }
    }

    public static void main(String... args) {
        int status = 0;
        try {
            run(args);
        } catch (Throwable t) {
            reportError(t);
            status = 1;
        }
        System.exit(status);
    }
}
