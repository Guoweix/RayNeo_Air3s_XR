package com.xrdesk;

import android.app.Activity;
import android.graphics.PixelFormat;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** The Runtime's fullscreen window on the glasses display. */
public final class RuntimeOutputActivity extends Activity {
    private XrRuntimeService host;
    private FrameLayout overlay;

    @Override public void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (isFinishing()) return;
        // Keep the HUD in a separate transparent panel above the compositor surface.
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                getWindowManager().getCurrentWindowMetrics().getBounds().height() / 4,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP;
        params.token = getWindow().getDecorView().getWindowToken();
        overlay = new FrameLayout(this);
        overlay.addView(new VolumeHud(this, true));
        getWindowManager().addView(overlay, params);
    }


    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        host = XrRuntimeService.outputHost();
        if (host == null || !host.attachOutput(this, getIntent().getIntExtra("launch", -1))) {
            finishAndRemoveTask();
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) return;
        WindowInsetsController insets = getWindow().getInsetsController();
        if (insets != null) {
            insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            insets.hide(WindowInsets.Type.systemBars());
        }
    }

    @Override protected void onDestroy() {
        if (overlay != null) getWindowManager().removeView(overlay);
        if (host != null) host.detachOutput(this);
        super.onDestroy();
    }
}
