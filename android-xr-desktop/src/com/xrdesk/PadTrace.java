package com.xrdesk;

import android.graphics.PointF;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.MotionEvent;

/** Short-lived, opt-in Logcat diagnostics for the phone touchpad. */
final class PadTrace {
    private static final String TAG = "XRDeskPad";
    private static final long WINDOW_MS = 5 * 60_000L;
    private static final long SAMPLE_MS = 32;
    private static final int MAX_SAMPLES = 36;

    private long enabledUntil;
    private final SparseArray<PointF> origins = new SparseArray<>();
    private final StringBuilder samples = new StringBuilder();
    private int sequence;
    private int receivedPointers;
    private int moveSamples;
    private long startedAt;
    private long lastSampleAt;
    private boolean active;

    void setEnabled(boolean enabled) {
        if (active) finish("capture_reset");
        enabledUntil = enabled ? SystemClock.uptimeMillis() + WINDOW_MS : 0;
        Log.i(TAG, enabled ? "capture enabled for 5 minutes" : "capture disabled");
    }

    boolean isActive() {
        return active;
    }

    void record(MotionEvent event) {
        int action = event.getActionMasked();
        long time = event.getEventTime();
        if (action == MotionEvent.ACTION_DOWN) {
            if (active) finish("new_down_before_up");
            if (enabledUntil == 0 || time >= enabledUntil) return;
            active = true;
            sequence++;
            startedAt = time;
            lastSampleAt = time;
            receivedPointers = 0;
            moveSamples = 0;
        }
        if (!active) return;
        int count = event.getPointerCount();
        receivedPointers = Math.max(receivedPointers, count);
        if (action == MotionEvent.ACTION_MOVE) {
            if (time - lastSampleAt < SAMPLE_MS || moveSamples >= MAX_SAMPLES) return;
            lastSampleAt = time;
            moveSamples++;
        }
        samples.append(" +").append(time - startedAt).append(' ')
                .append(MotionEvent.actionToString(event.getAction())).append('(');
        for (int i = 0; i < count; i++) {
            if (i > 0) samples.append(' ');
            int id = event.getPointerId(i);
            PointF origin = origins.get(id);
            if (origin == null) {
                origin = new PointF(event.getX(i), event.getY(i));
                origins.put(id, origin);
            }
            samples.append(id).append(':').append(Math.round(event.getX(i) - origin.x))
                    .append(',').append(Math.round(event.getY(i) - origin.y));
        }
        samples.append(')');
        if (action == MotionEvent.ACTION_POINTER_UP) {
            origins.remove(event.getPointerId(event.getActionIndex()));
        }
        if (samples.length() > 2400) flushSamples();
    }

    void mark(long time, String decision) {
        if (active) Log.i(TAG, "#" + sequence + " +" + (time - startedAt) + "ms " + decision);
    }

    void finish(String result) {
        if (!active) return;
        flushSamples();
        Log.i(TAG, "#" + sequence + " received=" + receivedPointers + " " + result);
        active = false;
        origins.clear();
    }

    private void flushSamples() {
        Log.i(TAG, "#" + sequence + " finger:dx,dy in px, time in ms" + samples);
        samples.setLength(0);
    }
}
