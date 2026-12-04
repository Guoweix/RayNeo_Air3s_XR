package com.rayneo.imu;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

/** HID report transport shared by XR Ctrl and XR Desk. */
public final class XrHidReports {
    private static final int TIMEOUT_MS = 500;

    private XrHidReports() {}

    public static UsbEndpoint endpoint(UsbInterface hid, int direction) {
        for (int i = 0; i < hid.getEndpointCount(); i++) {
            UsbEndpoint endpoint = hid.getEndpoint(i);
            int type = endpoint.getType();
            if (endpoint.getDirection() == direction
                    && (type == UsbConstants.USB_ENDPOINT_XFER_BULK
                    || type == UsbConstants.USB_ENDPOINT_XFER_INT)) return endpoint;
        }
        return null;
    }

    public static int read(UsbDeviceConnection connection, UsbEndpoint in, byte[] buffer) {
        return connection.bulkTransfer(in, buffer, buffer.length, TIMEOUT_MS);
    }

    public static int send(UsbDeviceConnection connection, UsbInterface hid, UsbEndpoint out,
                           int command, int value) {
        byte[] packet = XrProtocol.buildCommand(command, value);
        int length = out == null ? -1 : connection.bulkTransfer(out, packet, packet.length, TIMEOUT_MS);
        if (length < 0) {
            // HID SET_REPORT for devices without a working OUT endpoint.
            length = connection.controlTransfer(0x21, 0x09, 0x0200, hid.getId(),
                    packet, packet.length, TIMEOUT_MS);
        }
        return length;
    }
}
