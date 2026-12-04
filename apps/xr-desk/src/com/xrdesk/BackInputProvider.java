package com.xrdesk;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;

public final class BackInputProvider extends ContentProvider {
    private final IBinder lifetime = new Binder();

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != BackInputBridge.SHELL_UID) {
            throw new SecurityException("Only ADB shell can register the Back helper");
        }
        Bundle result = new Bundle();
        if ("register".equals(method)) {
            IBinder helper = extras == null ? null : extras.getBinder(BackInputBridge.HELPER);
            if (helper == null) throw new IllegalArgumentException("Missing Back helper");
            BackInputBridge.register(helper);
            result.putBinder(BackInputBridge.CLIENT, lifetime);
        } else if ("status".equals(method)) {
            result.putBoolean("ready", BackInputBridge.isReady());
        } else {
            throw new UnsupportedOperationException(method);
        }
        return result;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        throw new UnsupportedOperationException();
    }

    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
