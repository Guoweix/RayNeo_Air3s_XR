package com.xrdesk;

/** Estimates the gyro's zero rate only during sustained rest. Rates are in degrees per second. */
final class StationaryGyroBias {
    private static final float REST_SECONDS = 0.8f;
    private static final float MAX_RAW_RATE = 3f;
    private static final float MAX_RESIDUAL_RATE = 0.6f;
    private static final float ACCEL_TOLERANCE = 0.035f;
    private static final float FIELD_TOLERANCE = 0.02f;
    private static final float BIAS_TIME_CONSTANT = 3f;

    final float[] bias = new float[3];
    private final float[] referenceAccel = new float[3];
    private final float[] referenceField = new float[3];
    private final float[] weightedRate = new float[3];
    private float referenceNormSquared;
    private float referenceFieldSquared;
    private float restTime;
    boolean calibrated;

    boolean update(float[] gyro, float[] accel, float[] field, float dt) {
        float accelNormSquared = normSquared(accel[0], accel[1], accel[2]);
        boolean still = accelNormSquared > 0
                && normSquared(gyro[0], gyro[1], gyro[2]) <= MAX_RAW_RATE * MAX_RAW_RATE
                && (!calibrated || normSquared(gyro[0] - bias[0], gyro[1] - bias[1], gyro[2] - bias[2])
                    <= MAX_RESIDUAL_RATE * MAX_RESIDUAL_RATE);
        if (still && restTime > 0) {
            float change = normSquared(accel[0] - referenceAccel[0],
                    accel[1] - referenceAccel[1], accel[2] - referenceAccel[2]);
            still = change <= referenceNormSquared * ACCEL_TOLERANCE * ACCEL_TOLERANCE;
            // During startup the field can help distinguish steady yaw from a large zero offset.
            // It is never used to pull the orientation toward a magnetic heading.
            if (still && !calibrated && referenceFieldSquared > 0 && Float.isFinite(referenceFieldSquared)) {
                float fieldChange = normSquared(field[0] - referenceField[0],
                        field[1] - referenceField[1], field[2] - referenceField[2]);
                if (Float.isFinite(fieldChange)) {
                    still = fieldChange <= referenceFieldSquared * FIELD_TOLERANCE * FIELD_TOLERANCE;
                }
            }
        }
        if (!still) {
            restTime = 0;
            return false;
        }
        if (restTime == 0) {
            System.arraycopy(accel, 0, referenceAccel, 0, 3);
            referenceNormSquared = accelNormSquared;
            System.arraycopy(field, 0, referenceField, 0, 3);
            referenceFieldSquared = normSquared(field[0], field[1], field[2]);
            java.util.Arrays.fill(weightedRate, 0f);
        }
        if (restTime < REST_SECONDS) {
            restTime += dt;
            for (int axis = 0; axis < 3; axis++) weightedRate[axis] += gyro[axis] * dt;
            if (restTime < REST_SECONDS) return false;
            float weight = calibrated ? REST_SECONDS / BIAS_TIME_CONSTANT : 1f;
            for (int axis = 0; axis < 3; axis++) {
                bias[axis] += weight * (weightedRate[axis] / restTime - bias[axis]);
            }
            calibrated = true;
        } else {
            float weight = dt / (BIAS_TIME_CONSTANT + dt);
            for (int axis = 0; axis < 3; axis++) bias[axis] += weight * (gyro[axis] - bias[axis]);
        }
        return true;
    }

    void resetRestWindow() {
        restTime = 0;
    }

    private static float normSquared(float x, float y, float z) {
        return x * x + y * y + z * z;
    }
}
