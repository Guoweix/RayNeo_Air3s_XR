package com.xrdesk;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

public final class RecoveryProvider extends ContentProvider {
    interface Listener {
        boolean assistantStarting();
        boolean assistantFailed();
        void fixedSbsPreferenceChanged(boolean enabled);
        void globalPreferencesChanged();
    }

    static volatile Listener listener;

    // Keep the original Desk file and keys for existing installations.
    private static android.content.SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
    }

    static boolean fixedSbs(Context context) {
        return preferences(context).getBoolean("fixed_sbs", false);
    }

    static boolean backEnabled(Context context) {
        return preferences(context).getBoolean("back_enabled", true);
    }

    static GestureBindings profile(Context context, boolean gyro) {
        return new GestureBindings(context.getSharedPreferences(
                gyro ? "gyro-gestures" : "touchpad-gestures", Context.MODE_PRIVATE));
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        String caller = getCallingPackage();
        if (!RuntimeClient.DESK.equals(caller) && !RuntimeClient.BROWSER.equals(caller)) {
            throw new SecurityException("Unknown recovery settings client");
        }
        long token = android.os.Binder.clearCallingIdentity();
        try {
            if (method.startsWith("global.")) return global(context, method.substring(7), arg, extras);
            if (RecoverySettings.SET_ENABLED.equals(method)) {
                AccessibilityRecovery.setEnabled(context, extras.getBoolean("enabled"));
            } else if (RecoverySettings.GRANT.equals(method)) {
                if (WirelessBackAccess.isPaired(context) && !AccessibilityRecovery.canWriteSettings(context)) {
                    try {
                        WirelessBackAccess.grantRecovery(context);
                    } catch (Exception failure) {
                        if (!AccessibilityRecovery.canWriteSettings(context)) {
                            WirelessBackAccess.logFailure("Grant recovery permission", failure);
                        }
                    }
                }
            } else if (!RecoverySettings.STATE.equals(method)) {
                throw new IllegalArgumentException(method);
            }
            Bundle result = new Bundle();
            result.putBoolean("enabled", AccessibilityRecovery.isEnabled(context));
            result.putBoolean("paired", WirelessBackAccess.isPaired(context));
            result.putBoolean("granted", AccessibilityRecovery.canWriteSettings(context));
            return result;
        } finally {
            android.os.Binder.restoreCallingIdentity(token);
        }
    }

    private Bundle global(Context context, String method, String profile, Bundle args) {
        if ("bindings".equals(method) || "bind".equals(method) || "defaults".equals(method)) {
            return bindings(context, method, "gyro".equals(profile), args);
        }
        android.content.SharedPreferences prefs = preferences(context);
        Bundle result = new Bundle();
        switch (method) {
            case "mediaRoutes":
                IDisplayAssistant assistant = BackInputBridge.displayAssistant();
                if (assistant == null) return null;
                try {
                    return assistant.mediaRoutes(args == null ? null : args.getString("target"));
                } catch (android.os.RemoteException | RuntimeException disconnected) {
                    return null;
                }
            case "wireless":
                result.putString("accessibility", XrInputService.get() == null
                        ? XrInputService.unavailableMessage(context) : "XR Desk Input 已启用");
                Listener current = listener;
                if (current != null) {
                    result.putBoolean("starting", current.assistantStarting());
                    result.putBoolean("failed", current.assistantFailed());
                }
                break;
            case "overlay":
                XrInputService service = XrInputService.get();
                if (service == null) result.putString("error", XrInputService.unavailableMessage(context));
                else new android.os.Handler(android.os.Looper.getMainLooper()).post(service::showWirelessPairingPanel);
                return result;
            case "notification":
                if (context.getSystemService(android.app.NotificationManager.class).areNotificationsEnabled()) {
                    WirelessPairingReceiver.begin(context);
                } else {
                    result.putBoolean("needsNotification", true);
                }
                return result;
            case "sbs":
                boolean fixed = args.getBoolean("enabled");
                prefs.edit().putBoolean("fixed_sbs", fixed).apply();
                onDesk(desk -> desk.fixedSbsPreferenceChanged(fixed));
                break;
            case "back":
                boolean enabled = args.getBoolean("enabled");
                prefs.edit().putBoolean("back_enabled", enabled).apply();
                BackInputBridge.setEnabled(enabled);
                break;
            case "pair":
            case "connect":
                try {
                    int port = args.getInt("port");
                    if ("pair".equals(method)) {
                        String code = args.getString("code", "");
                        if (!code.matches("[0-9]{6}") || !WirelessBackAccess.pair(context, code, port)) {
                            result.putString("error", "配对失败，请重新获取配对码");
                        } else WirelessPairingReceiver.cancel(context);
                    } else if (BackInputBridge.isSessionOpen()) {
                        WirelessBackAccess.start(context, port);
                    }
                } catch (Exception failure) {
                    WirelessBackAccess.logFailure(method, failure);
                    result.putString("error", "请确认无线调试已开启，并检查端口或重新配对");
                }
                break;
            default: throw new IllegalArgumentException(method);
        }
        result.putBoolean("paired", WirelessBackAccess.isPaired(context));
        result.putBoolean("ready", BackInputBridge.isReady());
        result.putBoolean("session", BackInputBridge.isSessionOpen());
        result.putBoolean("back", backEnabled(context));
        result.putBoolean("sbs", fixedSbs(context));
        result.putBoolean("sbsConfigured", prefs.contains("fixed_sbs"));
        return result;
    }

    private synchronized Bundle bindings(Context context, String method, boolean gyro, Bundle args) {
        GestureBindings bindings = profile(context, gyro);
        Bundle result = new Bundle();
        if ("bind".equals(method)) {
            GestureBindings.Action action = GestureBindings.Action.valueOf(args.getString("action"));
            GestureBindings.Gesture gesture = GestureBindings.Gesture.valueOf(args.getString("gesture"));
            GestureBindings.Action owner = bindings.actionFor(gesture);
            if (owner != null && owner != action) result.putString("conflict", owner.label);
            else bindings.set(action, gesture);
        } else if ("defaults".equals(method)) {
            bindings.restoreDefaults();
        }
        if (!"bindings".equals(method)) onDesk(Listener::globalPreferencesChanged);
        for (GestureBindings.Action action : GestureBindings.Action.values()) {
            result.putString(action.name(), bindings.gestureFor(action).name());
        }
        return result;
    }

    private void onDesk(java.util.function.Consumer<Listener> update) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            Listener current = listener;
            if (current != null) update.accept(current);
        });
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
