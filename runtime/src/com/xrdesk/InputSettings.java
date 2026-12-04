package com.xrdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

final class InputSettings {
    private static final String[] KEYS = {"gyro-enabled", "gyro-sensitivity"};
    private final SharedPreferences preferences;

    InputSettings(Context context) {
        preferences = context.getSharedPreferences("phone-pointer", Context.MODE_PRIVATE);
    }

    boolean gyroEnabled() { return preferences.getBoolean("gyro-enabled", false); }

    int sensitivity() { return preferences.getInt("gyro-sensitivity", 4); }

    void setGyro(boolean enabled) {
        preferences.edit().putBoolean(KEYS[0], enabled).putLong(revision(KEYS[0]), System.currentTimeMillis()).apply();
    }

    void setSensitivity(int value) {
        preferences.edit().putInt(KEYS[1], value).putLong(revision(KEYS[1]), System.currentTimeMillis()).apply();
    }

    synchronized Bundle snapshot() {
        Bundle data = new Bundle();
        data.putBoolean(KEYS[0], gyroEnabled());
        data.putInt(KEYS[1], sensitivity());
        for (String key : KEYS) {
            data.putLong(revision(key), preferences.getLong(revision(key), preferences.contains(key) ? 1 : 0));
        }
        return data;
    }

    synchronized boolean merge(Bundle data) {
        if (data == null) return false;
        Bundle current = snapshot();
        SharedPreferences.Editor editor = preferences.edit();
        boolean changed = false;
        for (String key : KEYS) {
            String revision = revision(key);
            if (data.getLong(revision) <= current.getLong(revision)) continue;
            if (KEYS[0].equals(key)) editor.putBoolean(key, data.getBoolean(key));
            else editor.putInt(key, Math.max(0, Math.min(8, data.getInt(key, 4))));
            editor.putLong(revision, data.getLong(revision));
            changed = true;
        }
        if (changed) editor.apply();
        return changed;
    }

    private static String revision(String key) { return key + ".updated"; }
}
