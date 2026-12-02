package com.xrdesk;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

final class Touchpad extends View {
    private final InputActions actions;
    private final int slop;
    private float originX, originY, lastX, lastY;
    private int fingers;
    private boolean moved;
    private boolean scrolling;
    private boolean dragging;
    private boolean secondTap;
    private long lastTap;
    private final Runnable tap = this::performClick;
    private final Runnable startDrag = this::beginDrag;

    Touchpad(Context context, InputActions actions) {
        super(context);
        this.actions = actions;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setBackgroundColor(0xff243d57);
        setContentDescription("XR 触控板");
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = 0;
        float y = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            x += event.getX(i);
            y += event.getY(i);
        }
        x /= event.getPointerCount();
        y /= event.getPointerCount();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                fingers = 1;
                secondTap = lastTap != 0 && event.getEventTime() - lastTap <= ViewConfiguration.getDoubleTapTimeout();
                if (secondTap) {
                    removeCallbacks(tap);
                    postDelayed(startDrag, ViewConfiguration.getTapTimeout());
                }
                moved = false;
                scrolling = false;
                originX = lastX = x;
                originY = lastY = y;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                fingers = Math.max(fingers, event.getPointerCount());
                moved = false;
                removeCallbacks(startDrag);
                endStroke();
                originX = lastX = x;
                originY = lastY = y;
                break;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() != fingers) break;
                moved |= Math.hypot(x - originX, y - originY) > slop;
                if (moved && fingers == 1) {
                    if (!dragging && secondTap) {
                        removeCallbacks(startDrag);
                        startDrag.run();
                    }
                    actions.send("pointer.move", x - lastX, y - lastY);
                    if (dragging) actions.send("pointer.drag.move");
                }
                if (moved && fingers == 2 && event.getEventTime() - event.getDownTime() > 100) {
                    if (!scrolling) actions.send("pointer.scroll.start");
                    scrolling = true;
                    actions.send("pointer.scroll", x - lastX, y - lastY);
                }
                lastX = x;
                lastY = y;
                break;
            case MotionEvent.ACTION_POINTER_UP:
                endStroke();
                break;
            case MotionEvent.ACTION_UP:
                removeCallbacks(startDrag);
                if (fingers == 1 && !moved && !dragging) {
                    if (secondTap) {
                        lastTap = 0;
                        actions.send("gesture.doubleTap");
                    } else {
                        lastTap = event.getEventTime();
                        postDelayed(tap, ViewConfiguration.getDoubleTapTimeout());
                    }
                } else {
                    lastTap = 0;
                }
                if (fingers == 2 && !moved) actions.send("gesture.twoTap");
                else if (fingers == 3 && lastY - originY < -2 * slop) actions.send("workspace.open");
                endStroke();
                break;
            case MotionEvent.ACTION_CANCEL:
                cancel();
                break;
            default:
                break;
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        actions.send("pointer.click");
        return true;
    }

    private void beginDrag() {
        dragging = true;
        actions.send("pointer.drag.start");
    }

    void cancel() {
        removeCallbacks(tap);
        removeCallbacks(startDrag);
        lastTap = 0;
        endStroke();
    }

    @Override protected void onDetachedFromWindow() {
        cancel();
        super.onDetachedFromWindow();
    }

    private void endStroke() {
        if (dragging) actions.send("pointer.drag.end");
        dragging = false;
        if (scrolling) actions.send("pointer.scroll.end");
        scrolling = false;
    }
}
