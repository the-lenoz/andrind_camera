package com.genymobile.scrcpy.video;

import com.genymobile.scrcpy.model.Size;
import com.genymobile.scrcpy.wrappers.ServiceManager;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.util.Range;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static android.hardware.camera2.CameraCharacteristics.*;

final class CameraCapabilities {
    final String id;
    final String lens;
    final CameraCharacteristics characteristics;
    final StreamConfigurationMap streams;
    final List<CaptureRequest.Key<?>> keys;
    final List<MediaCodecInfo> encoders = new ArrayList<>();

    static void require(boolean supported, String message) {
        if (!supported) {
            throw new IllegalArgumentException(message);
        }
    }

    CameraCapabilities(String camera, String lens) throws Exception {
        CameraManager manager = ServiceManager.getCameraManager();
        CameraFacing facing = CameraFacing.findByName(camera);
        id = CameraCapture.selectCamera(facing == null ? camera : null, facing);
        require(id != null, "No matching camera: " + camera);
        CameraCharacteristics logical = manager.getCameraCharacteristics(id);
        this.lens = lens;
        if (lens != null) {
            require(logical.getPhysicalCameraIds().contains(lens), "Available lenses: " + logical.getPhysicalCameraIds());
            characteristics = manager.getCameraCharacteristics(lens);
            List<CaptureRequest.Key<?>> physical = logical.getAvailablePhysicalCameraRequestKeys();
            require(physical != null, "Physical camera controls unavailable for " + lens);
            keys = new ArrayList<>(physical);
            keys.retainAll(characteristics.getAvailableCaptureRequestKeys());
        } else {
            characteristics = logical;
            keys = characteristics.getAvailableCaptureRequestKeys();
        }
        streams = get(SCALER_STREAM_CONFIGURATION_MAP);
        require(streams != null, "No camera output configurations");
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() && info.isHardwareAccelerated()) {
                encoders.add(info);
            }
        }
    }

    <T> T get(CameraCharacteristics.Key<T> key) {
        return characteristics.get(key);
    }

    boolean hasCapability(int capability) {
        return Arrays.stream(get(REQUEST_AVAILABLE_CAPABILITIES)).anyMatch(v -> v == capability);
    }

    private static JSONArray array(float[] values) throws Exception {
        return values == null ? new JSONArray() : new JSONArray(values);
    }

    private static JSONArray ranges(Range<Integer>[] ranges) {
        JSONArray array = new JSONArray();
        if (ranges != null) {
            for (Range<Integer> range : ranges) {
                array.put(range.getLower() + "-" + range.getUpper());
            }
        }
        return array;
    }

    JSONObject describe(boolean detailed, boolean all) throws Exception {
        JSONObject result = new JSONObject();
        result.put("id", id);
        result.put("source", "declared");
        int facing = get(LENS_FACING);
        result.put("facing", facing == LENS_FACING_BACK ? "back" : facing == LENS_FACING_FRONT ? "front" : "external");
        result.put("lenses", new JSONArray(characteristics.getPhysicalCameraIds()));
        result.put("lens", lens);
        result.put("focalLengthsMm", array(get(LENS_INFO_AVAILABLE_FOCAL_LENGTHS)));
        result.put("fps", ranges(get(CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)));
        result.put("manualSensor", hasCapability(REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR));
        result.put("manualColor", hasCapability(REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING));
        result.put("torch", get(FLASH_INFO_AVAILABLE));
        JSONArray modes = new JSONArray();
        android.util.Size[] sizes = streams.getOutputSizes(MediaCodec.class);
        if (sizes != null) {
            for (android.util.Size size : sizes) {
                long duration = streams.getOutputMinFrameDuration(MediaCodec.class, size);
                JSONObject mode = new JSONObject().put("size", size.toString());
                if (duration > 0) {
                    mode.put("maxFps", 1e9 / duration);
                }
                modes.put(mode);
            }
        }
        result.put("video", modes);
        if (hasCapability(REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)) {
            JSONObject high = new JSONObject();
            for (android.util.Size size : streams.getHighSpeedVideoSizes()) {
                high.put(size.toString(), ranges(streams.getHighSpeedVideoFpsRangesFor(size)));
            }
            result.put("highSpeed", high);
        }
        if (!detailed) {
            return result;
        }
        result.put("iso", String.valueOf(get(SENSOR_INFO_SENSITIVITY_RANGE)));
        result.put("exposureNs", String.valueOf(get(SENSOR_INFO_EXPOSURE_TIME_RANGE)));
        result.put("maxFrameDurationNs", get(SENSOR_INFO_MAX_FRAME_DURATION));
        result.put("evSteps", String.valueOf(get(CONTROL_AE_COMPENSATION_RANGE)));
        result.put("evStep", String.valueOf(get(CONTROL_AE_COMPENSATION_STEP)));
        result.put("zoom", String.valueOf(get(CONTROL_ZOOM_RATIO_RANGE)));
        result.put("maxFocus", get(LENS_INFO_MINIMUM_FOCUS_DISTANCE));
        result.put("apertures", array(get(LENS_INFO_AVAILABLE_APERTURES)));
        result.put("filterDensities", array(get(LENS_INFO_AVAILABLE_FILTER_DENSITIES)));
        result.put("maxDigitalZoom", get(SCALER_AVAILABLE_MAX_DIGITAL_ZOOM));
        result.put("maxCurvePoints", get(TONEMAP_MAX_CURVE_POINTS));
        Integer calibration = get(LENS_INFO_FOCUS_DISTANCE_CALIBRATION);
        result.put("focusCalibration", calibration == null ? "unknown"
                : calibration == LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED ? "calibrated"
                : calibration == LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE ? "approximate" : "uncalibrated");
        result.put("focusUnits", calibration != null && calibration != LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED
                ? "diopters" : "native");
        result.put("aeLock", get(CONTROL_AE_LOCK_AVAILABLE));
        result.put("wbLock", get(CONTROL_AWB_LOCK_AVAILABLE));
        result.put("activeArray", String.valueOf(get(SENSOR_INFO_ACTIVE_ARRAY_SIZE)));
        result.put("orientation", get(SENSOR_ORIENTATION));
        if (Build.VERSION.SDK_INT >= 36) {
            result.put("kelvin", String.valueOf(get(COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE)));
        }
        JSONObject controls = new JSONObject();
        for (CameraControls.Mode mode : CameraControls.MODES) {
            if (keys.contains(mode.key) && get(mode.available) != null) {
                controls.put(mode.name, mode.values(get(mode.available)));
            }
        }
        result.put("modes", controls);
        JSONArray codecs = new JSONArray();
        for (MediaCodecInfo info : encoders) {
            for (VideoCodec codec : VideoCodec.values()) {
                MediaCodecInfo.VideoCapabilities video = video(info, codec);
                if (video != null) {
                    codecs.put(new JSONObject().put("encoder", info.getName()).put("codec", codec.getName())
                            .put("width", video.getSupportedWidths().toString()).put("height", video.getSupportedHeights().toString())
                            .put("fps", video.getSupportedFrameRates().toString()).put("bitrate", video.getBitrateRange().toString()));
                }
            }
        }
        result.put("encoders", codecs);
        if (all) {
            result.put("set", CameraControls.describe(this));
        }
        return result;
    }

    private static MediaCodecInfo.VideoCapabilities video(MediaCodecInfo info, VideoCodec codec) {
        String mime = codec.getMimeType();
        if (!Arrays.asList(info.getSupportedTypes()).contains(mime)) {
            return null;
        }
        MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
        if (!Arrays.stream(caps.colorFormats).anyMatch(v -> v == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)) {
            return null;
        }
        return caps.getVideoCapabilities();
    }

    String encoder(VideoCodec codec, String requested, Size size, int fps, int bitrate) {
        for (MediaCodecInfo info : encoders) {
            if (requested != null && !requested.equals(info.getName())) {
                continue;
            }
            MediaCodecInfo.VideoCapabilities caps = video(info, codec);
            if (caps != null && caps.getBitrateRange().contains(bitrate)
                    && caps.areSizeAndRateSupported(size.getWidth(), size.getHeight(), fps)) {
                return info.getName();
            }
        }
        return null;
    }
}
