package com.xrdesk;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** The Runtime's fullscreen window on the glasses display. */
public final class RuntimeOutputActivity extends Activity {
    private XrRuntimeService host;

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
        if (host != null) host.detachOutput(this);
        super.onDestroy();
    }
}
