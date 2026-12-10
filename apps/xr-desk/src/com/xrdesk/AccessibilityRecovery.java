package com.xrdesk;

import android.Manifest;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.util.Log;

import java.util.Arrays;

final class AccessibilityRecovery {
    private static final String ENABLED = "recover_after_swipe";
    private static final byte[] INPUT_CONNECTED = {1};
    private static boolean checkedLauncherStart;

    private AccessibilityRecovery() {}

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("accessibility_recovery", Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context context) {
        return preferences(context).getBoolean(ENABLED, false);
    }

    static boolean canWriteSettings(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    static void setEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(ENABLED, enabled).apply();
        recordConnection(context, enabled && XrInputService.get() != null);
    }

    static void recordConnection(Context context, boolean connected) {
        try {
            context.getSystemService(ActivityManager.class)
                    .setProcessStateSummary(connected ? INPUT_CONNECTED : null);
        } catch (RuntimeException failure) {
            Log.w(XrInputService.TAG, "Could not record accessibility connection", failure);
        }
    }

    static void onLauncherStart(Context context) {
        if (checkedLauncherStart) return;
        checkedLauncherStart = true;
        if (!isEnabled(context) || !canWriteSettings(context) || XrInputService.get() != null) return;

        try {
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            for (ApplicationExitInfo exit :
                    manager.getHistoricalProcessExitReasons(context.getPackageName(), 0, 0)) {
                if (!context.getPackageName().equals(exit.getProcessName())) continue;
                if (shouldRestore(exit.getReason(), exit.getDescription(), exit.getProcessStateSummary(),
                        context.getPackageName())) {
                    restoreMissingService(context);
                }
                return;
            }
        } catch (RuntimeException failure) {
            Log.w(XrInputService.TAG, "Could not restore accessibility after a recent-task swipe", failure);
        }
    }

    static boolean shouldRestore(int reason, String description, byte[] state, String packageName) {
        return reason == ApplicationExitInfo.REASON_USER_REQUESTED
                && description != null
                && description.endsWith("stop " + packageName + " due to SwipeUpClean")
                && Arrays.equals(state, INPUT_CONNECTED);
    }

    static void restoreMissingService(Context context) {
        String key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
        String enabled = Settings.Secure.getString(context.getContentResolver(), key);
        if (XrInputService.isListed(context, enabled)) return;

        String input = new ComponentName(context, XrInputService.class).flattenToShortString();
        String updated = enabled == null || enabled.isEmpty() ? input : enabled + ":" + input;
        if (Settings.Secure.putString(context.getContentResolver(), key, updated)) {
            Log.i(XrInputService.TAG, "Restored XR Desk Input after recent-task swipe");
        } else {
            Log.w(XrInputService.TAG, "System rejected restoring XR Desk Input");
        }
    }
}
