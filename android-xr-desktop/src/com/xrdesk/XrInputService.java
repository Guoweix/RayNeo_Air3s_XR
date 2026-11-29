package com.xrdesk;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/**
 * Accessibility service that:
 *   - draws the software cursor as an accessibility overlay on the glasses display
 *   - injects tap / long-press / swipe into a chosen display id
 *   - performs global Home/Back/Recents
 *
 * Back uses the active display's system action or a display-targeted navigation gesture.
 */
public class XrInputService extends AccessibilityService {
    public static final String TAG = "XRDesk";

    private static volatile XrInputService instance;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TouchStroke activeTouch;
    private BackFocus backFocus;
    private WindowManager wm;
    private CursorView cursorView;
    private WindowManager.LayoutParams cursorParams;
    private int cursorDisplayId = -1;

    public static XrInputService get() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "accessibility service connected");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        WorkspaceSession.get(this).clearMotionAndPreviews();
        cancelPendingBack();
        activeTouch = null;
        hideCursor();
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    private AccessibilityWindowInfo frontApplicationWindow(int displayId) {
        List<AccessibilityWindowInfo> windows = getWindowsOnAllDisplays().get(displayId);
        if (windows == null) return null;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) return window;
        }
        return null;
    }

    String frontApplicationPackage(int displayId) {
        return windowPackage(frontApplicationWindow(displayId));
    }

    private String windowPackage(AccessibilityWindowInfo window) {
        AccessibilityNodeInfo root = window == null ? null : window.getRoot();
        CharSequence pkg = root == null ? null : root.getPackageName();
        return pkg == null ? null : pkg.toString();
    }

    void captureWorkspaceFrame(int displayId, String expectedPackage,
                               java.util.function.Consumer<Bitmap> result) {
        if (android.os.Build.VERSION.SDK_INT < 34 || displayId <= Display.DEFAULT_DISPLAY
                || displayId != cursorDisplayId || expectedPackage == null) {
            result.accept(null);
            return;
        }
        AccessibilityWindowInfo window = frontApplicationWindow(displayId);
        if (!expectedPackage.equals(windowPackage(window))) {
            result.accept(null);
            return;
        }
        try {
            takeScreenshotOfWindow(window.getId(), getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult capture) {
                    Bitmap bitmap = null;
                    try (android.hardware.HardwareBuffer buffer = capture.getHardwareBuffer()) {
                        bitmap = Bitmap.wrapHardwareBuffer(buffer, capture.getColorSpace());
                    } catch (RuntimeException e) {
                        Log.w(TAG, "Unable to read workspace frame", e);
                    }
                    result.accept(bitmap);
                }

                @Override
                public void onFailure(int errorCode) {
                    Log.d(TAG, "Workspace frame unavailable: " + errorCode);
                    result.accept(null);
                }
            });
        } catch (SecurityException e) {
            Log.w(TAG, "Workspace frame capability unavailable", e);
            result.accept(null);
        }
    }

    // ---- gesture injection ---------------------------------------------------

    public boolean tap(int displayId, float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return dispatch(displayId, new GestureDescription.StrokeDescription(p, 0, 60));
    }

    public boolean doubleTap(int displayId, float x, float y) {
        Path path = new Path();
        path.moveTo(x, y);
        return dispatch(new GestureDescription.Builder().setDisplayId(displayId)
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 40))
                .addStroke(new GestureDescription.StrokeDescription(path, 80, 40))
                .build(), null);
    }

    TouchStroke beginTouch(int displayId, float x, float y) {
        if (activeTouch != null) return null;
        TouchStroke touch = new TouchStroke(displayId, x, y);
        activeTouch = touch;
        touch.sendSegment();
        return activeTouch == touch ? touch : null;
    }

    /**
     * Send each continuation after the preceding segment completes. Coalesce
     * movement while Android plays a segment so the touch stays close to the finger.
     */
    final class TouchStroke extends GestureResultCallback {
        private final int displayId;
        private GestureDescription.StrokeDescription previous;
        private float sentX, sentY, nextX, nextY;
        private boolean inFlight;
        private boolean released;

        private TouchStroke(int displayId, float x, float y) {
            this.displayId = displayId;
            sentX = nextX = Math.round(x);
            sentY = nextY = Math.round(y);
        }

        void move(float x, float y) {
            // Android rounds gesture coordinates. A subpixel-only continuation
            // emits no event and can break the active stroke.
            nextX = Math.round(x);
            nextY = Math.round(y);
            sendSegment();
        }

        void finish() {
            released = true;
            sendSegment();
        }

        private void sendSegment() {
            if (activeTouch != this || inFlight) return;
            boolean moving = sentX != nextX || sentY != nextY;
            if (previous != null && !moving && !released) return;

            Path path = new Path();
            path.moveTo(sentX, sentY);
            if (moving) path.lineTo(nextX, nextY);
            long duration = moving ? 32 : 16;
            GestureDescription.StrokeDescription stroke = previous == null
                    ? new GestureDescription.StrokeDescription(path, 0, duration, !released)
                    : previous.continueStroke(path, 0, duration, !released);
            previous = stroke;
            sentX = nextX;
            sentY = nextY;
            inFlight = true;
            if (!dispatch(displayId, stroke, this)) activeTouch = null;
        }

        @Override
        public void onCompleted(GestureDescription gestureDescription) {
            if (activeTouch != this) return;
            inFlight = false;
            if (previous.willContinue()) {
                sendSegment();
            } else {
                activeTouch = null;
            }
        }

        @Override
        public void onCancelled(GestureDescription gestureDescription) {
            if (activeTouch == this) activeTouch = null;
        }
    }

    public boolean longPress(int displayId, float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return dispatch(displayId, new GestureDescription.StrokeDescription(p, 0, 700));
    }

    public boolean swipe(int displayId, float x1, float y1, float x2, float y2, long ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return dispatch(displayId, new GestureDescription.StrokeDescription(p, 0, ms));
    }

    /**
     * Back on the glasses. The system Back action follows the focused display.
     * When another display is active, only use gestures targeted at the glasses.
     */
    public boolean back(int displayId, int width, int height) {
        cancelPendingBack();
        if (isOnlyFocusedDisplay(displayId) && globalBack()) return true;
        Display display = getSystemService(DisplayManager.class).getDisplay(displayId);
        if (display == null) return false;
        try {
            backFocus = new BackFocus(display, width, height);
            backFocus.start();
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot focus glasses display for Back", e);
            cancelPendingBack();
            return navigationBack(displayId, width, height);
        }
    }

    void cancelPendingBack() {
        if (backFocus == null) return;
        BackFocus previous = backFocus;
        backFocus = null;
        previous.removeWindow();
    }

    /**
     * A touch on the phone can move key focus back to it. Consume a touch in a
     * tiny, temporary overlay on the glasses before sending the system key.
     */
    private final class BackFocus extends GestureResultCallback {
        private final int displayId, width, height;
        private final WindowManager manager;
        private final View receiver;
        private boolean injected;
        private long deadline;

        BackFocus(Display display, int width, int height) {
            displayId = display.getDisplayId();
            this.width = width;
            this.height = height;
            Context displayContext = createDisplayContext(display);
            manager = displayContext.getSystemService(WindowManager.class);
            receiver = new View(displayContext);
            receiver.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            receiver.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View view, android.view.MotionEvent event) {
                    return true;
                }
            });
        }

        void start() {
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    24, 24, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            receiver.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View view, int l, int t, int r, int b,
                                           int oldL, int oldT, int oldR, int oldB) {
                    if (injected || backFocus != BackFocus.this || r <= l || b <= t) return;
                    injected = true;
                    receiver.postOnAnimation(new Runnable() {
                        @Override
                        public void run() {
                            tapReceiver();
                        }
                    });
                }
            });
            manager.addView(receiver, params);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (backFocus == BackFocus.this && !injected) fallback();
                }
            }, 500);
        }

        private void tapReceiver() {
            if (backFocus != this || !receiver.isAttachedToWindow()) return;
            int[] location = new int[2];
            receiver.getLocationOnScreen(location);
            Path path = new Path();
            path.moveTo(location[0] + receiver.getWidth() / 2f,
                    location[1] + receiver.getHeight() / 2f);
            if (!dispatch(displayId, new GestureDescription.StrokeDescription(path, 0, 45), this)) {
                fallback();
            }
        }

        @Override
        public void onCompleted(GestureDescription gesture) {
            if (backFocus != this) return;
            removeWindow();
            deadline = SystemClock.uptimeMillis() + 550;
            sendAfterFocus();
        }

        @Override
        public void onCancelled(GestureDescription gesture) {
            if (backFocus == this) fallback();
        }

        private void sendAfterFocus() {
            if (backFocus != this) return;
            if (isOnlyFocusedDisplay(displayId) && globalBack()) {
                backFocus = null;
            } else if (SystemClock.uptimeMillis() >= deadline) {
                fallback();
            } else {
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        sendAfterFocus();
                    }
                }, 60);
            }
        }

        private void fallback() {
            cancelPendingBack();
            navigationBack(displayId, width, height);
        }

        void removeWindow() {
            if (receiver.isAttachedToWindow()) manager.removeViewImmediate(receiver);
        }
    }

    private boolean navigationBack(int displayId, int width, int height) {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        Display d = dm == null ? null : dm.getDisplay(displayId);
        if (d != null) {
            try {
                Context dc = createDisplayContext(d);
                WindowManager w = (WindowManager) dc.getSystemService(Context.WINDOW_SERVICE);
                android.view.WindowMetrics m = w.getCurrentWindowMetrics();
                android.graphics.Insets nb = m.getWindowInsets()
                        .getInsets(android.view.WindowInsets.Type.navigationBars());
                if (nb.bottom > 0) {
                    // 3 equal buttons: Back is the leftmost, center ~ width/6.
                    float x = width / 6f;
                    float y = height - nb.bottom / 2f;
                    Log.i(TAG, "back: nav-bar tap at " + x + "," + y + " inset=" + nb.bottom);
                    if (tap(displayId, x, y)) return true;
                }
            } catch (Exception e) {
                Log.w(TAG, "back: nav-bar probe failed: " + e);
            }
        }
        // Gesture navigation: swipe inward from the left edge.
        Path p = new Path();
        p.moveTo(2f, height / 2f);
        p.lineTo(Math.max(width * 0.30f, 2f), height / 2f);
        Log.i(TAG, "back: edge gesture on display=" + displayId);
        return dispatch(displayId, new GestureDescription.StrokeDescription(p, 0, 200));
    }

    private boolean isOnlyFocusedDisplay(int displayId) {
        SparseArray<List<AccessibilityWindowInfo>> screens = getWindowsOnAllDisplays();
        boolean found = false;
        for (int i = 0; i < screens.size(); i++) {
            for (AccessibilityWindowInfo window : screens.valueAt(i)) {
                if (!window.isFocused()) continue;
                if (screens.keyAt(i) != displayId) return false;
                found = true;
            }
        }
        return found;
    }

    /** Home, targeted at a display (bottom-edge swipe up, i.e. gesture nav). */
    public boolean home(int displayId, int width, int height) {
        Path p = new Path();
        p.moveTo(width / 2f, height - 2f);
        p.lineTo(width / 2f, height * 0.35f);
        return dispatch(displayId, new GestureDescription.StrokeDescription(p, 0, 260));
    }

    private boolean dispatch(int displayId, GestureDescription.StrokeDescription stroke) {
        return dispatch(displayId, stroke, null);
    }

    private boolean dispatch(int displayId, GestureDescription.StrokeDescription stroke,
                             GestureResultCallback callback) {
        return dispatch(new GestureDescription.Builder().setDisplayId(displayId)
                .addStroke(stroke)
                .build(), callback);
    }

    private boolean dispatch(GestureDescription gesture, GestureResultCallback callback) {
        try {
            return dispatchGesture(gesture, callback, null);
        } catch (RuntimeException e) {
            Log.e(TAG, "dispatchGesture failed: " + e);
            return false;
        }
    }

    public boolean globalHome() {
        return performGlobalAction(GLOBAL_ACTION_HOME);
    }

    public boolean globalBack() {
        return performGlobalAction(GLOBAL_ACTION_BACK);
    }

    public boolean globalRecents() {
        return performGlobalAction(GLOBAL_ACTION_RECENTS);
    }

    // ---- cursor overlay ------------------------------------------------------

    public boolean showCursor(int displayId) {
        hideCursor();
        try {
            DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            Display display = dm.getDisplay(displayId);
            if (display == null) {
                Log.e(TAG, "showCursor: no display " + displayId);
                return false;
            }
            Context dc = createDisplayContext(display);
            wm = (WindowManager) dc.getSystemService(Context.WINDOW_SERVICE);

            cursorView = new CursorView(dc);
            cursorParams = new WindowManager.LayoutParams(
                    cursorView.sizePx,
                    cursorView.sizePx,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            cursorParams.gravity = Gravity.TOP | Gravity.LEFT;
            wm.addView(cursorView, cursorParams);
            cursorDisplayId = displayId;
            Log.i(TAG, "cursor overlay added on display " + displayId);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "showCursor failed: " + e);
            wm = null;
            cursorView = null;
            return false;
        }
    }

    public void moveCursor(float x, float y) {
        if (wm == null || cursorView == null || cursorParams == null) return;
        int hotspot = cursorView.hotspotPx;
        cursorParams.x = Math.round(x) - hotspot;
        cursorParams.y = Math.round(y) - hotspot;
        try {
            wm.updateViewLayout(cursorView, cursorParams);
        } catch (Exception ignored) {
        }
    }

    public void hideCursor() {
        if (wm != null && cursorView != null) {
            try {
                wm.removeView(cursorView);
            } catch (Exception ignored) {
            }
        }
        wm = null;
        cursorView = null;
        cursorParams = null;
        cursorDisplayId = -1;
    }

    public int cursorDisplayId() {
        return cursorDisplayId;
    }

    /** Arrow whose tip is aligned to the touch coordinates. */
    static class CursorView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        final int sizePx;
        final int hotspotPx;
        private final float scale;

        CursorView(Context context) {
            super(context);
            scale = getResources().getDisplayMetrics().density;
            sizePx = Math.round(36 * scale);
            hotspotPx = Math.round(4 * scale);
            paint.setStrokeJoin(Paint.Join.ROUND);
            arrow.moveTo(0, 0);
            arrow.lineTo(0, 25);
            arrow.lineTo(6.5f, 19);
            arrow.lineTo(11, 28);
            arrow.lineTo(15, 26);
            arrow.lineTo(10.5f, 17);
            arrow.lineTo(20, 16);
            arrow.close();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.save();
            canvas.translate(hotspotPx, hotspotPx);
            canvas.scale(scale, scale);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xfff5fcff);
            canvas.drawPath(arrow, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setColor(0xff101923);
            canvas.drawPath(arrow, paint);
            canvas.restore();
        }
    }
}
