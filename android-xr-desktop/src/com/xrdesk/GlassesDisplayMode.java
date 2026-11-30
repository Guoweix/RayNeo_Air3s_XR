package com.xrdesk;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;

import com.rayneo.imu.XrHidReports;
import com.rayneo.imu.XrProtocol;

final class GlassesDisplayMode {
    private GlassesDisplayMode() {}

    static boolean switchTo(Context context, boolean stereo) {
        UsbManager usb = context.getSystemService(UsbManager.class);
        if (usb == null) return false;
        for (UsbDevice device : usb.getDeviceList().values()) {
            if (device.getVendorId() == XrProtocol.VID && device.getProductId() == XrProtocol.PID) {
                return sendMode(context, usb, device, stereo);
            }
        }
        return false;
    }

    private static boolean sendMode(Context context, UsbManager usb, UsbDevice device, boolean stereo) {
        if (!usb.hasPermission(device)) {
            Intent result = new Intent("com.xrdesk.DISPLAY_MODE_PERMISSION").setPackage(context.getPackageName());
            usb.requestPermission(device, PendingIntent.getBroadcast(context, device.getDeviceId(),
                    result, PendingIntent.FLAG_IMMUTABLE));
            long deadline = SystemClock.uptimeMillis() + 15_000;
            while (!usb.hasPermission(device)) {
                if (SystemClock.uptimeMillis() >= deadline
                        || !usb.getDeviceList().containsKey(device.getDeviceName())) return false;
                SystemClock.sleep(150);
            }
        }
        // A browser IMU read may still be unwinding after the activity was closed.
        long deadline = SystemClock.uptimeMillis() + 2_000;
        do {
            UsbDeviceConnection connection = usb.openDevice(device);
            if (connection == null) return false;
            try {
                for (int i = 0; i < device.getInterfaceCount(); i++) {
                    UsbInterface hid = device.getInterface(i);
                    if (hid.getInterfaceClass() != UsbConstants.USB_CLASS_HID
                            || !connection.claimInterface(hid, true)) continue;
                    try {
                        UsbEndpoint out = XrHidReports.endpoint(hid, UsbConstants.USB_DIR_OUT);
                        int command = stereo ? XrProtocol.CMD_DISPLAY_3D : XrProtocol.CMD_DISPLAY_2D;
                        return XrHidReports.send(connection, hid, out, command, 0) == XrProtocol.REPORT_SIZE;
                    } finally {
                        connection.releaseInterface(hid);
                    }
                }
            } finally {
                connection.close();
            }
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < deadline);
        return false;
    }
}
