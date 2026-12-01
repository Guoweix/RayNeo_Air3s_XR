package com.xrdesk;

import android.content.SharedPreferences;
import java.util.EnumMap;

final class GestureBindings {
    enum Gesture {
        TAP("单指轻点"), TAP_HOLD("单指轻点后按住"),
        TWO_TAP("双指轻点"), TWO_VERTICAL("双指上下滑"), TWO_HORIZONTAL("双指左右滑"),
        THREE_UP("三指上滑"), THREE_DOWN("三指下滑"),
        THREE_LEFT("三指左滑"), THREE_RIGHT("三指右滑"), THREE_TAP("三指轻点"),
        UNBOUND("未绑定");

        final String label;
        Gesture(String label) { this.label = label; }
    }

    enum Action {
        DRAG("拖动", Gesture.TAP_HOLD),
        BACK("返回", Gesture.TWO_TAP),
        OPEN("打开工作区", Gesture.THREE_UP),
        CLOSE("关闭当前工作区", Gesture.UNBOUND),
        SCROLL("滚动", Gesture.TWO_VERTICAL),
        LEFT("切换到左工作区", Gesture.THREE_RIGHT),
        RIGHT("切换到右工作区", Gesture.THREE_LEFT);

        final String label;
        final Gesture defaultGesture;
        Action(String label, Gesture defaultGesture) {
            this.label = label;
            this.defaultGesture = defaultGesture;
        }

        boolean accepts(Gesture gesture) {
            switch (gesture) {
                case UNBOUND:
                    return this == CLOSE;
                case TAP_HOLD:
                    return this == DRAG;
                case TAP:
                case TWO_TAP:
                case THREE_TAP:
                    return this != DRAG && this != SCROLL;
                default:
                    return true;
            }
        }
    }

    private final SharedPreferences prefs;
    private final EnumMap<Action, Gesture> bindings = new EnumMap<>(Action.class);

    GestureBindings(SharedPreferences prefs) {
        this.prefs = prefs;
        for (Action action : Action.values()) {
            Gesture gesture;
            try {
                gesture = Gesture.valueOf(prefs.getString(action.name(), action.defaultGesture.name()));
            } catch (IllegalArgumentException ignored) {
                gesture = action.defaultGesture;
            }
            if (!action.accepts(gesture) || actionFor(gesture) != null) {
                restoreDefaults();
                return;
            }
            bindings.put(action, gesture);
        }
    }

    Gesture gestureFor(Action action) { return bindings.get(action); }

    Action actionFor(Gesture gesture) {
        if (gesture == null || gesture == Gesture.UNBOUND) return null;
        for (Action action : Action.values()) {
            if (bindings.get(action) == gesture) return action;
        }
        return null;
    }

    void set(Action action, Gesture gesture) {
        Action owner = actionFor(gesture);
        if (action.accepts(gesture) && (owner == null || owner == action)) {
            bindings.put(action, gesture);
            prefs.edit().putString(action.name(), gesture.name()).apply();
        }
    }

    void restoreDefaults() {
        for (Action action : Action.values()) bindings.put(action, action.defaultGesture);
        prefs.edit().clear().apply();
    }
}
