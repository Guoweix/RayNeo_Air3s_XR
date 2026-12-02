package com.xrdesk;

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
}
