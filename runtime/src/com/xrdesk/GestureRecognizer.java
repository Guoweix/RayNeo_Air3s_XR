package com.xrdesk;

import android.graphics.PointF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import com.xrdesk.GestureBindings.Action;
import com.xrdesk.GestureBindings.Gesture;

/** One instance per phone surface. All recognition and timers run on its UI thread. */
final class GestureRecognizer {
    enum Phase { START, UPDATE, END, CANCEL, FIRE }

    private static final int HOLD_MS = 400;
    private static final int CUSTOM_DOUBLE_MS = 200;
    private static final int THIRD_FINGER_GRACE_MS = 140;

    private final View view;
    private final InputActions.Target target;
    private final int slop, doubleSlop;
    private GestureBindings profile;
    private int fingers;
    private float x0, y0, lastX, lastY, spanX, spanY;
    private long since;
    private boolean moved, consumed, second, committed;
    private Gesture swipe;
    private Action action;
    private PointF origin, pending;
    private float tapX, tapY;
    private long deadline;

    private final Runnable single = this::flush;
    private final Runnable hold = this::longPress;
    private final Runnable repeatHold = this::tapHold;

    GestureRecognizer(View view, InputActions.Target target) {
        this.view = view;
        this.target = target;
        ViewConfiguration config = ViewConfiguration.get(view.getContext());
        slop = config.getScaledTouchSlop();
        doubleSlop = config.getScaledDoubleTapSlop();
    }

    void configure(GestureBindings bindings) {
        if (profile != null && profile.map.equals(bindings.map)) return;
        cancel();
        profile = bindings;
    }

    boolean dragging() { return action == Action.DRAG; }

    private void fire(Gesture g, Action a, PointF point) {
        // NONE still reaches a scene-specific override (video two-finger tap).
        target.dispatch(g, a, Phase.FIRE, point, 0, 0);
    }

    private void flush() {
        view.removeCallbacks(single);
        PointF point = pending;
        pending = null;
        if (point != null) fire(Gesture.TAP, profile.get(Gesture.TAP), point);
    }

    private void clearTimers() {
        view.removeCallbacks(hold);
        view.removeCallbacks(repeatHold);
    }

    private void tapHold() {
        if (second && fingers == 1 && !consumed) activate(Gesture.TAP_HOLD);
    }

    private void longPress() {
        if (consumed || moved || fingers < 1 || fingers > 2) return;
        Gesture g = fingers == 1 ? Gesture.HOLD : Gesture.TWO_HOLD;
        if (profile.get(g) == Action.NONE) return;
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        activate(g);
    }

    private void activate(Gesture g) {
        clearTimers();
        consumed = true;
        Action a = profile.get(g);
        if (a == Action.DRAG) start(g, a);
        else fire(g, a, origin);
    }

    private void start(Gesture g, Action a) {
        swipe = g;
        action = a;
        target.dispatch(g, a, Phase.START, origin, 0, 0);
    }

    private void finish(boolean cancel) {
        clearTimers();
        Action a = action;
        action = null;
        fingers = 0;
        if (a != null) {
            boolean abort = cancel || (!a.continuous() && !committed);
            target.dispatch(swipe, a, abort ? Phase.CANCEL : Phase.END, origin, lastX - x0, lastY - y0);
        }
    }

    void cancel() {
        pending = null;
        deadline = 0;
        view.removeCallbacks(single);
        finish(true);
    }

    private void down(MotionEvent e) {
        clearTimers();
        fingers = e.getPointerCount();
        moved = consumed = committed = second = false;
        since = e.getEventTime();
        if (fingers > 3) { cancel(); return; }
        x0 = lastX = center(e, true);
        y0 = lastY = center(e, false);
        origin = target.cursor();
        if (fingers == 1) {
            boolean immediateHold = !profile.gyro && profile.get(Gesture.DOUBLE) == Action.NONE
                    && profile.get(Gesture.TAP_HOLD) != Action.NONE;
            second = (pending != null || immediateHold) && since <= deadline && Math.hypot(x0 - tapX, y0 - tapY) <= doubleSlop;
            deadline = 0;
            if (second) {
                view.removeCallbacks(single);
                pending = null;
                if (!profile.gyro && profile.get(Gesture.TAP_HOLD) != Action.NONE) {
                    view.postDelayed(repeatHold, ViewConfiguration.getTapTimeout());
                    return;
                }
            } else flush();
        } else if (fingers == 2) {
            spanX = e.getX(1) - e.getX(0);
            spanY = e.getY(1) - e.getY(0);
        }
        if (fingers <= 2) view.postDelayed(hold, HOLD_MS);
    }

