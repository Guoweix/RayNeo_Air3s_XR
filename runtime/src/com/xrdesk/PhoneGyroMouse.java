package com.xrdesk;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;

final class PhoneGyroMouse implements SensorEventListener {
    interface Listener {
        void aim(float x, float y);
    }

    private static final float DEAD_ZONE = (float) Math.toRadians(0.65);
    private static final float EDGE_ANGLE = (float) Math.toRadians(35);
    private static final float SMOOTHING = 0.23f;
    private static final float STOP_DISTANCE = 0.0008f;

    private final SensorManager sensors;
    private final Sensor rotationSensor;
    private final Handler handler;
    private final Listener listener;
    private final float[] orientation = new float[4];
    private final float[] zero = new float[4];
    private boolean listening;
    private boolean hasSample;
    private boolean hasZero;
    private boolean injected;
    private float sensitivity = 1f;
    private float x, y, targetX, targetY;

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            x = approach(x, targetX);
            y = approach(y, targetY);
            listener.aim(x, y);
            if (x != targetX || y != targetY) handler.postDelayed(this, 16);
        }
    };

    PhoneGyroMouse(Context context, Handler handler, Listener listener) {
        sensors = context.getSystemService(SensorManager.class);
        Sensor reference = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        rotationSensor = reference != null ? reference : sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        this.handler = handler;
        this.listener = listener;
    }

    static boolean isEmulator() {
        return "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE);
    }

    boolean isAvailable() {
        return rotationSensor != null || isEmulator();
    }

    void setListening(boolean enabled) {
        if (listening == enabled) return;
        listening = enabled;
        if (enabled) {
            if (rotationSensor != null) {
                sensors.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME, handler);
            }
        } else {
            sensors.unregisterListener(this);
            handler.removeCallbacks(frame);
        }
    }

    static float sensitivityScale(int setting) {
        return 0.5f + setting * 0.125f;
    }

    void setSensitivity(float scale) {
        sensitivity = scale;
        if (listening && hasSample) updateAim();
    }

    void resetMode() {
        hasSample = false;
        injected = false;
        recenter();
    }

    void recenter() {
        hasZero = hasSample;
        if (hasZero) System.arraycopy(orientation, 0, zero, 0, zero.length);
        handler.removeCallbacks(frame);
        targetX = targetY = x = y = 0f;
        listener.aim(0f, 0f);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override public void onSensorChanged(SensorEvent event) {
        if (!listening || injected || event.sensor != rotationSensor) return;
        SensorManager.getQuaternionFromVector(orientation, event.values);
        updateAim();
    }

    void emulate(float yawDegrees, float pitchDegrees) {
        if (!isEmulator() || !listening || !Float.isFinite(yawDegrees) || !Float.isFinite(pitchDegrees)) return;
        if (!injected) {
            injected = true;
            hasZero = false;
        }
        double yaw = Math.toRadians(yawDegrees) / 2;
        double pitch = Math.toRadians(pitchDegrees) / 2;
        orientation[0] = (float) (Math.cos(yaw) * Math.cos(pitch));
        orientation[1] = (float) (Math.cos(yaw) * Math.sin(pitch));
        orientation[2] = (float) (Math.sin(yaw) * Math.cos(pitch));
        orientation[3] = (float) (-Math.sin(yaw) * Math.sin(pitch));
        updateAim();
    }

    private void updateAim() {
        hasSample = true;
        if (!hasZero) {
            recenter();
            return;
        }
        // Relative rotation conj(zero) * orientation, with screen +Z as the pointing axis.
        float a = zero[0], b = -zero[1], c = -zero[2], d = -zero[3];
        float e = orientation[0], f = orientation[1], g = orientation[2], h = orientation[3];
        float w = a * e - b * f - c * g - d * h;
        float qx = a * f + b * e + c * h - d * g;
        float qy = a * g - b * h + c * e + d * f;
        float qz = a * h + b * g - c * f + d * e;
        float forwardX = 2 * (qx * qz + w * qy);
        float forwardY = 2 * (qy * qz - w * qx);
        float forwardZ = 1 - 2 * (qx * qx + qy * qy);
        targetX = offset(Math.atan2(forwardX, forwardZ));
        targetY = offset(Math.atan2(-forwardY, Math.hypot(forwardX, forwardZ)));
        if ((x != targetX || y != targetY) && !handler.hasCallbacks(frame)) handler.post(frame);
    }

    private float offset(double angle) {
        double distance = Math.max(0, Math.abs(angle) - DEAD_ZONE);
        return (float) Math.copySign(Math.min(1, distance * sensitivity / EDGE_ANGLE), angle);
    }

    private static float approach(float current, float target) {
        float delta = target - current;
        return Math.abs(delta) <= STOP_DISTANCE ? target : current + delta * SMOOTHING;
    }
}
