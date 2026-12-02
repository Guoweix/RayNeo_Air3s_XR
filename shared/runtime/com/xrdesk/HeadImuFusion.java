package com.xrdesk;

import com.xrdesk.HeadPoseSource.Orientation;

/** Relative orientation from angular rate and gravity. Gravity correction cannot steer yaw. */
final class HeadImuFusion {
    private static final double DEGREES_TO_RADIANS = Math.PI / 180;
    private static final double GRAVITY_GAIN = 1.2;

    private Orientation orientation;
    private double gravityNorm;

    Orientation orientation() { return orientation; }

    boolean alignToGravity(float[] accel) {
        gravityNorm = norm(accel);
        if (!(gravityNorm > 0) || !Double.isFinite(gravityNorm)) return false;
        double ax = accel[0] / gravityNorm;
        double ay = accel[1] / gravityNorm;
        double az = accel[2] / gravityNorm;
        orientation = az <= -0.999999
                ? new Orientation(0, 1, 0, 0)
                : normalized(1 + az, ay, -ax, 0);
        return true;
    }

    void update(float[] gyro, float[] bias, float[] accel, float dt) {
        double gx = (gyro[0] - bias[0]) * DEGREES_TO_RADIANS;
        double gy = (gyro[1] - bias[1]) * DEGREES_TO_RADIANS;
        double gz = (gyro[2] - bias[2]) * DEGREES_TO_RADIANS;
        Orientation q = orientation;
        double w = q.w, x = q.x, y = q.y, z = q.z;

        double accelNorm = norm(accel);
        if (Math.abs(accelNorm - gravityNorm) <= 0.15 * gravityNorm) {
            // Compare measured and predicted gravity in the glasses' coordinate frame.
            double ax = accel[0] / accelNorm, ay = accel[1] / accelNorm, az = accel[2] / accelNorm;
            double px = 2 * (x * z - w * y);
            double py = 2 * (w * x + y * z);
            double pz = 1 - 2 * (x * x + y * y);
            gx += GRAVITY_GAIN * (ay * pz - az * py);
            gy += GRAVITY_GAIN * (az * px - ax * pz);
            gz += GRAVITY_GAIN * (ax * py - ay * px);
        }

        double step = 0.5 * dt;
        orientation = normalized(w + step * (-x * gx - y * gy - z * gz),
                x + step * (w * gx + y * gz - z * gy),
                y + step * (w * gy - x * gz + z * gx),
                z + step * (w * gz + x * gy - y * gx));
    }

    private static double norm(float[] vector) {
        return Math.hypot(Math.hypot(vector[0], vector[1]), vector[2]);
    }

    private static Orientation normalized(double w, double x, double y, double z) {
        double length = Math.sqrt(w * w + x * x + y * y + z * z);
        return new Orientation(w / length, x / length, y / length, z / length);
    }
}
