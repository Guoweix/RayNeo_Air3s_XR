package com.xrdesk;

import android.view.Surface;
import android.os.Bundle;

interface IDisplayAssistant {
    int createDisplay(IBinder owner, boolean stereo, in Surface surface);
    oneway void releaseDisplay(int displayId);
    int reuseTask(String entry, int preferredTask, int displayId);
    Bundle workspaceTasks(int displayId);
    IBinder prepareLaunch(int displayId, String entry);
    boolean closeLaunchedTask(int displayId, int taskId, String entry, IBinder cookie);
    Bundle mediaRoutes(String target);
    boolean resizeDisplay(int displayId, int densityDpi);
}
