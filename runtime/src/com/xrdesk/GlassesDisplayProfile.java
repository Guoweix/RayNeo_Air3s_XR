package com.xrdesk;

final class GlassesDisplayProfile {
    static final String ID = "rayneo-air-3s-pro";
    private static final double EYE_ASPECT = 1920.0 / 1080;

    // The published 46 degrees has no specified axis. Estimate a symmetric
    // frustum for both eyes by treating it as diagonal until measured.
    private static final double DIAGONAL_TANGENT = Math.tan(Math.toRadians(46 / 2.0));
    private static final double VERTICAL_TANGENT = DIAGONAL_TANGENT / Math.hypot(EYE_ASPECT, 1);
    static final float HORIZONTAL_FOV = (float) Math.toDegrees(2 * Math.atan(VERTICAL_TANGENT * EYE_ASPECT));
    static final float VERTICAL_FOV = (float) Math.toDegrees(2 * Math.atan(VERTICAL_TANGENT));
    static final boolean CALIBRATED = false;

    private GlassesDisplayProfile() {}
}
