package com.xrdesk;

import android.app.Activity;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.View;

final class CompositedDisplay {
    static final String EXTRA_FIXED_SBS = "com.xrdesk.extra.FIXED_SBS";
    static final String DISPLAY_PREFIX = "XR Desk compositor input";

    static final int[] SCALES = {100, 110, 125, 150, 175, 200};

    static int scaleIndex(int percent) {
        for (int i = 0; i < SCALES.length; i++) if (SCALES[i] == percent) return i;
        return 0;
    }

    private CompositedDisplay() {}

    static String name(boolean stereo) {
        return DISPLAY_PREFIX + (stereo ? " SBS" : " mono");
    }

    static boolean hasDeskInput(Context context) {
        DisplayManager displays = context.getSystemService(DisplayManager.class);
        for (Display display : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (display.isValid() && name(false).equals(display.getName())) return true;
        }
        return false;
    }

    static void afterFrame(Activity activity, Runnable present) {
        View decor = activity.getWindow().getDecorView();
        decor.getViewTreeObserver().registerFrameCommitCallback(() -> decor.post(present));
        decor.invalidate();
    }
}
