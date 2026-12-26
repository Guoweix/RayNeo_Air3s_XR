package com.xrdesk;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/** The runtime process is the only writer. Old per-app timestamps are used once per client. */
public final class PointerSettingsProvider extends ContentProvider {
    private SharedPreferences store;
    static volatile boolean magneticEnabled;
    static volatile int displayScale = 100;

    @Override public boolean onCreate() {
        store = getContext().getSharedPreferences("global-pointer", Context.MODE_PRIVATE);
        displayScale = CompositedDisplay.SCALES[CompositedDisplay.scaleIndex(store.getInt("display-scale", 100))];
        magneticEnabled = store.getBoolean("head-magnetic", true);
        return true;
    }

    @Override public synchronized Bundle call(String method, String arg, Bundle values) {
        String caller = getCallingPackage();
        if (!RuntimeClient.DESK.equals(caller) && !RuntimeClient.BROWSER.equals(caller)) {
            throw new SecurityException();
        }
        if ("display-scale".equals(method)) {
            Bundle result = new Bundle();
            if ("apply".equals(arg) && values != null) {
                int scale = values.getInt("percent");
                if (CompositedDisplay.SCALES[CompositedDisplay.scaleIndex(scale)] != scale)
                    throw new IllegalArgumentException("Unsupported display scale");
                displayScale = scale;
                store.edit().putInt("display-scale", scale).apply();
                result.putBoolean("active", XrRuntimeService.updateDisplayScale());
            }
            result.putInt("percent", displayScale);
            return result;
        }
        if ("head".equals(method)) {
            if ("enable".equals(arg)) {
                magneticEnabled = values.getBoolean("enabled");
                store.edit().putBoolean("head-magnetic", magneticEnabled).apply();
            }
            Bundle result = new Bundle();
            result.putBoolean("enabled", magneticEnabled);
            result.putString("status", HeadPoseBridge.INSTANCE.tracking(arg));
            return result;
        }
        if (method.startsWith("gestures.")) return gestures(method, "gyro".equals(arg), values);
        SharedPreferences.Editor edit = store.edit();
        boolean changed = false;
        if ("import".equals(method) && !store.getBoolean(caller, false)) {
            for (String key : new String[]{InputSettings.GYRO, InputSettings.SPEED}) {
                String revision = key + ".updated";
                if (values.getLong(revision) > store.getLong(revision, 0)) {
                    put(edit, key, values);
                    edit.putLong(revision, values.getLong(revision));
                    changed = true;
                }
            }
            edit.putBoolean(caller, true);
        } else if ("write".equals(method)) {
            put(edit, arg, values);
            edit.putLong(arg + ".updated", Long.MAX_VALUE);
            changed = true;
        }
        edit.apply();
        if (changed) getContext().getContentResolver().notifyChange(InputSettings.URI, null);
        Bundle result = new Bundle();
        result.putBoolean(InputSettings.GYRO, store.getBoolean(InputSettings.GYRO, false));
        result.putInt(InputSettings.SPEED, store.getInt(InputSettings.SPEED, 4));
        return result;
    }

    private Bundle gestures(String method, boolean gyro, Bundle args) {
        String name = gyro ? "gyro-gestures" : "touchpad-gestures";
        SharedPreferences prefs = getContext().getSharedPreferences(name + "-v2", Context.MODE_PRIVATE);
        GestureBindings profile = new GestureBindings(gyro);
        boolean migrate = prefs.getInt("version", 0) < 2;
        if (!"gestures.defaults".equals(method)) {
            if (migrate) profile.migrate(getContext().getSharedPreferences(name, Context.MODE_PRIVATE));
            else for (GestureBindings.Gesture g : profile.map.keySet()) {
                String value = prefs.getString(g.name(), null);
                if (value == null) continue;
                try {
                    GestureBindings.Action a = GestureBindings.Action.valueOf(value);
                    if (g.accepts(gyro, a)) profile.map.put(g, a);
                } catch (IllegalArgumentException ignored) { /* Keep this gesture's default. */ }
            }
        }
        if ("gestures.bind".equals(method)) {
            profile.set(GestureBindings.Gesture.valueOf(args.getString("gesture")),
                    GestureBindings.Action.valueOf(args.getString("action")), args.getBoolean("pair"));
        } else if (!"gestures.read".equals(method) && !"gestures.defaults".equals(method)) {
            throw new IllegalArgumentException(method);
        }
        if (migrate || !"gestures.read".equals(method)) {
            SharedPreferences.Editor edit = prefs.edit().clear().putInt("version", 2);
            profile.map.forEach((g, a) -> edit.putString(g.name(), a.name()));
            edit.apply();
            if (!"gestures.read".equals(method)) getContext().getContentResolver().notifyChange(GestureBindings.URI, null);
        }
        return profile.snapshot();
    }

    private void put(SharedPreferences.Editor edit, String key, Bundle values) {
        if (InputSettings.GYRO.equals(key)) edit.putBoolean(key, values.getBoolean(key));
        else if (InputSettings.SPEED.equals(key)) edit.putInt(key, Math.max(0, Math.min(12, values.getInt(key))));
        else throw new IllegalArgumentException(key);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
