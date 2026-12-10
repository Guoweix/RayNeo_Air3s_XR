package com.xrdesk;

import android.view.Surface;

interface IDisplayAssistant {
    int createDisplay(IBinder owner, boolean stereo, in Surface surface);
    oneway void releaseDisplay(int displayId);
}
