package com.xrdesk;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

/** Android 14+. Mirror only the phone IME window, never the underlying phone screen. */
final class ImeCandidateStrip implements Runnable {
    // Window capture is rate limited by Android. Keep the last frame on a short interval error.
    private static final int CAPTURE_INTERVAL_MS = 350;
    private final XrInputService service;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final int target;
    private WindowManager manager;
    private Strip view;
    private boolean stopped;
    private boolean pending;
    private long nextCapture;

    ImeCandidateStrip(XrInputService service, int target) {
        this.service = service;
        this.target = target;
    }

    void stop() {
        stopped = true;
        ui.removeCallbacks(this);
        hide();
    }

    private void hide() {
        if (view == null) return;
        if (view.isAttachedToWindow()) manager.removeViewImmediate(view);
        view = null;
    }

    void refresh() {
        if (stopped || pending) return;
        ui.removeCallbacks(this);
        ui.post(this);
    }

    private AccessibilityWindowInfo source() {
        for (AccessibilityWindowInfo w : service.getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            AccessibilityNodeInfo field = service.focusedEditable(target);
            if (field != null && !field.isPassword()) return w;
        }
        return null;
    }

    @Override public void run() {
        AccessibilityWindowInfo ime = source();
        if (ime == null) {
            hide();
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now < nextCapture) {
            ui.postAtTime(this, nextCapture);
            return;
        }
        nextCapture = now + CAPTURE_INTERVAL_MS;
        int id = ime.getId();
        pending = true;
        service.takeScreenshotOfWindow(id, service.getMainExecutor(),
                new AccessibilityService.TakeScreenshotCallback() {
            @Override public void onSuccess(AccessibilityService.ScreenshotResult result) {
                pending = false;
                try (HardwareBuffer buffer = result.getHardwareBuffer()) {
                    if (stopped) return;
                    AccessibilityWindowInfo current = source();
                    if (current == null || current.getId() != id) {
                        hide();
                        refresh();
                        return;
                    }
                    Rect bounds = new Rect();
                    current.getBoundsInScreen(bounds);
                    Bitmap frame = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                    if (frame != null && !bounds.isEmpty()) show(frame, bounds);
                    else hide();
                    ui.postAtTime(ImeCandidateStrip.this, nextCapture);
                }
            }
            @Override public void onFailure(int code) {
                pending = false;
                if (!stopped && code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                    ui.postDelayed(ImeCandidateStrip.this, CAPTURE_INTERVAL_MS);
                } else {
                    hide();
                }
            }
        });
    }

    private void show(Bitmap frame, Rect bounds) {
        if (view == null) {
            Display display = service.getSystemService(DisplayManager.class).getDisplay(target);
            if (display == null) return;
            Context dc = service.createDisplayContext(display);
            manager = dc.getSystemService(WindowManager.class);
            Rect screen = manager.getMaximumWindowMetrics().getBounds();
            int width = Math.min(screen.width() * 4 / 5, screen.height());
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    width, screen.height() / 6, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            params.y = screen.height() / 24;
            params.setTitle("XR Desk IME");
            Strip strip = new Strip(dc);
            try {
                manager.addView(strip, params);
            } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException gone) {
                return;
            }
            view = strip;
        }
        // IME surfaces can include transparent space above the touchable keyboard.
        int top = Math.max(0, frame.getHeight() - bounds.height());
        int height = bounds.height();
        MainActivity phone = WorkspaceSession.get(service).controls;
        if (phone != null) {
            WindowMetrics metrics = phone.getWindowManager().getMaximumWindowMetrics();
            int nav = metrics.getWindowInsets().getInsets(WindowInsets.Type.navigationBars()).bottom;
            if (bounds.bottom >= metrics.getBounds().bottom && height > nav) height -= nav;
        }
        height = Math.min(height, Math.round(64 * service.getResources().getDisplayMetrics().density));
        view.src.set(0, top, frame.getWidth(), Math.min(frame.getHeight(), top + height));
        view.frame = frame;
        view.invalidate();
    }

    private static final class Strip extends View {
        final Rect src = new Rect();
        final Rect dst = new Rect();
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        Bitmap frame;

        Strip(Context context) { super(context); }

        @Override protected void onDraw(Canvas canvas) {
            if (frame == null || src.isEmpty() || !canvas.isHardwareAccelerated()) return;
            float scale = Math.min((float) getWidth() / src.width(), (float) getHeight() / src.height());
            int left = (getWidth() - Math.round(src.width() * scale)) / 2;
            dst.set(left, getHeight() - Math.round(src.height() * scale), getWidth() - left, getHeight());
            canvas.drawBitmap(frame, src, dst, paint);
        }
    }
}
