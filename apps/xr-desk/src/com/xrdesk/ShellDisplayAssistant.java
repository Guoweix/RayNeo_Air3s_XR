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
            | TRUSTED_DISPLAY;

    private final int deskUid;
    private final int userId;
    private volatile int browserUid = -1;
    private final Map<Integer, DisplayLease> displays = new HashMap<>();
    private DisplayManager manager;

    ShellDisplayAssistant(int deskUid, int userId) {
        this.deskUid = deskUid;
        this.userId = userId;
    }

    @Override public int reuseTask(String entry, int preferredTask, int displayId) {
        if (Binder.getCallingUid() != deskUid) throw new SecurityException("Unexpected task caller");
        if (displayId <= 0) return -1;
        synchronized (this) {
            DisplayLease lease = displays.get(displayId);
            if (lease != null && lease.uid != deskUid) return -1;
        }
        long identity = Binder.clearCallingIdentity();
        try {
            return ShellWorkspaceTasks.reuse(entry, preferredTask, displayId, userId);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.w(TAG, "Could not reuse Android task for " + entry, unavailable);
            return -1;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public android.os.Bundle workspaceTasks(int displayId) {
        if (Binder.getCallingUid() != deskUid) throw new SecurityException("Unexpected task caller");
        if (displayId <= 0) return null;
        synchronized (this) {
            DisplayLease lease = displays.get(displayId);
            if (lease != null && lease.uid != deskUid) return null;
        }
        long identity = Binder.clearCallingIdentity();
        try {
            return ShellWorkspaceTasks.snapshot(displayId, userId);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.w(TAG, "Cannot inspect workspace tasks", unavailable);
            return null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public IBinder prepareLaunch(int displayId, String entry) {
        if (Binder.getCallingUid() != deskUid) throw new SecurityException("Unexpected task caller");
        if (displayId <= 0 || entry == null) return null;
        long identity = Binder.clearCallingIdentity();
        try {
            return ShellWorkspaceTasks.prepare(displayId, entry);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.w(TAG, "Cannot track workspace launch", unavailable);
            return null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public boolean closeLaunchedTask(int displayId, int taskId, String entry, IBinder cookie) {
        if (Binder.getCallingUid() != deskUid) throw new SecurityException("Unexpected task caller");
        if (displayId <= 0) return false;
        synchronized (this) {
            DisplayLease lease = displays.get(displayId);
            if (lease != null && lease.uid != deskUid) return false;
        }
        long identity = Binder.clearCallingIdentity();
        try {
            return ShellWorkspaceTasks.closeLaunched(displayId, userId, taskId, entry, cookie);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.w(TAG, "Cannot close workspace task " + taskId, unavailable);
            return false;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private final ShellMediaRoutes media = new ShellMediaRoutes();

    @Override public android.os.Bundle mediaRoutes(String target) {
        if (Binder.getCallingUid() != deskUid) throw new SecurityException("Unexpected route caller");
        if (Build.VERSION.SDK_INT < 35 || userId != 0) return null;
        long identity = Binder.clearCallingIdentity();
        try {
            return media.request(target);
        } catch (RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "System media router unavailable", unavailable);
            return null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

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
            DisplayLease lease = new DisplayLease(uid, owner, display, id, width);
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
        // Android returns tasks from the public Desk display to the phone on removal.
        // Only the dedicated stereo browser output can discard its contents.
        int flags = stereo ? FLAGS | DESTROY_CONTENT_ON_REMOVAL : FLAGS;
        if (Build.VERSION.SDK_INT >= 34) {
            // Supply the content-only configuration directly. The convenience overload
            // looks up a display to mirror through the caller's Activity context.
            VirtualDisplayConfig config = new VirtualDisplayConfig.Builder(
                    name, width, RuntimeStereoOutput.EYE_HEIGHT, 160)
                    .setFlags(flags)
                    .setSurface(surface)
                    .build();
            return manager.createVirtualDisplay(config);
        }
        return manager.createVirtualDisplay(name, width, RuntimeStereoOutput.EYE_HEIGHT, 160, surface, flags);
    }

    @Override public synchronized boolean resizeDisplay(int displayId, int densityDpi) {
        if (Binder.getCallingUid() != deskUid) throw new SecurityException("Unexpected display caller");
        DisplayLease lease = displays.get(displayId);
        if (lease == null || lease.uid != deskUid || densityDpi < 160 || densityDpi > 320) return false;
        long identity = Binder.clearCallingIdentity();
        try {
            lease.display.resize(lease.width, RuntimeStereoOutput.EYE_HEIGHT, densityDpi);
            return true;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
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
        final int id, width;

        DisplayLease(int uid, IBinder owner, VirtualDisplay display, int id, int width) {
            this.uid = uid;
            this.owner = owner;
            this.display = display;
            this.id = id;
            this.width = width;
        }

        @Override public void binderDied() { release(this); }
    }
}
