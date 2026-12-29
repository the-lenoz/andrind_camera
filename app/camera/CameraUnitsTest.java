package com.genymobile.scrcpy.video;

final class CameraUnitsTest {
    private static void rejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Invalid input accepted");
        } catch (IllegalArgumentException expected) {
            // Expected validation error.
        }
    }

    public static void main(String[] args) {
        assert CameraUnits.diopters("80cm") == 1.25f;
        assert CameraUnits.diopters("2m") == 0.5f;
        assert CameraUnits.diopters("inf") == 0;
        assert CameraUnits.exposureNs("1/50") == 20000000;
        assert CameraUnits.exposureNs("20ms") == 20000000;
        CameraUnits.validateExposure(CameraUnits.exposureNs("1/30"), 30);
        rejected(() -> CameraUnits.validateExposure(CameraUnits.exposureNs("1/15"), 30));
        rejected(() -> CameraUnits.diopters("0cm"));
        rejected(() -> CameraUnits.diopters("-2m"));
        rejected(() -> CameraUnits.exposureNs("1/0"));
        rejected(() -> CameraUnits.exposureNs("NaNms"));
    }
}
