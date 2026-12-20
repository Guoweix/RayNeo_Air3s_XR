package com.xrdesk;

import android.content.Context;
import android.os.Bundle;
import android.util.AtomicFile;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Durable navigation only. WebView bundles, forms and XR state stay in memory. */
final class BrowserSessionStore {
    private static final java.util.concurrent.Executor writer = Executors.newSingleThreadExecutor();
    private static volatile Bundle latest;
    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "browser-tabs.json"));
    }

    static void save(Context context, Bundle snapshot) {
        latest = snapshot;
        AtomicFile target = file(context);
        writer.execute(() -> {
            if (latest != snapshot) return;
            FileOutputStream output = null;
            try {
                JSONArray pages = new JSONArray();
                for (Bundle tab : snapshot.<Bundle>getParcelableArrayList("pages")) {
                    pages.put(new JSONObject().put("history", new JSONArray(tab.getStringArrayList("history")))
                            .put("index", tab.getInt("index")).put("y", tab.getInt("y")));
                }
                byte[] data = new JSONObject().put("version", 1).put("pages", pages)
                        .put("selected", snapshot.getInt("selected")).toString().getBytes(StandardCharsets.UTF_8);
                output = target.startWrite();
                output.write(data);
                target.finishWrite(output);
            } catch (Exception failure) {
                if (output != null) target.failWrite(output);
                Log.w("XRDeskTabs", "Cannot save tabs", failure);
            }
        });
    }

    static Bundle read(Context context, int limit) {
        if (latest != null) return latest;
        try {
            JSONObject state = new JSONObject(new String(file(context).readFully(), StandardCharsets.UTF_8));
            if (state.optInt("version") != 1) return null;
            JSONArray pages = state.getJSONArray("pages");
            ArrayList<Bundle> valid = new ArrayList<>();
            int selected = 0;
            for (int i = 0; i < pages.length() && valid.size() < limit; i++) {
                JSONObject page = pages.optJSONObject(i);
                if (page == null) continue;
                JSONArray entries = page.optJSONArray("history");
                if (entries == null) continue;
                ArrayList<String> history = new ArrayList<>();
                int index = -1;
                for (int j = 0; j < entries.length(); j++) {
                    String url = entries.optString(j, "");
                    if (!BrowserActivity.isHttps(url)) continue;
                    if (j == page.optInt("index", -1)) index = history.size();
                    history.add(url);
                }
                if (history.isEmpty()) continue;
                if (index < 0) index = history.size() - 1;
                Bundle tab = new Bundle();
                tab.putStringArrayList("history", history);
                tab.putInt("index", index);
                tab.putString("url", history.get(index));
                tab.putInt("y", Math.max(0, page.optInt("y")));
                if (i == state.optInt("selected")) selected = valid.size();
                valid.add(tab);
            }
            if (valid.isEmpty()) return null;
            Bundle saved = new Bundle();
            saved.putParcelableArrayList("pages", valid);
            saved.putInt("selected", selected);
            return saved;
        } catch (java.io.FileNotFoundException firstLaunch) {
            return null;
        } catch (Exception invalid) {
            Log.w("XRDeskTabs", "Ignoring invalid tab snapshot", invalid);
            return null;
        }
    }
}
