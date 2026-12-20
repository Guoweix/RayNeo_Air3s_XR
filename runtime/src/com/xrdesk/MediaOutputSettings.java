package com.xrdesk;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRoute2Info;
import android.media.MediaRouter2;
import android.media.RouteDiscoveryPreference;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** An on-demand shortcut to Android's current media outputs, shared by both settings pages. */
final class MediaOutputSettings {
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private final Activity activity;
    private final AudioManager audio;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TextView status;
    private final LinearLayout list;
    private boolean visible, connected;
    private int generation;
    private String pending;
    private final Runnable refresh = () -> request(null);
    private final Runnable checkTransfer = () -> {
        pending = null;
        request(null);
    };
    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { changed(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { changed(); }
    };
    private final MediaRouter2.ControllerCallback controller = new MediaRouter2.ControllerCallback() {
        @Override public void onControllerUpdated(MediaRouter2.RoutingController value) { changed(); }
    };
    private final MediaRouter2.RouteCallback routeChanges = new MediaRouter2.RouteCallback() {
        @Override public void onRoutesUpdated(java.util.List<MediaRoute2Info> routes) { changed(); }
    };
    private MediaRouter2 local;

    MediaOutputSettings(Activity activity, LinearLayout group) {
        this.activity = activity;
        audio = activity.getSystemService(AudioManager.class);
        LinearLayout header = new LinearLayout(activity);
        status = PhoneControlPanel.label(activity, "", 14, 0xffa6b8ca);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(button("刷新", refresh), params(76));
        group.addView(header);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        group.addView(list);
        group.addView(button("系统音频设置", this::openSystem), params(-1));
    }

    private Button button(String text, Runnable action) {
        return PhoneControlPanel.button(activity, text, PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, action);
    }

    private LinearLayout.LayoutParams params(int width) {
        float scale = activity.getResources().getDisplayMetrics().density;
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                width < 0 ? width : Math.round(width * scale), Math.round(48 * scale));
        p.topMargin = Math.round(6 * scale);
        return p;
    }

    void start(boolean ready) {
        if (visible && connected == ready) return;
        if (!visible) {
            visible = true;
            audio.registerAudioDeviceCallback(devices, ui);
            try {
                local = MediaRouter2.getInstance(activity);
                local.registerControllerCallback(activity.getMainExecutor(), controller);
                local.registerRouteCallback(activity.getMainExecutor(), routeChanges,
                        new RouteDiscoveryPreference.Builder(java.util.Collections.singletonList(
                                MediaRoute2Info.FEATURE_LIVE_AUDIO), false).build());
            } catch (RuntimeException unavailable) {
                if (local != null) local.unregisterControllerCallback(controller);
                local = null;
            }
        }
        connected = ready;
        request(null);
    }

    void stop() {
        if (!visible) return;
        visible = false;
        generation++;
        pending = null;
        ui.removeCallbacksAndMessages(null);
        audio.unregisterAudioDeviceCallback(devices);
        if (local != null) {
            local.unregisterRouteCallback(routeChanges);
            local.unregisterControllerCallback(controller);
        }
        local = null;
    }

    private void changed() {
        if (!visible) return;
        ui.removeCallbacks(refresh);
        ui.postDelayed(refresh, 300);
    }

    private void request(String target) {
        if (!visible || pending != null) return;
        int token = ++generation;
        if (!connected || Build.VERSION.SDK_INT < 35) {
            render(null);
            return;
        }
        pending = target;
        status.setText(target == null ? "正在获取输出设备…" : "正在切换…");
        IO.execute(() -> {
            Bundle args = new Bundle();
            args.putString("target", target);
            Bundle result = query(args);
            ui.post(() -> {
                if (!visible || generation != token) return;
                if (target == null) {
                    render(result);
                } else {
                    boolean sent = result != null && result.getBoolean("sent");
                    if (!sent) Toast.makeText(activity, "设备不可用，请重新选择", Toast.LENGTH_SHORT).show();
                    // Read back the system selection. Never reapply a choice on device changes.
                    ui.postDelayed(checkTransfer, sent ? 800 : 0);
                }
            });
        });
    }

    private Bundle query(Bundle args) {
        try {
            return GlobalSettings.call(activity.getApplicationContext(), "mediaRoutes", false, args);
        } catch (RuntimeException disconnected) {
            return null;
        }
    }

    private static String label(int type, String name) {
        if (type == MediaRoute2Info.TYPE_HDMI) return "眼镜 / HDMI";
        if (type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER) return "手机扬声器";
        return name;
    }

    private void showCurrentOutput() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            AudioAttributes media = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
            for (AudioDeviceInfo device : audio.getAudioDevicesForAttributes(media)) {
                String name = label(device.getType(), device.getProductName().toString());
                TextView current = PhoneControlPanel.label(activity, "当前输出 · " + name, 15, 0xff88dad0);
                current.setGravity(android.view.Gravity.CENTER_VERTICAL);
                list.addView(current, params(-1));
            }
        } catch (RuntimeException unavailable) {
            // The system picker remains available even if the vendor hides route details.
        }
    }

    private void render(Bundle result) {
        list.removeAllViews();
        ArrayList<Bundle> routes = result == null ? null : result.getParcelableArrayList("routes");
        if (routes == null || routes.isEmpty()) {
            showCurrentOutput();
            status.setText(connected || Build.VERSION.SDK_INT < 35
                    ? "请通过系统选择输出设备" : "连接无线 ADB 助手后可在此切换");
            return;
        }
        status.setText("选择媒体播放设备");
        for (Bundle row : routes) {
            String name = label(row.getInt("type"), row.getString("name"));
            boolean selected = row.getBoolean("selected");
            Button item = button((selected ? "✓  " : "") + name, () -> request(row.getString("id")));
            item.setSelected(selected);
            item.setContentDescription(name + (selected ? "，当前输出" : "，切换输出"));
            item.setClickable(!selected);
            if (selected) item.setTextColor(0xff88dad0);
            list.addView(item, params(-1));
        }
    }

    private void openSystem() {
        try {
            if (local != null && Build.VERSION.SDK_INT >= 34 && local.showSystemOutputSwitcher()) return;
        } catch (RuntimeException unavailable) {
            // Some vendor builds expose the API without a system switcher.
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS));
        } catch (RuntimeException unavailable) {
            Toast.makeText(activity, "请从系统设置打开声音设置", Toast.LENGTH_SHORT).show();
        }
    }
}
