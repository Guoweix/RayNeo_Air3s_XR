package com.xrdesk;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

/** The clients share recognition and receive only semantic operations. */
final class Touchpad extends View {
    private final GestureRecognizer recognizer;
    private boolean gyro;
    private final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { reload(); }
    };

    Touchpad(Context context, InputActions.Target target) {
        super(context);
        recognizer = new GestureRecognizer(this, target);
        recognizer.configure(new GestureBindings(false));
    }

    void setGyro(boolean enabled) {
        if (gyro == enabled) return;
        gyro = enabled;
        reload();
    }

    private void reload() {
        GestureBindings profile = GestureBindings.request(getContext(), gyro, "read", null);
        recognizer.configure(profile != null ? profile : new GestureBindings(gyro));
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        try {
            getContext().getContentResolver().registerContentObserver(GestureBindings.URI, false, observer);
        } catch (SecurityException unavailable) { /* Browser without a compatible host. */ }
        reload();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        recognizer.accept(event);
        return true;
    }

    boolean dragging() { return recognizer.dragging(); }
    void cancel() { recognizer.cancel(); }

    @Override protected void onDetachedFromWindow() {
        cancel();
        getContext().getContentResolver().unregisterContentObserver(observer);
        super.onDetachedFromWindow();
    }
}
