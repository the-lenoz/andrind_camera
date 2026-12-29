package com.genymobile.scrcpy.video;

import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.RggbChannelVector;
import android.hardware.camera2.params.TonemapCurve;
import android.os.Build;
import android.util.Range;
import android.util.Rational;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static android.hardware.camera2.CameraCharacteristics.*;
import static com.genymobile.scrcpy.video.CameraCapabilities.require;
import static com.genymobile.scrcpy.video.CameraUnits.number;

final class CameraControls {
    static final class Mode {
        final String name;
        final CaptureRequest.Key<Integer> key;
        final CameraCharacteristics.Key<int[]> available;
        final String[] names;

        Mode(String name, CaptureRequest.Key<Integer> key, CameraCharacteristics.Key<int[]> available, String... names) {
            this.name = name;
            this.key = key;
            this.available = available;
            this.names = names;
        }

        JSONArray values(int[] modes) {
            JSONArray values = new JSONArray();
            for (int mode : modes) {
                values.put(mode >= 0 && mode < names.length ? names[mode] : mode);
            }
            return values;
        }

        int parse(String value, int[] modes) {
            int index = Arrays.asList(names).indexOf(value);
            int mode = index >= 0 ? index : Integer.parseInt(value);
            require(modes != null && Arrays.stream(modes).anyMatch(v -> v == mode),
                    name + "=" + value + " unavailable, supported: " + (modes == null ? "none" : values(modes)));
            return mode;
        }
    }

    static final Mode[] MODES = {
        new Mode("focus", CaptureRequest.CONTROL_AF_MODE, CONTROL_AF_AVAILABLE_MODES,
                "off", "once", "macro", "continuous", "continuous-picture", "edof"),
        new Mode("ae", CaptureRequest.CONTROL_AE_MODE, CONTROL_AE_AVAILABLE_MODES, "off", "on"),
        new Mode("wb", CaptureRequest.CONTROL_AWB_MODE, CONTROL_AWB_AVAILABLE_MODES,
                "off", "auto", "incandescent", "fluorescent", "warm-fluorescent", "daylight", "cloudy", "twilight", "shade"),
        new Mode("anti-flicker", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CONTROL_AE_AVAILABLE_ANTIBANDING_MODES,
                "off", "50hz", "60hz", "auto"),
        new Mode("noise", CaptureRequest.NOISE_REDUCTION_MODE, NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                "off", "fast", "high-quality", "minimal", "zsl"),
        new Mode("edge", CaptureRequest.EDGE_MODE, EDGE_AVAILABLE_EDGE_MODES, "off", "fast", "high-quality", "zsl"),
        new Mode("tone", CaptureRequest.TONEMAP_MODE, TONEMAP_AVAILABLE_TONE_MAP_MODES,
                "curve", "fast", "high-quality", "gamma", "preset"),
        new Mode("optical", CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, "off", "on"),
        new Mode("video", CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
                "off", "on", "preview"),
        new Mode("effect", CaptureRequest.CONTROL_EFFECT_MODE, CONTROL_AVAILABLE_EFFECTS,
                "off", "mono", "negative", "solarize", "sepia", "posterize", "whiteboard", "blackboard", "aqua"),
        new Mode("scene", CaptureRequest.CONTROL_SCENE_MODE, CONTROL_AVAILABLE_SCENE_MODES, "off"),
        new Mode("control", CaptureRequest.CONTROL_MODE, CONTROL_AVAILABLE_MODES, "off", "auto", "scene", "off-keep-state"),
        new Mode("shading", CaptureRequest.SHADING_MODE, SHADING_AVAILABLE_MODES, "off", "fast", "high-quality"),
        new Mode("hot-pixel", CaptureRequest.HOT_PIXEL_MODE, HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES, "off", "fast", "high-quality"),
        new Mode("aberration", CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES,
                "off", "fast", "high-quality"),
        new Mode("distortion", CaptureRequest.DISTORTION_CORRECTION_MODE, DISTORTION_CORRECTION_AVAILABLE_MODES,
                "off", "fast", "high-quality"),
        new Mode("faces", CaptureRequest.STATISTICS_FACE_DETECT_MODE, STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES,
                "off", "simple", "full"),
        new Mode("test-pattern", CaptureRequest.SENSOR_TEST_PATTERN_MODE, SENSOR_AVAILABLE_TEST_PATTERN_MODES,
                "off", "solid", "bars", "fade", "pn9"),
    };

