package com.xrdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import java.util.EnumMap;

final class GestureBindings {
    static final Uri URI = InputSettings.URI.buildUpon().appendPath("gestures").build();

    enum Gesture {
        TAP("单指轻点"), DOUBLE("单指双击"), HOLD("单指长按"), TAP_HOLD("单指轻点后按住"),
        UP("单指上滑"), DOWN("单指下滑"), LEFT("单指左滑"), RIGHT("单指右滑"),
        TWO_TAP("双指轻点"), TWO_HOLD("双指长按"),
        TWO_UP("双指上滑"), TWO_DOWN("双指下滑"), TWO_LEFT("双指左滑"), TWO_RIGHT("双指右滑"),
        THREE_TAP("三指轻点"), THREE_UP("三指上滑"), THREE_DOWN("三指下滑"),
        THREE_LEFT("三指左滑"), THREE_RIGHT("三指右滑");

        final String label;
        Gesture(String label) { this.label = label; }

        Gesture opposite() {
            switch (this) {
                case UP: return DOWN;
                case DOWN: return UP;
                case LEFT: return RIGHT;
                case RIGHT: return LEFT;
                case TWO_UP: return TWO_DOWN;
                case TWO_DOWN: return TWO_UP;
                case TWO_LEFT: return TWO_RIGHT;
                case TWO_RIGHT: return TWO_LEFT;
                case THREE_UP: return THREE_DOWN;
                case THREE_DOWN: return THREE_UP;
                case THREE_LEFT: return THREE_RIGHT;
                case THREE_RIGHT: return THREE_LEFT;
                default: return null;
            }
        }

        boolean horizontal() { return name().endsWith("LEFT") || name().endsWith("RIGHT"); }

        boolean available(boolean gyro) {
            if (this == TAP_HOLD) return !gyro;
            return gyro || !(this == UP || this == DOWN || this == LEFT || this == RIGHT);
        }

        boolean accepts(boolean gyro, Action a) {
            if (!available(gyro) || (a == Action.RESET && !gyro)) return false;
            if (a == Action.SCROLL) return opposite() != null;
            if (a == Action.DRAG) return opposite() != null || this == HOLD || this == TWO_HOLD || this == TAP_HOLD;
            if (a == Action.DOUBLE) return this == DOUBLE;
            return true;
        }
    }

    enum Action {
        CLICK("点击"), DOUBLE("连续点击"), DRAG("拖动"), SCROLL("滚动"),
        BACK("返回"), OPEN("打开工作区"), DISMISS("收起工作区"), CLOSE("关闭当前工作区"),
        LEFT("切换到左工作区"), RIGHT("切换到右工作区"), RESET("光标复位"), NONE("无操作");

        final String label;
        Action(String label) { this.label = label; }
        boolean continuous() { return this == DRAG || this == SCROLL; }
    }

    final boolean gyro;
    final EnumMap<Gesture, Action> map = new EnumMap<>(Gesture.class);

    GestureBindings(boolean gyro) {
        this.gyro = gyro;
        for (Gesture g : Gesture.values()) if (g.available(gyro)) map.put(g, Action.NONE);
        map.put(Gesture.TAP, Action.CLICK);
        map.put(Gesture.DOUBLE, Action.DOUBLE);
        if (gyro) {
            map.put(Gesture.HOLD, Action.BACK);
            map.put(Gesture.TWO_HOLD, Action.DRAG);
            map.put(Gesture.THREE_TAP, Action.RESET);
            axis(Gesture.UP, Action.SCROLL);
            axis(Gesture.LEFT, Action.SCROLL);
        } else map.put(Gesture.TAP_HOLD, Action.DRAG);
        map.put(Gesture.TWO_TAP, gyro ? Action.OPEN : Action.BACK);
        axis(Gesture.TWO_UP, Action.SCROLL);
        axis(Gesture.TWO_LEFT, Action.SCROLL);
        map.put(Gesture.THREE_UP, Action.OPEN);
        map.put(Gesture.THREE_DOWN, Action.DISMISS);
        map.put(Gesture.THREE_LEFT, Action.RIGHT);
        map.put(Gesture.THREE_RIGHT, Action.LEFT);
    }

    Action get(Gesture g) { return map.getOrDefault(g, Action.NONE); }

    private void axis(Gesture g, Action a) {
        map.put(g, a);
        map.put(g.opposite(), a);
    }

    void set(Gesture g, Action a, boolean pair) {
        if (!g.accepts(gyro, a) || (pair && g.opposite() == null)) throw new IllegalArgumentException();
        if (pair || a == Action.SCROLL) axis(g, a);
        else {
            if (get(g) == Action.SCROLL && get(g.opposite()) == Action.SCROLL) map.put(g.opposite(), Action.NONE);
            map.put(g, a);
        }
    }

    // A legacy action stored only its explicitly selected gesture. Clear the old
    // default before applying overrides so moving a binding doesn't duplicate it.
    void migrate(SharedPreferences old) {
        EnumMap<Action, Gesture> defaults = new EnumMap<>(Action.class);
        defaults.put(Action.BACK, Gesture.TWO_TAP);
        defaults.put(Action.OPEN, Gesture.THREE_UP);
        defaults.put(Action.LEFT, Gesture.THREE_RIGHT);
        defaults.put(Action.RIGHT, Gesture.THREE_LEFT);
        defaults.put(Action.DRAG, Gesture.TAP_HOLD);
        defaults.put(Action.SCROLL, Gesture.TWO_UP);
        EnumMap<Gesture, Action> custom = new EnumMap<>(Gesture.class);
        for (Action a : Action.values()) {
            String key = old.getString(a.name(), null);
            if (key == null || "UNBOUND".equals(key)) continue;
            boolean vertical = "TWO_VERTICAL".equals(key), horizontal = "TWO_HORIZONTAL".equals(key);
            Gesture g;
            try { g = vertical ? Gesture.TWO_UP : horizontal ? Gesture.TWO_LEFT : Gesture.valueOf(key); }
            catch (IllegalArgumentException ignored) { continue; }
            if (!g.accepts(gyro, a)) continue;
            Gesture previous = defaults.get(a);
            if (previous != null && get(previous) == a) {
                map.put(previous, Action.NONE);
                if (a == Action.SCROLL) map.put(previous.opposite(), Action.NONE);
            }
            custom.put(g, a);
            if (vertical || horizontal) custom.put(g.opposite(), a);
        }
        // Preserve old single-direction three-finger scrolls if the reverse
        // direction was explicitly assigned to a different command.
        custom.forEach((g, a) -> {
            if (a == Action.SCROLL && !custom.containsKey(g.opposite())) axis(g, a);
        });
        map.putAll(custom);
    }

    Bundle snapshot() {
        Bundle b = new Bundle();
        map.forEach((g, a) -> b.putString(g.name(), a.name()));
        b.putInt("version", 2);
        return b;
    }

    static GestureBindings request(Context context, boolean gyro, String method, Bundle args) {
        try {
            Bundle b = context.getContentResolver().call(URI, "gestures." + method, gyro ? "gyro" : "touchpad", args);
            if (b == null || b.getInt("version") != 2) return null;
            GestureBindings profile = new GestureBindings(gyro);
            for (Gesture g : profile.map.keySet()) profile.map.put(g, Action.valueOf(b.getString(g.name())));
            return profile;
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return null;
        }
    }
}