    private void tap(MotionEvent e) {
        if (moved || consumed || e.getEventTime() - since >= HOLD_MS) return;
        if (fingers > 1) {
            Gesture g = fingers == 2 ? Gesture.TWO_TAP : Gesture.THREE_TAP;
            fire(g, profile.get(g), origin);
            return;
        }
        Action twice = profile.get(Gesture.DOUBLE);
        if (second && twice != Action.NONE) {
            fire(Gesture.DOUBLE, twice, origin);
            return;
        }
        boolean custom = twice != Action.DOUBLE && twice != Action.NONE;
        boolean wait = custom || (!profile.gyro && twice == Action.DOUBLE);
        int timeout = custom ? CUSTOM_DOUBLE_MS : ViewConfiguration.getDoubleTapTimeout();
        tapX = e.getX();
        tapY = e.getY();
        deadline = e.getEventTime() + timeout;
        if (wait) {
            pending = origin;
            view.postDelayed(single, timeout);
        } else fire(Gesture.TAP, profile.get(Gesture.TAP), origin);
    }

    private static float center(MotionEvent e, boolean x) {
        float sum = 0;
        for (int i = 0; i < e.getPointerCount(); i++) sum += x ? e.getX(i) : e.getY(i);
        return sum / e.getPointerCount();
    }

    private Gesture direction(boolean horizontal, boolean negative) {
        if (fingers == 1) return horizontal ? (negative ? Gesture.LEFT : Gesture.RIGHT)
                : (negative ? Gesture.UP : Gesture.DOWN);
        if (fingers == 2) return horizontal ? (negative ? Gesture.TWO_LEFT : Gesture.TWO_RIGHT)
                : (negative ? Gesture.TWO_UP : Gesture.TWO_DOWN);
        return horizontal ? (negative ? Gesture.THREE_LEFT : Gesture.THREE_RIGHT)
                : (negative ? Gesture.THREE_UP : Gesture.THREE_DOWN);
    }

    private void move(MotionEvent e) {
        if (consumed && !dragging()) return;
        float x = center(e, true), y = center(e, false);
        float dx = x - x0, dy = y - y0;
        double distance = Math.hypot(dx, dy);
        if (action == null) {
            if (fingers == 2) {
                double change = Math.hypot(e.getX(1) - e.getX(0) - spanX, e.getY(1) - e.getY(0) - spanY);
                if (change > 2 * slop) moved = true;
                if (change >= 2 * distance) return;
            }
            if (!moved && distance <= (fingers == 1 && profile.gyro ? 2 : 1) * slop) return;
            moved = true;
            clearTimers();
            if (fingers == 1 && !profile.gyro) {
                if (second && profile.get(Gesture.TAP_HOLD) == Action.DRAG) tapHold();
                if (!dragging()) {
                    target.move(x - lastX, y - lastY);
                    lastX = x;
                    lastY = y;
                    return;
                }
            } else {
                if (fingers == 2 && (distance <= 2 * slop ||
                        (e.getActionMasked() == MotionEvent.ACTION_MOVE && e.getEventTime() - since < THIRD_FINGER_GRACE_MS))) return;
                float ax = Math.abs(dx), ay = Math.abs(dy);
                boolean horizontal = ax > ay;
                if (fingers == 3) {
                    if (dy < -slop && ay >= ax * 0.85f) horizontal = false;
                    else if (ax > slop && ax > ay * 1.25f) horizontal = true;
                    else if (dy > slop && ay > ax * 1.25f) horizontal = false;
                    else return;
                }
                Gesture g = direction(horizontal, (horizontal ? dx : dy) < 0);
                Action a = profile.get(g);
                if (a == Action.NONE) { consumed = true; return; }
                start(g, a);
            }
        }
        float stepX = x - lastX, stepY = y - lastY;
        lastX = x;
        lastY = y;
        if (dragging()) {
            if (!profile.gyro) target.move(stepX, stepY);
        } else if (action == Action.SCROLL) {
            if (swipe.horizontal()) stepY = 0;
            else stepX = 0;
        } else {
            float displacement = swipe.horizontal() ? dx : dy;
            int threshold = fingers == 3 && swipe != Gesture.THREE_UP ? 4 : 2;
            committed = Math.abs(displacement) > threshold * slop
                    && direction(swipe.horizontal(), displacement < 0) == swipe;
            stepX = dx;
            stepY = dy;
        }
        if (stepX != 0 || stepY != 0 || !action.continuous())
            target.dispatch(swipe, action, Phase.UPDATE, origin, stepX, stepY);
    }

    void accept(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (fingers != 0) cancel();
                down(e);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (fingers != 0 && action == null && !consumed) down(e);
                break;
            case MotionEvent.ACTION_MOVE:
                if (fingers == e.getPointerCount()) move(e);
                break;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
                if (fingers == 0 || fingers != e.getPointerCount()) return;
                move(e);
                if (action == null) tap(e);
                finish(false);
                break;
            case MotionEvent.ACTION_CANCEL:
                cancel();
                break;
        }
    }
}
