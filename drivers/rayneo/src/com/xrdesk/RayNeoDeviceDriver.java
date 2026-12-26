package com.xrdesk;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import com.rayneo.imu.XrProtocol;

/** Adapter for the existing Air 3s family HID implementation. */
final class RayNeoDeviceDriver implements XrDeviceDriver {
    @Override public GlassesDisplayProfile profile() {
        return GlassesDisplayProfile.V7_DEFAULT;
    }

    @Override public boolean isStereo(int physicalWidth, int physicalHeight) {
        return physicalWidth >= 3 * physicalHeight;
    }

    static boolean matchesUsb(int vendor, int product) {
        return vendor == XrProtocol.VID && product == XrProtocol.PID;
    }

    static UsbDevice findDevice(UsbManager manager) {
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (matchesUsb(device.getVendorId(), device.getProductId())) return device;
        }
        return null;
    }

    @Override public boolean requestStereo(Context context, boolean stereo) {
        UsbManager manager = context.getSystemService(UsbManager.class);
        if (manager == null) return false;
        UsbDevice device = findDevice(manager);
        return device != null && GlassesDisplayMode.sendMode(context, manager, device, stereo);
    }

    @Override public Tracker createTracker(Context context) {
        return new UsbImuPoseSource(context, RayNeoDeviceDriver::findDevice);
    }
}
