package com.xrdesk;

/** Immutable optics. Actual eye buffer dimensions come from the current display or compositor. */
final class GlassesDisplayProfile {
    // Keep the original v7 fallback for clients receiving an incomplete target.
    // The 46 degree specification has no axis, so treat it as diagonal until measured.
    static final GlassesDisplayProfile V7_DEFAULT = estimated(
            "rayneo-air-3s-pro", 1920, 1080, 46, 0.032f);

    final String id;
    final float horizontalFovDegrees;
    final float verticalFovDegrees;
    final float eyeOffsetMeters;
    final boolean calibrated;

    GlassesDisplayProfile(String id, float horizontalFovDegrees, float verticalFovDegrees,
            float eyeOffsetMeters, boolean calibrated) {
        this.id = id;
        this.horizontalFovDegrees = horizontalFovDegrees;
        this.verticalFovDegrees = verticalFovDegrees;
        this.eyeOffsetMeters = eyeOffsetMeters;
        this.calibrated = calibrated;
    }

    static GlassesDisplayProfile estimated(String id, int width, int height,
            double diagonalDegrees, float eyeOffsetMeters) {
        double aspect = (double) width / height;
        double vertical = Math.tan(Math.toRadians(diagonalDegrees / 2)) / Math.hypot(aspect, 1);
        return new GlassesDisplayProfile(id,
                (float) Math.toDegrees(2 * Math.atan(vertical * aspect)),
                (float) Math.toDegrees(2 * Math.atan(vertical)), eyeOffsetMeters, false);
    }
}
