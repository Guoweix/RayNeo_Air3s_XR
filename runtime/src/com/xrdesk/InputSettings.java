package com.xrdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

final class InputSettings {
    static final String GYRO = "gyro-enabled", SPEED = "gyro-sensitivity";
    static final Uri URI = Uri.parse("content://com.xrdesk.pointer");
    private final Context context;
    private final Bundle legacy = new Bundle();
    private Bundle state;
    private Runnable listener;
    private final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) {
            if (listener != null && refresh()) listener.run();
        }
    };

    InputSettings(Context context) {
        this.context = context;
        SharedPreferences old = context.getSharedPreferences("phone-pointer", Context.MODE_PRIVATE);
        legacy.putBoolean(GYRO, old.getBoolean(GYRO, false));
        legacy.putInt(SPEED, old.getInt(SPEED, 4));
        for (String key : new String[]{GYRO, SPEED}) {
            String revision = key + ".updated";
            legacy.putLong(revision, old.getLong(revision, old.contains(key) ? 1 : 0));
        }
        state = legacy;
        refresh();
    }

    void observe(Runnable update) {
        listener = update;
        try {
            context.getContentResolver().registerContentObserver(URI, false, observer);
        } catch (SecurityException unavailable) {
            // Desk can be missing when Browser is launched independently.
        }
        if (refresh()) update.run();
    }

    void stop() {
        listener = null;
        context.getContentResolver().unregisterContentObserver(observer);
    }

    private boolean refresh() {
        boolean enabled = gyroEnabled();
        int speed = sensitivity();
        call("import", null, legacy);
        return enabled != gyroEnabled() || speed != sensitivity();
    }

    private void call(String method, String key, Bundle args) {
        try {
            Bundle current = context.getContentResolver().call(URI, method, key, args);
            if (current != null) { state = current; return; }
        } catch (IllegalArgumentException | SecurityException unavailable) {
            // Keep the last confirmed values until the service is available.
        }
        if (key != null) {
            android.widget.Toast.makeText(context, "无法保存，请检查 XR Desk 服务", android.widget.Toast.LENGTH_SHORT).show();
            if (listener != null) listener.run();
        }
    }

    boolean gyroEnabled() { return state.getBoolean(GYRO); }
    int sensitivity() { return state.getInt(SPEED, 4); }

    void setGyro(boolean enabled) {
        Bundle value = new Bundle();
        value.putBoolean(GYRO, enabled);
        call("write", GYRO, value);
    }

    void setSensitivity(int speed) {
        Bundle value = new Bundle();
        value.putInt(SPEED, speed);
        call("write", SPEED, value);
    }
}
