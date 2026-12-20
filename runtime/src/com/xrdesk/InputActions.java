package com.xrdesk;

import android.graphics.PointF;
import com.xrdesk.GestureBindings.Action;
import com.xrdesk.GestureBindings.Gesture;
import com.xrdesk.GestureRecognizer.Phase;
import java.util.HashMap;
import java.util.Map;

/** Routes each action to the handler for the current scene, then to the defaults. */
final class InputActions {
    interface Target {
        PointF cursor();
        void move(float dx, float dy);
        void dispatch(Gesture gesture, Action action, Phase phase, PointF origin, float dx, float dy);
    }

    interface Handler {
        void accept(float x, float y);
    }

    private final Map<String, Handler> defaults = new HashMap<>();
    private Map<String, Handler> scene;

    void register(String action, Handler handler) {
        defaults.put(action, handler);
    }

    void scene(Map<String, Handler> handlers) {
        scene = handlers;
    }

    void send(String action, float x, float y) {
        Handler handler = scene == null ? null : scene.get(action);
        if (handler == null) handler = defaults.get(action);
        if (handler != null) handler.accept(x, y);
    }

    void send(String action) {
        send(action, 0, 0);
    }
}
