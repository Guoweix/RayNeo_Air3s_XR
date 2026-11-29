package com.xrdesk;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.view.Display;

import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

final class BackInputBridge {
    static final int SHELL_UID = 2000;
    static final String AUTHORITY = "com.xrdesk.back";
    static final String DESCRIPTOR = "com.xrdesk.BackInput";
    static final int SEND_BACK = IBinder.FIRST_CALL_TRANSACTION;
    static final String HELPER = "helper";
    static final String CLIENT = "client";

    private static final ExecutorService input = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean inFlight = new AtomicBoolean();
    private static volatile IBinder helper;
    private static volatile boolean enabled = true;

    static void setEnabled(boolean value) {
        enabled = value;
    }

    static boolean isEnabled() {
        return enabled;
    }

    static void register(IBinder binder) {
        helper = binder;
    }

    static boolean isReady() {
        IBinder connected = helper;
        return connected != null && connected.pingBinder();
    }

    static boolean sendBack(int displayId) {
        IBinder connected = helper;
        if (!enabled || displayId <= Display.DEFAULT_DISPLAY || connected == null || !connected.isBinderAlive()) {
            return false;
        }
        if (!inFlight.compareAndSet(false, true)) return true;
        input.execute(new Runnable() {
            @Override
            public void run() {
                Parcel request = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    if (!enabled) return;
                    request.writeInterfaceToken(DESCRIPTOR);
                    request.writeInt(displayId);
                    if (!connected.transact(SEND_BACK, request, reply, 0)) {
                        throw new RemoteException("Unsupported Back helper transaction");
                    }
                    reply.readException();
                    if (reply.readInt() == 1) {
                        Log.i(XrInputService.TAG, "back: shell input on display=" + displayId);
                    } else {
                        Log.w(XrInputService.TAG, "back: shell input failed on display=" + displayId);
                    }
                } catch (RemoteException | RuntimeException e) {
                    Log.w(XrInputService.TAG, "Back helper unavailable", e);
                } finally {
                    reply.recycle();
                    request.recycle();
                    inFlight.set(false);
                }
            }
        });
        return true;
    }
}
