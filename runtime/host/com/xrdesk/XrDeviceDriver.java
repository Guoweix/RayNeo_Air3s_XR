package com.xrdesk;

import android.content.Context;

/** Built into the Desk host. Creating a driver or reading its profile must not start I/O. */
interface XrDeviceDriver {
    GlassesDisplayProfile profile();
    boolean isStereo(int physicalWidth, int physicalHeight);

    /** Blocking worker call. A sent command still needs confirmation from the physical display. */
    boolean requestStereo(Context context, boolean stereo);

    /** Return a fresh, stopped tracker for this session. */
    Tracker createTracker(Context context);

    interface Tracker extends HeadPoseSource {
        void start();
        void stop();
        String status();

        // Magnetometer assistance is independent of mandatory IMU tracking.
        default boolean requestMagneticRelearn() { return false; }
    }
}
