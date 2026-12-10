package com.xrdesk;

import android.content.Context;
import android.content.ContextWrapper;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;
import android.view.Surface;

import java.util.HashMap;
import java.util.Map;

/** Owns the virtual displays for the current Desk session in the ADB shell process. */
final class ShellDisplayAssistant extends IDisplayAssistant.Stub {
    private static final String TAG = "XRDeskDisplay";
    private static final int TRUSTED_DISPLAY = 1 << 10;
    private static final int DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
            | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            | TRUSTED_DISPLAY | DESTROY_CONTENT_ON_REMOVAL;

    private final int deskUid;
    private volatile int browserUid = -1;
    private final Map<Integer, DisplayLease> displays = new HashMap<>();
    private DisplayManager manager;

    ShellDisplayAssistant(int deskUid) { this.deskUid = deskUid; }

    void setBrowserUid(int uid) { browserUid = uid; }

    private int authorizedCaller() {
        int uid = Binder.getCallingUid();
        if (uid != deskUid && uid != browserUid) throw new SecurityException("Unexpected display caller");
        return uid;
    }

    @Override public synchronized int createDisplay(IBinder owner, boolean stereo, Surface surface) {
        long identity = 0;
        boolean authorized = false;
        try {
            int uid = authorizedCaller();
            if (Build.VERSION.SDK_INT < 33 || owner == null || surface == null || !surface.isValid()) return -1;
            identity = Binder.clearCallingIdentity();
            authorized = true;
            if (manager == null) {
                Context shell = new ContextWrapper(null) {
                    @Override public String getPackageName() { return "com.android.shell"; }
                };
                manager = DisplayManager.class.getConstructor(Context.class).newInstance(shell);
            }
            int width = RuntimeStereoOutput.EYE_WIDTH * (stereo ? 2 : 1);
            VirtualDisplay display = createVirtualDisplay(stereo, width, surface);
            if (display == null) return -1;
            int id = display.getDisplay().getDisplayId();
            DisplayLease lease = new DisplayLease(uid, owner, display, id);
            try {
                owner.linkToDeath(lease, 0);
            } catch (RemoteException dead) {
                display.release();
                return -1;
            }
            displays.put(id, lease);
            Log.i(TAG, "shell created display=" + id + " width=" + width);
            return id;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "Unable to create trusted virtual display", failure);
            return -1;
        } finally {
            if (authorized) Binder.restoreCallingIdentity(identity);
            if (surface != null) surface.release();
        }
    }

    private VirtualDisplay createVirtualDisplay(boolean stereo, int width, Surface surface) {
        String name = CompositedDisplay.name(stereo);
        if (Build.VERSION.SDK_INT >= 34) {
            // Supply the content-only configuration directly. The convenience overload
            // looks up a display to mirror through the caller's Activity context.
            VirtualDisplayConfig config = new VirtualDisplayConfig.Builder(
                    name, width, RuntimeStereoOutput.EYE_HEIGHT, 160)
                    .setFlags(FLAGS)
                    .setSurface(surface)
                    .build();
            return manager.createVirtualDisplay(config);
        }
        return manager.createVirtualDisplay(name, width, RuntimeStereoOutput.EYE_HEIGHT, 160, surface, FLAGS);
    }

    @Override public synchronized void releaseDisplay(int displayId) {
        int uid = authorizedCaller();
        DisplayLease lease = displays.get(displayId);
        if (lease != null && lease.uid == uid) release(lease);
    }

    private synchronized void release(DisplayLease lease) {
        if (!displays.remove(lease.id, lease)) return;
        lease.owner.unlinkToDeath(lease, 0);
        lease.display.release();
    }

    private final class DisplayLease implements IBinder.DeathRecipient {
        final int uid;
        final IBinder owner;
        final VirtualDisplay display;
        final int id;

        DisplayLease(int uid, IBinder owner, VirtualDisplay display, int id) {
            this.uid = uid;
            this.owner = owner;
            this.display = display;
            this.id = id;
        }

        @Override public void binderDied() { release(this); }
    }
}
