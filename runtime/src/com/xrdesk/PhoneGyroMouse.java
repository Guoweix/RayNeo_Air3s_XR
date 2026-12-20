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

    private static final float DEAD_ZONE = (float) Math.toRadians(0.22);
    private static final float EDGE_ANGLE = (float) Math.toRadians(35);
    // Damp tiny hand tremors but follow deliberate turns within a couple of frames.
    private static final float FINE_GAIN = 0.38f;
    private static final float FAST_GAIN = 0.90f;
    private static final float STOP_DISTANCE = 0.0008f;

    private final SensorManager sensors;
    private final Sensor rotationSensor;
    private final Handler handler;
    private final Listener listener;
    private Listener preview;
    private boolean cursorActive;
    private boolean calibrated;
    // Android rotation matrix columns are the device axes in world coordinates.
    private final float[] rotation = new float[9];
    private final float[] simulatedVector = new float[4];
    private float forwardX, forwardY, forwardZ;
    private float rightX, rightY;
    private boolean listening;
    private boolean hasSample;
    private boolean hasZero;
    private boolean injected;
    private float sensitivity = 1f;
    private float x, y, targetX, targetY;

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            float error = Math.max(Math.abs(x - targetX), Math.abs(y - targetY));
            float gain = FINE_GAIN + (FAST_GAIN - FINE_GAIN) * Math.min(1f, error / 0.035f);
            x = approach(x, targetX, gain);
            y = approach(y, targetY, gain);
            publish();
            if (x != targetX || y != targetY) handler.postDelayed(this, 8);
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
        if (cursorActive == enabled) return;
        cursorActive = enabled;
        updateListening();
        if (enabled && hasSample) publish();
    }

    void setPreview(Listener next) {
        if (preview == next) return;
        preview = next;
        updateListening();
        if (hasSample) publish();
    }

    private void publish() {
        Listener output = preview != null ? preview : cursorActive ? listener : null;
        if (output != null) output.aim(x, y);
    }

    private void updateListening() {
        boolean enabled = cursorActive || preview != null;
        if (listening == enabled) return;
        listening = enabled;
        if (enabled) {
            if (rotationSensor != null) {
                sensors.registerListener(this, rotationSensor, 10_000, handler);
            }
        } else {
            sensors.unregisterListener(this);
            hasSample = false;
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

    void attachDisplay() {
        if (!calibrated) resetMode();
    }

    void resetMode() {
        calibrated = false;
        hasSample = false;
        injected = false;
        center();
    }

    void recenter() {
        calibrated = true;
        center();
    }

    private void center() {
        hasZero = hasSample;
        if (hasZero) {
            // The phone's physical top (+Y) is the ray. Gravity defines screen up
            // independently of wrist roll and Android's UI rotation.
            forwardX = rotation[1];
            forwardY = rotation[4];
            forwardZ = rotation[7];
            rightX = forwardY;
            rightY = -forwardX;
            double length = Math.hypot(rightX, rightY);
            if (length < 0.01) {
                // At vertical there is no heading. Use the phone's right edge.
                rightX = rotation[0];
                rightY = rotation[3];
                length = Math.hypot(rightX, rightY);
            }
            rightX /= length;
            rightY /= length;
        }
        handler.removeCallbacks(frame);
        targetX = targetY = x = y = 0f;
        publish();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override public void onSensorChanged(SensorEvent event) {
        if (!listening || injected || event.sensor != rotationSensor) return;
        SensorManager.getRotationMatrixFromVector(rotation, event.values);
        updateAim();
    }

    void emulate(float yawDegrees, float pitchDegrees, float rollDegrees) {
        if (!Float.isFinite(rollDegrees)) return;
        if (!isEmulator() || !listening || !Float.isFinite(yawDegrees) || !Float.isFinite(pitchDegrees)) return;
        if (!injected) {
            injected = true;
            hasZero = false;
        }
        // Fixture convention: positive yaw points right, positive pitch down.
        // Compose world Z, local X and finally a twist around the long axis Y.
        double z = -Math.toRadians(yawDegrees) / 2;
        double a = -Math.toRadians(pitchDegrees) / 2;
        double b = Math.toRadians(rollDegrees) / 2;
        double w = Math.cos(z) * Math.cos(a), x = Math.cos(z) * Math.sin(a);
        double y = Math.sin(z) * Math.sin(a), k = Math.sin(z) * Math.cos(a);
        simulatedVector[0] = (float) (x * Math.cos(b) - k * Math.sin(b));
        simulatedVector[1] = (float) (y * Math.cos(b) + w * Math.sin(b));
        simulatedVector[2] = (float) (k * Math.cos(b) + x * Math.sin(b));
        simulatedVector[3] = (float) (w * Math.cos(b) - y * Math.sin(b));
        SensorManager.getRotationMatrixFromVector(rotation, simulatedVector);
        updateAim();
    }

    private void updateAim() {
        boolean first = !hasSample;
        hasSample = true;
        if (!hasZero) {
            center();
            return;
        }
        // Project the current top ray onto the plane facing the calibrated ray.
        // Screen up = right cross forward. Clamp depth outside the front hemisphere.
        float east = rotation[1], north = rotation[4], up = rotation[7];
        float depth = Math.max(0, east * forwardX + north * forwardY + up * forwardZ);
        float horizontal = east * rightX + north * rightY;
        float vertical = (east * rightY - north * rightX) * forwardZ
                + up * (rightX * forwardY - rightY * forwardX);
        targetX = offset(Math.atan2(horizontal, depth));
        targetY = offset(Math.atan2(-vertical, depth));
        if (first) publish();
        if ((x != targetX || y != targetY) && !handler.hasCallbacks(frame)) handler.post(frame);
    }

    private float offset(double angle) {
        double distance = Math.max(0, Math.abs(angle) - DEAD_ZONE);
        return (float) Math.copySign(Math.min(1, Math.tan(distance) * sensitivity / Math.tan(EDGE_ANGLE)), angle);
    }

    private static float approach(float current, float target, float gain) {
        float delta = target - current;
        return Math.abs(delta) <= STOP_DISTANCE ? target : current + delta * gain;
    }
}