    private static final Map<CaptureRequest.Key<?>, String> TYPES = new LinkedHashMap<>();
    static {
        TYPES.put(CaptureRequest.LENS_FOCAL_LENGTH, "float");
        TYPES.put(CaptureRequest.LENS_FILTER_DENSITY, "float");
        TYPES.put(CaptureRequest.LENS_APERTURE, "float");
        TYPES.put(CaptureRequest.LENS_FOCUS_DISTANCE, "float");
        TYPES.put(CaptureRequest.CONTROL_ZOOM_RATIO, "float");
        TYPES.put(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, "int");
        TYPES.put(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, "int");

        TYPES.put(CaptureRequest.BLACK_LEVEL_LOCK, "bool");

        TYPES.put(CaptureRequest.CONTROL_AE_REGIONS, "regions");
        TYPES.put(CaptureRequest.CONTROL_AF_REGIONS, "regions");
        TYPES.put(CaptureRequest.CONTROL_AWB_REGIONS, "regions");
        TYPES.put(CaptureRequest.SCALER_CROP_REGION, "rect");
        TYPES.put(CaptureRequest.COLOR_CORRECTION_MODE, "int");
        TYPES.put(CaptureRequest.COLOR_CORRECTION_GAINS, "gains");
        TYPES.put(CaptureRequest.COLOR_CORRECTION_TRANSFORM, "matrix");
        TYPES.put(CaptureRequest.TONEMAP_GAMMA, "float");
        TYPES.put(CaptureRequest.TONEMAP_PRESET_CURVE, "int");
        TYPES.put(CaptureRequest.TONEMAP_CURVE, "curve");
        TYPES.put(CaptureRequest.SENSOR_TEST_PATTERN_DATA, "int[4]");
        TYPES.put(CaptureRequest.FLASH_MODE, "int");
        TYPES.put(CaptureRequest.SCALER_ROTATE_AND_CROP, "int");
        if (Build.VERSION.SDK_INT >= 34) {
            TYPES.put(CaptureRequest.CONTROL_AUTOFRAMING, "int");
        }
        if (Build.VERSION.SDK_INT >= 35) {
            TYPES.put(CaptureRequest.FLASH_STRENGTH_LEVEL, "int");
        }
        if (Build.VERSION.SDK_INT >= 36) {
            TYPES.put(CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE, "int");
            TYPES.put(CaptureRequest.COLOR_CORRECTION_COLOR_TINT, "int");
            TYPES.put(CaptureRequest.CONTROL_AE_PRIORITY_MODE, "int");
        }
    }

    static JSONObject describe(CameraCapabilities caps) throws Exception {
        JSONObject result = new JSONObject();
        for (Mode mode : MODES) {
            int[] available = caps.get(mode.available);
            if (caps.keys.contains(mode.key) && available != null) {
                result.put(mode.key.getName(), mode.values(available));
            }
        }
        for (Map.Entry<CaptureRequest.Key<?>, String> entry : TYPES.entrySet()) {
            if (caps.keys.contains(entry.getKey())) {
                result.put(entry.getKey().getName(), entry.getValue());
            }
        }
        return result;
    }

    private final CameraCapabilities caps;
    final Map<CaptureRequest.Key<?>, Object> values = new LinkedHashMap<>();

    CameraControls(CameraCapabilities caps) {
        this.caps = caps;
    }

    <T> void set(CaptureRequest.Key<T> key, T value) {
        require(caps.keys.contains(key), "Unavailable camera key: " + key.getName());
        require(!values.containsKey(key), "Conflicting settings for " + key.getName());
        values.put(key, value);
    }

