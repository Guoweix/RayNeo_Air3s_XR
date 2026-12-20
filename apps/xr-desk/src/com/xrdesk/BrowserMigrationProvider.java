package com.xrdesk;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

public final class BrowserMigrationProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!RuntimeClient.BROWSER.equals(getCallingPackage())) return null;
        if ("browserWorkspace".equals(method) && arg != null && extras != null) {
            int tabs = extras.getInt("tabs");
            if (tabs < 1 || tabs > 3) return null;
            boolean active = extras.getBoolean("active");
            SharedPreferences.Editor update = getContext().getSharedPreferences("xrWorkspace", 0)
                    .edit().putInt("tabs", tabs).putString("session", arg);
            if (active) update.putBoolean("hidden", false);
            update.apply();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(
                    () -> WorkspaceSession.browserChanged(active));
            return Bundle.EMPTY;
        }
        if ("takeGlassesScreenshot".equals(method)) return takeGlassesScreenshot();
        if (!"browserPreferences".equals(method)) return null;
        SharedPreferences old = getContext().getSharedPreferences("BrowserActivity", Context.MODE_PRIVATE);
        Bundle result = new Bundle();
        result.putString("bookmarks", old.getString("bookmarks", "[]"));
        result.putString("recentVisits", old.getString("recentVisits", "[]"));
        return result;
    }

    private Bundle takeGlassesScreenshot() {
        Bundle result = new Bundle();
        XrInputService service = XrInputService.get();
        android.view.Display display = XrRuntimeService.findGlasses(getContext());
        if (service == null) {
            result.putString("message", XrInputService.unavailableMessage(getContext()));
        } else if (display == null) {
            result.putString("message", "眼镜未连接");
        } else {
            DeskScreenshot.capture(service, display.getDisplayId(), message ->
                    android.widget.Toast.makeText(service, message, android.widget.Toast.LENGTH_SHORT).show());
        }
        return result;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
