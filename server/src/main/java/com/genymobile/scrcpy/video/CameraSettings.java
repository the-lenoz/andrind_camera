package com.genymobile.scrcpy.video;

import com.genymobile.scrcpy.Options;
import com.genymobile.scrcpy.model.Orientation;
import com.genymobile.scrcpy.model.Size;
import com.genymobile.scrcpy.util.Ln;
import com.genymobile.scrcpy.wrappers.ServiceManager;

import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Range;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Iterator;
import java.util.Map;

import static android.hardware.camera2.CameraCharacteristics.*;
import static android.hardware.camera2.CaptureRequest.*;
import static com.genymobile.scrcpy.video.CameraCapabilities.require;
import static com.genymobile.scrcpy.video.CameraControls.check;
import static com.genymobile.scrcpy.video.CameraUnits.number;
import static com.genymobile.scrcpy.video.CameraUnits.exposureNs;
import static com.genymobile.scrcpy.video.CameraUnits.diopters;

public final class CameraSettings {
    public final String id;
    public final String lens;
    public final Size size;
    public final Size outputSize;
    public final Range<Integer> fps;
    public final boolean highSpeed;
    public final Orientation orientation;
    public final String encoder;
    private final CameraCapabilities caps;
    final CameraControls controls;
    final JSONObject config;
    private final boolean stats;

    public static void describe(JSONObject config) throws Exception {
        JSONArray cameras = new JSONArray();
        if ("list".equals(config.getString("command"))) {
            for (String id : ServiceManager.getCameraManager().getCameraIdList()) {
                cameras.put(new CameraCapabilities(id, null).describe(false, false));
            }
        } else {
            CameraCapabilities caps = new CameraCapabilities(config.getString("camera"), config.optString("lens", null));
            cameras.put(caps.describe(true, config.has("all")));
        }
        Ln.cameraMessage("CAM_INFO " + new JSONObject().put("version", 1).put("cameras", cameras));
    }

    public CameraSettings(JSONObject config, Options options) throws Exception {
        this.config = config;
        stats = config.has("stats");
        caps = new CameraCapabilities(config.getString("camera"), config.optString("lens", null));
        id = caps.id;
        lens = caps.lens;
        controls = new CameraControls(caps);
        highSpeed = config.has("high-speed");
        String rotation = config.optString("rotate", "0");
        orientation = Orientation.getByName((config.has("mirror") ? "flip" : "") + rotation);
        require(orientation != null, "Expected --rotate=0, 90, 180 or 270");
        require(!highSpeed || (config.has("size") && config.has("fps")
                && caps.hasCapability(REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)),
                "High speed requires supported --size and --fps");
        require(!highSpeed || !config.has("mirror") && orientation == Orientation.Orient0,
                "High-speed capture requires a direct encoder surface. Rotate or mirror in OBS");
        require(!highSpeed || lens == null, "Physical lens selection is unavailable in high speed mode");
        Mode mode = chooseMode(options);
        size = mode.size;
        outputSize = orientation.isSwap() ? size.rotate() : size;
        fps = mode.fps;
        encoder = mode.encoder;
        require(lens == null || (!config.has("ae-lock") && !config.has("wb-lock") && !"once".equals(config.optString("focus"))),
                "Physical lens selection requires direct controls; AF triggers and locks apply to the logical camera");
        if (highSpeed) {
            for (Iterator<String> keys = config.keys(); keys.hasNext();) {
                String key = keys.next();
                require(Arrays.asList("version", "command", "set", "camera", "serial", "size", "fps", "high-speed", "codec",
                        "bitrate", "encoder", "output", "pixel-format", "rotate", "mirror", "stats", "verbose").contains(key),
                        "--" + key + " is unavailable in high speed mode");
            }
            require(config.getJSONObject("set").length() == 0, "--set is unavailable in high speed mode");
        } else {
            configure();
        }
        Ln.cameraMessage("CAM_MODE " + fps.getUpper() + " FPS | camera " + id + " | " + size + " → " + outputSize
                + " | " + fps + " | " + encoder);
    }

    private static final class Mode {
        Size size;
        Range<Integer> fps;
        String encoder;
        double score = Double.POSITIVE_INFINITY;
    }

