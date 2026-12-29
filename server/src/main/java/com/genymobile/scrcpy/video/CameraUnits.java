package com.genymobile.scrcpy.video;

final class CameraUnits {
    private CameraUnits() {
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }

    static void validateExposure(long ns, int fps) {
        require(ns > 0 && ns <= Math.round(1e9 / fps), "Shutter exceeds frame interval at " + fps + " FPS");
    }

    static float number(String value) {
        float parsed = Float.parseFloat(value);
        require(Float.isFinite(parsed), "Expected finite number: " + value);
        return parsed;
    }

    static long exposureNs(String text) {
        double seconds;
        if (text.startsWith("1/")) {
            seconds = 1.0 / number(text.substring(2));
        } else if (text.endsWith("ms")) {
            seconds = number(text.substring(0, text.length() - 2)) / 1000.0;
        } else {
            throw new IllegalArgumentException("Expected --shutter=1/50 or --shutter=20ms");
        }
        require(Double.isFinite(seconds) && seconds > 0, "Invalid shutter: " + text);
        return Math.round(seconds * 1e9);
    }

    static float diopters(String distance) {
        if ("inf".equals(distance)) {
            return 0;
        }
        boolean cm = distance.endsWith("cm");
        require(cm || distance.endsWith("m"), "Expected distance in cm, m or inf");
        float length = number(distance.substring(0, distance.length() - (cm ? 2 : 1)));
        require(length > 0, "Distance must be positive");
        return (cm ? 100 : 1) / length;
    }
}
