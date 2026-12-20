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

    @Override public boolean onCreate() {
        store = getContext().getSharedPreferences("global-pointer", Context.MODE_PRIVATE);
        return true;
    }

    @Override public synchronized Bundle call(String method, String arg, Bundle values) {
        String caller = getCallingPackage();
        if (!RuntimeClient.DESK.equals(caller) && !RuntimeClient.BROWSER.equals(caller)) {
            throw new SecurityException();
        }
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