    static Range<Integer> parseFps(String text) {
        String[] parts = text.split("-", -1);
        require(parts.length <= 2, "Expected --fps=30 or --fps=15-30");
        int lower = Integer.parseInt(parts[0]);
        int upper = Integer.parseInt(parts[parts.length - 1]);
        require(lower > 0 && upper >= lower && upper <= 1000, "Invalid FPS: " + text);
        return new Range<>(lower, upper);
    }

    @SuppressWarnings("unchecked")
    private Mode chooseMode(Options options) {
        Mode best = new Mode();
        String requestedSize = config.optString("size", null);
        Range<Integer> requested = config.has("fps") ? parseFps(config.optString("fps")) : null;
        boolean manual = config.has("iso");
        require(!manual || requested == null || requested.getLower().equals(requested.getUpper()),
                "Manual exposure requires fixed FPS");
        android.util.Size[] sizes = highSpeed ? caps.streams.getHighSpeedVideoSizes()
                : caps.streams.getOutputSizes(android.media.MediaCodec.class);
        require(sizes != null, "No MediaCodec output sizes");
        for (android.util.Size candidate : sizes) {
            int w = candidate.getWidth();
            int h = candidate.getHeight();
            if ((requestedSize != null && !candidate.toString().equals(requestedSize)) || w % 2 != 0 || h % 2 != 0) {
                continue;
            }
            Size input = new Size(w, h);
            Size output = orientation.isSwap() ? input.rotate() : input;
            long minimum = highSpeed ? 0 : caps.streams.getOutputMinFrameDuration(android.media.MediaCodec.class, candidate);
            Range<Integer>[] ranges = highSpeed ? caps.streams.getHighSpeedVideoFpsRangesFor(candidate)
                    : caps.get(CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (manual) {
                int rate = requested == null ? 30 : requested.getUpper();
                if (requested == null && minimum > 0) {
                    rate = Math.min(rate, (int) Math.floor(1e9 / minimum + 0.001));
                }
                if (rate < 1) {
                    continue;
                }
                ranges = new Range[] {new Range<>(rate, rate)};
            }
            if (ranges == null) {
                continue;
            }
            for (Range<Integer> range : ranges) {
                int upper = range.getUpper();
                if (upper <= 0 || (requested != null && !range.equals(requested))
                        || minimum > Math.ceil(1e9 / upper) + 1000) {
                    continue;
                }
                String name = caps.encoder(options.getVideoCodec(), options.getVideoEncoder(), output, upper, options.getVideoBitRate());
                if (name == null) {
                    continue;
                }
                double score = Math.abs(upper - 30) * 100 + (upper - range.getLower())
                        + Math.abs((double) w / h - 16.0 / 9) * 10 + Math.abs(1920 - w) / 1920.0;
                if (w > 1920 || h > 1080) {
                    score += 100000;
                }
                if (score < best.score) {
                    best.score = score;
                    best.fps = range;
                    best.encoder = name;
                    best.size = input;
                }
            }
        }
        require(best.size != null, "Unsupported size/FPS/encoder/bitrate combination. Run cam info --camera=" + id);
        return best;
    }

    private void focus() {
        boolean distance = config.has("distance") || config.has("diopters");
        String focus = config.optString("focus", distance ? "manual" : "");
        if (focus.isEmpty()) {
            return;
        }
        require(distance == "manual".equals(focus), "--focus=manual requires --distance or --diopters");
        Float maximum = caps.get(LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        if ("fixed".equals(focus)) {
            require(maximum == null || maximum == 0, "This lens supports variable focus");
            controls.mode("focus", "off");
        } else if (distance) {
            require(maximum != null && maximum > 0, "Fixed focus lens");
            float value;
            if (config.has("distance")) {
                Integer calibration = caps.get(LENS_INFO_FOCUS_DISTANCE_CALIBRATION);
                require(calibration != null && calibration != LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED,
                        "Uncalibrated lens. Use --diopters for the native focus scale");
                value = diopters(config.optString("distance"));
            } else {
                value = number(config.optString("diopters"));
            }
            controls.mode("focus", "off");
            controls.set(LENS_FOCUS_DISTANCE, check("focus", value, new Range<>(0f, maximum)));
        } else {
            require("continuous".equals(focus) || "once".equals(focus), "Unknown focus mode: " + focus);
            require(!"once".equals(focus) || caps.keys.contains(CONTROL_AF_TRIGGER), "Single autofocus unavailable");
            controls.mode("focus", focus);
        }
    }

    private void exposure() {
        if (config.has("iso")) {
            require(caps.hasCapability(REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR), "Camera lacks MANUAL_SENSOR");
            int iso = Integer.parseInt(config.optString("iso"));
            long ns = exposureNs(config.optString("shutter"));
            long duration = Math.round(1e9 / fps.getUpper());
            CameraUnits.validateExposure(ns, fps.getUpper());
            require(duration <= caps.get(SENSOR_INFO_MAX_FRAME_DURATION), "Frame interval exceeds sensor limit");
            controls.mode("ae", "off");
            controls.set(SENSOR_SENSITIVITY, check("ISO", iso, caps.get(SENSOR_INFO_SENSITIVITY_RANGE)));
            controls.set(SENSOR_EXPOSURE_TIME, check("exposure ns", ns, caps.get(SENSOR_INFO_EXPOSURE_TIME_RANGE)));
            controls.set(SENSOR_FRAME_DURATION, duration);
            return;
        }
        if (lens == null) {
            controls.set(CONTROL_AE_TARGET_FPS_RANGE, fps);
        }
        if (config.has("ev")) {
            double step = caps.get(CONTROL_AE_COMPENSATION_STEP).doubleValue();
            require(step > 0, "Exposure compensation unavailable");
            int steps = (int) Math.round(number(config.optString("ev")) / step);
            controls.set(CONTROL_AE_EXPOSURE_COMPENSATION, check("EV steps", steps, caps.get(CONTROL_AE_COMPENSATION_RANGE)));
            Ln.i("Exposure compensation: " + steps * step + " EV");
        }
        if (config.has("ae-lock")) {
            require(caps.keys.contains(CONTROL_AE_LOCK) && Boolean.TRUE.equals(caps.get(CONTROL_AE_LOCK_AVAILABLE)),
                    "AE lock unavailable");
        }
    }

    private void color() {
        if (config.has("kelvin")) {
            require(Build.VERSION.SDK_INT >= 36 && !config.has("wb") && !config.has("wb-lock"),
                    "--kelvin requires Android 16+ and conflicts with --wb and --wb-lock");
            int temperature = Integer.parseInt(config.optString("kelvin"));
            controls.mode("wb", "off");
            controls.raw(COLOR_CORRECTION_MODE.getName(), Integer.toString(COLOR_CORRECTION_MODE_CCT));
            controls.set(COLOR_CORRECTION_COLOR_TEMPERATURE,
                    check("kelvin", temperature, caps.get(COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE)));
        }
        if (config.has("wb-lock")) {
            require(caps.keys.contains(CONTROL_AWB_LOCK) && Boolean.TRUE.equals(caps.get(CONTROL_AWB_LOCK_AVAILABLE))
                    && "auto".equals(config.optString("wb", "auto")),
                    "WB lock requires automatic white balance and AWB lock support");
        }
    }

    private void configure() throws Exception {
        focus();
        exposure();
        color();
        for (String name : new String[] {"wb", "noise", "edge", "tone", "anti-flicker"}) {
            if (config.has(name)) {
                controls.mode(name, config.getString(name));
            }
        }
        if (config.has("zoom")) {
            controls.set(CONTROL_ZOOM_RATIO, check("zoom", number(config.getString("zoom")), caps.get(CONTROL_ZOOM_RATIO_RANGE)));
        }
        if (config.has("aperture")) {
            controls.set(LENS_APERTURE, check("aperture", number(config.getString("aperture")), caps.get(LENS_INFO_AVAILABLE_APERTURES)));
        }
        if (config.has("torch")) {
            require(Boolean.TRUE.equals(caps.get(FLASH_INFO_AVAILABLE)), "No torch on this camera");
            controls.set(FLASH_MODE, FLASH_MODE_TORCH);
        }
        if (config.has("stabilization")) {
            String mode = config.getString("stabilization");
            require(Arrays.asList("video", "optical", "off").contains(mode), "Invalid stabilization mode");
            for (String name : new String[] {"video", "optical"}) {
                CaptureRequest.Key<Integer> key = "video".equals(name) ? CONTROL_VIDEO_STABILIZATION_MODE : LENS_OPTICAL_STABILIZATION_MODE;
                if (caps.keys.contains(key) || name.equals(mode)) {
                    controls.mode(name, name.equals(mode) ? "on" : "off");
                }
            }
        }
        JSONObject raw = config.getJSONObject("set");
        for (Iterator<String> keys = raw.keys(); keys.hasNext();) {
            String key = keys.next();
            controls.raw(key, raw.getString(key));
        }
        Map<CaptureRequest.Key<?>, Object> values = controls.values;
        require(!config.has("ae-lock") || !values.containsKey(CONTROL_AE_LOCK), "Duplicate AE lock");
        require(!config.has("wb-lock") || !values.containsKey(CONTROL_AWB_LOCK), "Duplicate WB lock");
        require(!values.containsKey(LENS_FOCUS_DISTANCE) || Integer.valueOf(CONTROL_AF_MODE_OFF).equals(values.get(CONTROL_AF_MODE)),
                "Manual focus distance requires AF off");
        require(!Integer.valueOf(CONTROL_AE_MODE_OFF).equals(values.get(CONTROL_AE_MODE)) || config.has("iso"),
                "AE off requires --iso and --shutter");
        require(!values.containsKey(SCALER_CROP_REGION) || !values.containsKey(CONTROL_ZOOM_RATIO),
                "Use either crop region or zoom ratio");
        require(!Integer.valueOf(1).equals(values.get(LENS_OPTICAL_STABILIZATION_MODE))
                || !Integer.valueOf(1).equals(values.get(CONTROL_VIDEO_STABILIZATION_MODE)),
                "Choose one stabilization mode");
        boolean manualColor = values.containsKey(COLOR_CORRECTION_GAINS) || values.containsKey(COLOR_CORRECTION_TRANSFORM);
        if (manualColor) {
            require(caps.hasCapability(REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)
                    && Integer.valueOf(CONTROL_AWB_MODE_OFF).equals(values.get(CONTROL_AWB_MODE))
                    && Integer.valueOf(COLOR_CORRECTION_MODE_TRANSFORM_MATRIX).equals(values.get(COLOR_CORRECTION_MODE))
                    && values.containsKey(COLOR_CORRECTION_GAINS) && values.containsKey(COLOR_CORRECTION_TRANSFORM),
                    "Manual color requires AWB off, transform mode, gains and matrix");
        }
        if (values.containsKey(TONEMAP_CURVE) || values.containsKey(TONEMAP_GAMMA) || values.containsKey(TONEMAP_PRESET_CURVE)) {
            int required = values.containsKey(TONEMAP_CURVE) ? TONEMAP_MODE_CONTRAST_CURVE
                    : values.containsKey(TONEMAP_GAMMA) ? TONEMAP_MODE_GAMMA_VALUE : TONEMAP_MODE_PRESET_CURVE;
            require(Integer.valueOf(required).equals(values.get(TONEMAP_MODE)), "Select a matching --tone mode");
        }
    }

    @SuppressWarnings("unchecked")
    void apply(CaptureRequest.Builder builder) {
        if (highSpeed || (lens != null && !config.has("iso"))) {
            builder.set(CONTROL_AE_TARGET_FPS_RANGE, fps);
        }
        for (Map.Entry<CaptureRequest.Key<?>, Object> entry : controls.values.entrySet()) {
            CaptureRequest.Key<Object> key = (CaptureRequest.Key<Object>) entry.getKey();
            if (lens == null) {
                builder.set(key, entry.getValue());
            } else {
                builder.setPhysicalCameraKey(key, entry.getValue(), lens);
            }
        }
    }

    CameraCaptureSession.CaptureCallback callback(CaptureRequest.Builder builder, Handler handler, Runnable abort) {
        return new CameraMonitor(this, builder, handler, abort, stats);
    }
}
