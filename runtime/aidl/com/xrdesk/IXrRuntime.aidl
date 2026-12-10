package com.xrdesk;

import android.view.Surface;
import com.xrdesk.IDisplayAssistant;

interface IXrRuntime {
    int version();
    boolean isHost();
    boolean acquireHost();
    boolean requestSession(IBinder token, boolean immersive, boolean stereo, int previousMode);
    Bundle target(IBinder token);
    void releaseSession(IBinder token);
    String pose(IBinder token);
    void recenter(IBinder token);
    Bundle syncSettings(in Bundle settings);
    boolean setStereo(IBinder token, boolean stereo);
    void simulatedPose(int operation, float yaw, float pitch, float roll);
    boolean requestCompositedSession(IBinder token, boolean stereo, IDisplayAssistant assistant);
    // Null until ready. Mono is 1920x1080; stereo is 3840x1080 with the left eye first.
    // The caller owns its Surface wrapper and reacquires it when target's outputGeneration changes.
    Surface compositorSurface(IBinder token, boolean stereo);
    // Select a session and input layout without changing the physical display mode.
    boolean presentCompositedSession(IBinder token, boolean stereo);
    void freezeCompositedSession(IBinder token, boolean frozen);
}
