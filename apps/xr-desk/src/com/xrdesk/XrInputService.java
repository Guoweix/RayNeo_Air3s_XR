package com.xrdesk;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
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
    private final WirelessPairingPanel pairingPanel = new WirelessPairingPanel(this);
    private TouchStroke activeTouch;
    private BackFocus backFocus;
    private WindowManager wm;
    private CursorView cursorView;
    private CursorView rightCursor;
    private WindowManager.LayoutParams rightCursorParams;
    private WindowManager.LayoutParams cursorParams;
    private int cursorDisplayId = -1;
    private Integer previousKeyboardMode;
    private ImeCandidateStrip strip;
    private int stripDisplay = -1;

    void setCandidateDisplay(int display) {
        if (android.os.Build.VERSION.SDK_INT < 34 || stripDisplay == display) return;
        if (strip != null) strip.stop();
        stripDisplay = display;
        strip = display > 0 ? new ImeCandidateStrip(this, display) : null;
        if (strip != null) strip.refresh();
    }

    public static XrInputService get() {
        return instance;
    }

    static String unavailableMessage(Context context) {
        // The user's selection persists independently of the live service binding.
        String enabled;
        try {
            enabled = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (SecurityException unavailable) {
            return "XR Desk Input 未连接，请检查系统无障碍设置";
        }
        return isListed(context, enabled) ? "XR Desk Input 已启用，等待系统连接"
                : "请在无障碍设置中启用 XR Desk Input";
    }

    static boolean isListed(Context context, String enabled) {
        ComponentName input = new ComponentName(context, XrInputService.class);
        if (enabled != null) {
            for (String entry : enabled.split(":")) {
                if (input.equals(ComponentName.unflattenFromString(entry))) return true;
            }
        }
        return false;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        if (AccessibilityRecovery.isEnabled(this)) AccessibilityRecovery.recordConnection(this, true);
        Log.i(TAG, "accessibility service connected");
        MainActivity controls = WorkspaceSession.get(this).controls;
        if (controls != null) controls.inputServiceChanged();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (AccessibilityRecovery.isEnabled(this)) AccessibilityRecovery.recordConnection(this, false);
        setCandidateDisplay(-1);
        deferSoftKeyboard(false);
        pairingPanel.close();
        WorkspaceSession.get(this).clearMotionAndPreviews();
        cancelPendingBack();
        activeTouch = null;
        hideCursor();
        instance = null;
        MainActivity controls = WorkspaceSession.get(this).controls;
        if (controls != null) controls.inputServiceChanged();
        return super.onUnbind(intent);
    }

    private int promptWindow = -1;
    private String promptPackage;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getPackageName() != null && event.getClassName() != null) {
            ComponentName component = new ComponentName(event.getPackageName().toString(),
                    event.getClassName().toString());
            if (WorkspaceSession.isLaunchConfirmation(component)) {
                promptWindow = event.getWindowId();
                promptPackage = component.getPackageName();
            }
        }
        if (strip != null) strip.refresh();
        pairingPanel.refresh();
        MainActivity controls = WorkspaceSession.get(this).controls;
        if (controls != null) controls.glassesFocusChanged();
    }

    boolean phoneKeyboardVisible() {
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true;
        }
        return false;
    }

    void deferSoftKeyboard(boolean defer) {
        SoftKeyboardController keyboard = getSoftKeyboardController();
        if (defer && previousKeyboardMode == null) {
            int previous = keyboard.getShowMode();
            if (keyboard.setShowMode(SHOW_MODE_HIDDEN)) previousKeyboardMode = previous;
        } else if (!defer && previousKeyboardMode != null) {
            if (keyboard.getShowMode() == SHOW_MODE_HIDDEN) keyboard.setShowMode(previousKeyboardMode);
            previousKeyboardMode = null;
        }
    }

    void showWirelessPairingPanel() {
        pairingPanel.begin();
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

    AccessibilityNodeInfo focusedEditable(int displayId) {
        List<AccessibilityWindowInfo> windows = getWindowsOnAllDisplays().get(displayId);
        if (windows == null) return null;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !window.isFocused()) continue;
            AccessibilityNodeInfo root = window.getRoot();
            AccessibilityNodeInfo editor = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (editor != null && editor.isEditable() && editor.isEnabled() && editor.isVisibleToUser()) {
                return editor;
            }
            editor = findFocusedEditor(root);
            if (editor != null) return editor;
        }
        return null;
    }

    private AccessibilityNodeInfo findFocusedEditor(AccessibilityNodeInfo node) {
        if (node == null || !node.isVisibleToUser()) return null;
        if (node.isFocused() && node.isEditable() && node.isEnabled()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo editor = findFocusedEditor(node.getChild(i));
            if (editor != null) return editor;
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
        return tap(displayId, x, y, null);
    }

    boolean tap(int displayId, float x, float y, Runnable completed) {
        return tap(displayId, x, y, completed, null);
    }

    boolean tap(int displayId, float x, float y, Runnable completed, Runnable cancelled) {
        return tap(displayId, x, y, false, completed, cancelled);
    }

    boolean pointerTap(int displayId, float x, float y, boolean gyro, Runnable completed) {
        // Keep rapid thumb taps from cancelling the previous accessibility stroke.
        return tap(displayId, x, y, gyro, completed, null);
    }

    private boolean tap(int displayId, float x, float y, boolean gyro, Runnable completed, Runnable cancelled) {
        Path p = new Path();
        p.moveTo(x, y);
        return dispatch(displayId, new GestureDescription.StrokeDescription(p, 0, gyro ? 24 : 60),
                completed == null && cancelled == null ? null : new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gesture) {
                        // Accessibility editor queries can block the next thumb tap.
                        if (completed != null) ui.postDelayed(completed, gyro
                                ? android.view.ViewConfiguration.getDoubleTapTimeout() : 100);
                    }

                    @Override
                    public void onCancelled(GestureDescription gesture) {
                        if (cancelled != null) cancelled.run();
                    }
                });
    }

    int frontWindowId(int displayId) {
        AccessibilityWindowInfo window = frontApplicationWindow(displayId);
        return window == null ? -1 : window.getId();
    }

    boolean isForegroundWindow(int displayId, int windowId) {
        AccessibilityWindowInfo window = frontApplicationWindow(displayId);
        return window != null && window.getId() == windowId;
    }

    int confirmationWindow(int displayId, String front, ComponentName ownedTop) {
        if (front == null) return -1;
        boolean owned = WorkspaceSession.isLaunchConfirmation(ownedTop)
                && front.equals(ownedTop.getPackageName());
        if (!owned && !front.equals(promptPackage)) return -1;
        AccessibilityWindowInfo window = frontApplicationWindow(displayId);
        if (window == null || !front.equals(windowPackage(window))) return -1;
        return owned || window.getId() == promptWindow ? window.getId() : -1;
    }

    boolean tapForegroundConfirmation(int displayId, int windowId, String expectedPackage, float x, float y) {
        AccessibilityWindowInfo window = frontApplicationWindow(displayId);
        if (window == null || window.getId() != windowId || !expectedPackage.equals(windowPackage(window))) return false;
        android.graphics.Region region = new android.graphics.Region();
        window.getRegionInScreen(region);
        if (!region.contains((int) x, (int) y)) return false;

        Path path = new Path();
        path.moveTo(x, y);
        return dispatch(displayId, new GestureDescription.StrokeDescription(path, 0, 60),
                new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gesture) {
                        Log.i(TAG, "Confirmation touch completed on display " + displayId);
                    }

                    @Override
                    public void onCancelled(GestureDescription gesture) {
                        Log.i(TAG, "Confirmation touch cancelled on display " + displayId);
                    }
                });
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
        if (BackInputBridge.sendBack(displayId)) return true;
        if (tapNavigationBack(displayId)) return true;
        if (sendBackToFocusedApp(displayId)) return true;
        Display display = getSystemService(DisplayManager.class).getDisplay(displayId);
        if (display == null) return false;
        try {
            backFocus = new BackFocus(display, width, height);
            backFocus.start();
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot focus glasses display for Back", e);
            cancelPendingBack();
            return swipeNavigationBack(displayId, width, height);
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
                    if (backFocus == BackFocus.this && deadline == 0) fallback();
                }
            }, 500);
        }

        private void tapReceiver() {
            if (backFocus != this) return;
            if (!receiver.isAttachedToWindow()) {
                fallback();
                return;
            }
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
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    sendAfterFocus();
                }
            }, 60);
        }

        @Override
        public void onCancelled(GestureDescription gesture) {
            if (backFocus == this) fallback();
        }

        private void sendAfterFocus() {
            if (backFocus != this) return;
            if (sendBackToFocusedApp(displayId)) {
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
            swipeNavigationBack(displayId, width, height);
        }

        void removeWindow() {
            if (receiver.isAttachedToWindow()) manager.removeViewImmediate(receiver);
        }
    }

    private boolean tapNavigationBack(int displayId) {
        List<AccessibilityWindowInfo> windows = getWindowsOnAllDisplays().get(displayId);
        if (windows == null) return false;
        Rect bounds = new Rect();
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !"com.android.systemui".equals(String.valueOf(root.getPackageName()))) continue;
            for (AccessibilityNodeInfo button : root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/back")) {
                if (!button.isVisibleToUser() || !button.isEnabled()) continue;
                button.getBoundsInScreen(bounds);
                if (bounds.isEmpty()) continue;
                if (tap(displayId, bounds.exactCenterX(), bounds.exactCenterY())) {
                    Log.i(TAG, "back: navigation button on display=" + displayId);
                    return true;
                }
            }
        }
        return false;
    }

    private boolean swipeNavigationBack(int displayId, int width, int height) {
        Display display = getSystemService(DisplayManager.class).getDisplay(displayId);
        if (display == null) return false;
        WindowManager manager = createDisplayContext(display).getSystemService(WindowManager.class);
        android.graphics.Insets gesture = manager.getCurrentWindowMetrics().getWindowInsets()
                .getInsets(android.view.WindowInsets.Type.systemGestures());
        if (gesture.left <= 0 && gesture.right <= 0) {
            Log.w(TAG, "back: no navigation control or focused app on display=" + displayId);
            return false;
        }
        Path path = new Path();
        float y = height / 2f;
        boolean left = gesture.left > 0;
        path.moveTo(left ? 2f : width - 2f, y);
        path.lineTo(width * (left ? 0.30f : 0.70f), y);
        Log.i(TAG, "back: edge gesture on display=" + displayId);
        return dispatch(displayId, new GestureDescription.StrokeDescription(path, 0, 200));
    }

    private boolean sendBackToFocusedApp(int displayId) {
        SparseArray<List<AccessibilityWindowInfo>> screens = getWindowsOnAllDisplays();
        boolean found = false;
        for (int i = 0; i < screens.size(); i++) {
            for (AccessibilityWindowInfo window : screens.valueAt(i)) {
                if (!window.isFocused()) continue;
                if (screens.keyAt(i) != displayId) return false;
                if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        || window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) found = true;
            }
        }
        if (!found || !globalBack()) return false;
        Log.i(TAG, "back: focused app on display=" + displayId);
        return true;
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

    private android.widget.FrameLayout volumeOverlay;

    public boolean showCursor(int displayId, boolean fixedSbs) {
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
            if (!fixedSbs) {
                try {
                    WindowManager.LayoutParams bar = new WindowManager.LayoutParams();
                    bar.copyFrom(cursorParams);
                    android.graphics.Point size = new android.graphics.Point();
                    display.getRealSize(size);
                    bar.width = size.x;
                    bar.height = size.y / 4;
                    volumeOverlay = new android.widget.FrameLayout(dc);
                    volumeOverlay.addView(new VolumeHud(dc, false));
                    wm.addView(volumeOverlay, bar);
                } catch (RuntimeException e) {
                    volumeOverlay = null;
                    Log.w(TAG, "Cannot attach volume overlay", e);
                }
            }
            Log.i(TAG, "cursor overlay added on display " + displayId);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "showCursor failed: " + e);
            wm = null;
            cursorView = null;
            return false;
        }
    }

    public void moveCursor(float x, float y, int eyeWidth) {
        if (wm == null || cursorView == null || cursorParams == null) return;
        int hotspot = cursorView.hotspotPx;
        cursorParams.x = Math.round(x) - hotspot;
        cursorParams.y = Math.round(y) - hotspot;
        cursorView.clipToEye(cursorParams.x, eyeWidth);
        try {
            wm.updateViewLayout(cursorView, cursorParams);
            if (eyeWidth > 0) {
                if (rightCursor == null) {
                    CursorView eyeCursor = new CursorView(cursorView.getContext());
                    rightCursorParams = new WindowManager.LayoutParams();
                    rightCursorParams.copyFrom(cursorParams);
                    rightCursorParams.x += eyeWidth;
                    eyeCursor.clipToEye(cursorParams.x, eyeWidth);
                    wm.addView(eyeCursor, rightCursorParams);
                    rightCursor = eyeCursor;
                } else {
                    rightCursorParams.x = cursorParams.x + eyeWidth;
                    rightCursorParams.y = cursorParams.y;
                    rightCursor.clipToEye(cursorParams.x, eyeWidth);
                    wm.updateViewLayout(rightCursor, rightCursorParams);
                }
            } else {
                hideRightCursor();
            }
        } catch (Exception ignored) {
        }
    }

    private void hideRightCursor() {
        if (wm != null && rightCursor != null) {
            try {
                wm.removeView(rightCursor);
            } catch (RuntimeException ignored) {
            }
        }
        rightCursor = null;
        rightCursorParams = null;
    }

    public void hideCursor() {
        if (volumeOverlay != null) {
            try {
                wm.removeView(volumeOverlay);
            } catch (IllegalArgumentException ignored) {
                // Display already removed.
            }
            volumeOverlay = null;
        }
        hideRightCursor();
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
        private int clipLeft;
        private int clipRight;

        CursorView(Context context) {
            super(context);
            scale = getResources().getDisplayMetrics().density;
            sizePx = Math.round(36 * scale);
            hotspotPx = Math.round(4 * scale);
            clipRight = sizePx;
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

        void clipToEye(int relativeX, int eyeWidth) {
            int left = eyeWidth > 0 ? Math.max(0, -relativeX) : 0;
            int right = eyeWidth > 0 ? Math.min(sizePx, eyeWidth - relativeX) : sizePx;
            if (left == clipLeft && right == clipRight) return;
            clipLeft = left;
            clipRight = right;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.save();
            canvas.clipRect(clipLeft, 0, clipRight, sizePx);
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
