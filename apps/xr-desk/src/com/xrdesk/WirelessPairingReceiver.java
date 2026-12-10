package com.xrdesk;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;

public final class WirelessPairingReceiver extends BroadcastReceiver {
    private static final String ACTION = "com.xrdesk.PAIR_WIRELESS_BACK";
    private static final String CODE = "wireless_code";
    private static final String CHANNEL = "wireless_pairing";
    private static final int NOTIFICATION = 32;
    private static volatile long validUntil;

    static void begin(Activity activity) {
        NotificationManager manager = activity.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "无线调试配对",
                NotificationManager.IMPORTANCE_HIGH));
        PendingIntent reply = PendingIntent.getBroadcast(activity, NOTIFICATION,
                new Intent(activity, WirelessPairingReceiver.class).setAction(ACTION),
                PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_MUTABLE);
        RemoteInput code = new RemoteInput.Builder(CODE).setLabel("6 位配对码，可加空格和配对端口").build();
        validUntil = SystemClock.elapsedRealtime() + 300_000;
        manager.notify(NOTIFICATION, notification(activity, "配对 XR Desk",
                "在无线调试里选择「使用配对码配对设备」，然后从通知输入配对码。")
                .addAction(new Notification.Action.Builder(null, "输入配对码", reply)
                        .addRemoteInput(code)
                        .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                        .setAllowGeneratedReplies(false).build())
                .setTimeoutAfter(300_000).build());
        openDeveloperSettings(activity);
    }

    static void cancel(Context context) {
        validUntil = 0;
        context.getSystemService(NotificationManager.class).cancel(NOTIFICATION);
    }

    static void openDeveloperSettings(Activity activity) {
        try {
            activity.startActivity(new Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS"));
        } catch (ActivityNotFoundException e) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (ActivityNotFoundException unavailable) {
                activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        }
    }

    @Override
    public void onReceive(Context receiverContext, Intent intent) {
        if (!ACTION.equals(intent.getAction()) || SystemClock.elapsedRealtime() > validUntil) return;
        Bundle results = RemoteInput.getResultsFromIntent(intent);
        CharSequence reply = results == null ? null : results.getCharSequence(CODE);
        if (reply == null) return;
        String[] fields = reply.toString().trim().split("\\s+");
        int port = fields.length == 2 ? WirelessBackAccess.parsePort(fields[1]) : 0;
        Context context = receiverContext.getApplicationContext();
        validUntil = 0;
        if (fields.length > 2 || !fields[0].matches("[0-9]{6}") || (fields.length == 2 && port == 0)) {
            show(context, "配对码格式有误", "回到 XR Desk 重新配对，可输入六位配对码和配对端口。");
            return;
        }

        PendingResult pending = goAsync();
        show(context, "正在配对", "请保持无线调试的配对窗口打开。");
        WirelessBackAccess.worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (WirelessBackAccess.pair(context, fields[0], port)) {
                        show(context, "XR Desk 已配对", "回到 XR Desk 会自动连接无线 ADB 助手。");
                    } else {
                        show(context, "配对未完成", "请重新生成配对码，然后再试一次。");
                    }
                } catch (Exception e) {
                    WirelessBackAccess.logFailure("Pairing", e);
                    show(context, "配对未完成", "请保持配对窗口开启。若找不到设备，可输入配对码、空格和配对端口。");
                } finally {
                    pending.finish();
                }
            }
        });
    }

    private static Notification.Builder notification(Context context, String title, String text) {
        PendingIntent open = PendingIntent.getActivity(context, NOTIFICATION,
                new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE);
    }

    private static void show(Context context, String title, String text) {
        context.getSystemService(NotificationManager.class).notify(NOTIFICATION,
                notification(context, title, text).setTimeoutAfter(90_000).build());
    }
}
