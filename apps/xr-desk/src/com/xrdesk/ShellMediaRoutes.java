package com.xrdesk;

import android.content.Context;
import android.content.ContextWrapper;
import android.media.MediaRoute2Info;
import android.media.MediaRouter2;
import android.os.Bundle;
import android.os.UserHandle;

import java.util.ArrayList;

/** Uses Android's own local media session. No audio policy or volume overrides. */
final class ShellMediaRoutes {
    private volatile MediaRouter2 router;

    // app_process has no Application. Supply the shell identity for the proxy router.
    private static final class ShellContext extends ContextWrapper {
        ShellContext() { super(null); }
        @Override public Context getApplicationContext() { return this; }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return getPackageName(); }
        public UserHandle getUser() { return android.os.Process.myUserHandle(); }
    }

    synchronized Bundle request(String target) {
        if (router == null) {
            router = MediaRouter2.getInstance(new ShellContext(), RuntimeClient.DESK,
                    Runnable::run, () -> router = null);
        }
        MediaRouter2 current = router;
        MediaRouter2.RoutingController controller = current.getSystemController();
        Bundle result = new Bundle();
        ArrayList<Bundle> rows = new ArrayList<>();
        for (MediaRoute2Info route : controller.getSelectedRoutes()) {
            if (route.isSystemRoute()) rows.add(item(route, true));
        }
        for (MediaRoute2Info route : controller.getTransferableRoutes()) {
            if (!route.isSystemRoute()) continue;
            rows.add(item(route, false));
            if (route.getId().equals(target)) {
                current.transferTo(route);
                result.putBoolean("sent", true);
                break;
            }
        }
        result.putParcelableArrayList("routes", rows);
        return result;
    }

    private static Bundle item(MediaRoute2Info route, boolean selected) {
        Bundle row = new Bundle();
        row.putString("id", route.getId());
        row.putString("name", route.getName().toString());
        row.putInt("type", route.getType());
        row.putBoolean("selected", selected);
        return row;
    }
}