    void mode(String name, String value) {
        for (Mode mode : MODES) {
            if (mode.name.equals(name)) {
                set(mode.key, mode.parse(value, caps.get(mode.available)));
                return;
            }
        }
        throw new IllegalArgumentException("Unknown mode: " + name);
    }

    static <T extends Comparable<? super T>> T check(String name, T value, Range<T> range) {
        require(range != null && range.contains(value), name + "=" + value + ", supported: " + range);
        return value;
    }

    static float check(String name, float value, float[] allowed) {
        if (allowed != null) {
            for (float v : allowed) {
                if (Math.abs(value - v) < 0.0001f) {
                    return v;
                }
            }
        }
        throw new IllegalArgumentException(name + "=" + value + ", supported: " + Arrays.toString(allowed));
    }

    private static int[] integers(String text, int count) {
        String[] parts = text.split(",");
        require(parts.length == count, "Expected " + count + " integers: " + text);
        return Arrays.stream(parts).mapToInt(Integer::parseInt).toArray();
    }

    private static float[] floats(String text) {
        String[] parts = text.split(",");
        float[] result = new float[parts.length];
        for (int i = 0; i < parts.length; ++i) {
            result[i] = number(parts[i]);
        }
        return result;
    }

    private Object parse(CaptureRequest.Key<?> key, String value) {
        if (key == CaptureRequest.LENS_FOCAL_LENGTH) {
            return check("focal length", number(value), caps.get(LENS_INFO_AVAILABLE_FOCAL_LENGTHS));
        }
        if (key == CaptureRequest.LENS_FILTER_DENSITY) {
            return check("filter density", number(value), caps.get(LENS_INFO_AVAILABLE_FILTER_DENSITIES));
        }
        if (key == CaptureRequest.LENS_APERTURE) {
            return check("aperture", number(value), caps.get(LENS_INFO_AVAILABLE_APERTURES));
        }
        if (key == CaptureRequest.LENS_FOCUS_DISTANCE) {
            Float max = caps.get(LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            require(max != null && max > 0, "Fixed focus lens");
            return check("focus", number(value), new Range<>(0f, max));
        }
        if (key == CaptureRequest.CONTROL_ZOOM_RATIO) {
            return check("zoom", number(value), caps.get(CONTROL_ZOOM_RATIO_RANGE));
        }
        if (key == CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION) {
            return check("EV steps", Integer.parseInt(value), caps.get(CONTROL_AE_COMPENSATION_RANGE));
        }
        if (key == CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST) {
            return check("sensitivity boost", Integer.parseInt(value), caps.get(CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE));
        }
        if (key == CaptureRequest.TONEMAP_GAMMA) {
            return check("gamma", number(value), new Range<>(1f, 5f));
        }
        if (key == CaptureRequest.FLASH_MODE) {
            require(Boolean.TRUE.equals(caps.get(FLASH_INFO_AVAILABLE)), "Flash unavailable");
            int mode = Integer.parseInt(value);
            require(mode == CaptureRequest.FLASH_MODE_OFF || mode == CaptureRequest.FLASH_MODE_TORCH, "Use torch or off");
            return mode;
        }
        if (key == CaptureRequest.COLOR_CORRECTION_MODE) {
            int mode = Integer.parseInt(value);
            int[] available = Build.VERSION.SDK_INT >= 36 ? caps.get(COLOR_CORRECTION_AVAILABLE_MODES) : null;
            require(available == null ? mode >= 0 && mode <= 2 : Arrays.stream(available).anyMatch(v -> v == mode),
                    "Unsupported color correction mode");
            return mode;
        }
        if (key == CaptureRequest.SCALER_ROTATE_AND_CROP) {
            int mode = Integer.parseInt(value);
            require(Arrays.stream(caps.get(SCALER_AVAILABLE_ROTATE_AND_CROP_MODES)).anyMatch(v -> v == mode),
                    "Unsupported rotate-and-crop mode");
            return mode;
        }
        if (Build.VERSION.SDK_INT >= 36 && key == CaptureRequest.CONTROL_AE_PRIORITY_MODE) {
            int mode = Integer.parseInt(value);
            int[] modes = caps.get(CONTROL_AE_AVAILABLE_PRIORITY_MODES);
            require(modes != null && Arrays.stream(modes).anyMatch(v -> v == mode), "Unsupported AE priority");
            return mode;
        }
        if (Build.VERSION.SDK_INT >= 36 && key == CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE) {
            return check("kelvin", Integer.parseInt(value), caps.get(COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE));
        }
        if (Build.VERSION.SDK_INT >= 35 && key == CaptureRequest.FLASH_STRENGTH_LEVEL) {
            Integer max = caps.get(FLASH_TORCH_STRENGTH_MAX_LEVEL);
            return check("torch strength", Integer.parseInt(value), max == null ? null : new Range<>(1, max));
        }
        String type = TYPES.get(key);
        switch (type) {
            case "bool":
                require("true".equals(value) || "false".equals(value), "Expected true or false");
                return Boolean.parseBoolean(value);
            case "int":
                return Integer.parseInt(value);
            case "int[4]":
                return integers(value, 4);
            case "rect":
                int[] rect = integers(value, 4);
                Rect crop = new Rect(rect[0], rect[1], rect[2], rect[3]);
                require(!crop.isEmpty() && caps.get(SENSOR_INFO_ACTIVE_ARRAY_SIZE).contains(crop), "Invalid crop region");
                return crop;
            case "regions":
                String[] parts = value.split(";");
                int maximum = caps.get(key == CaptureRequest.CONTROL_AE_REGIONS ? CONTROL_MAX_REGIONS_AE
                        : key == CaptureRequest.CONTROL_AF_REGIONS ? CONTROL_MAX_REGIONS_AF : CONTROL_MAX_REGIONS_AWB);
                require(parts.length <= maximum, "Maximum regions: " + maximum);
                MeteringRectangle[] regions = new MeteringRectangle[parts.length];
                for (int i = 0; i < parts.length; ++i) {
                    int[] r = integers(parts[i], 5);
                    regions[i] = new MeteringRectangle(r[0], r[1], r[2], r[3], r[4]);
                    require(caps.get(SENSOR_INFO_ACTIVE_ARRAY_SIZE).contains(regions[i].getRect()), "Region outside sensor");
                }
                return regions;
            case "gains":
                float[] gains = floats(value);
                require(gains.length == 4, "Expected R,Geven,Godd,B");
                return new RggbChannelVector(gains[0], gains[1], gains[2], gains[3]);
            case "matrix":
                String[] entries = value.split(",");
                require(entries.length == 9, "Expected nine rational values");
                Rational[] matrix = new Rational[9];
                for (int i = 0; i < 9; ++i) {
                    matrix[i] = Rational.parseRational(entries[i]);
                    require(matrix[i].isFinite(), "Expected finite rational values");
                }
                return new ColorSpaceTransform(matrix);
            case "curve":
                String[] curves = value.split(";");
                require(curves.length == 3, "Expected three curves: red;green;blue");
                TonemapCurve curve = new TonemapCurve(floats(curves[0]), floats(curves[1]), floats(curves[2]));
                int maxPoints = caps.get(TONEMAP_MAX_CURVE_POINTS);
                for (int channel = 0; channel < 3; channel++) {
                    require(curve.getPointCount(channel) <= maxPoints, "Too many tone curve points");
                }
                return curve;
            default:
                throw new IllegalArgumentException("Unknown type: " + type);
        }
    }

    @SuppressWarnings("unchecked")
    void raw(String name, String value) {
        for (Mode mode : MODES) {
            if (mode.key.getName().equals(name)) {
                mode(mode.name, value);
                return;
            }
        }
        for (CaptureRequest.Key<?> key : TYPES.keySet()) {
            if (key.getName().equals(name)) {
                set((CaptureRequest.Key<Object>) key, parse(key, value));
                return;
            }
        }
        throw new IllegalArgumentException("Unsupported --set key: " + name + ". See cam info --all");
    }
}
