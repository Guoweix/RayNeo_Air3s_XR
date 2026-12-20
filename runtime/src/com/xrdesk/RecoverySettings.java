package com.xrdesk;

import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

final class RecoverySettings extends LinearLayout {
    static final String STATE = "state", SET_ENABLED = "setEnabled", GRANT = "grant";
    private static final Uri OWNER = Uri.parse("content://com.xrdesk.recovery");
    private final Switch toggle;
    private final Button grant;
    private final TextView status;
    private boolean granting;

    RecoverySettings(Context context) {
        super(context);
        setOrientation(VERTICAL);
        LinearLayout row = new LinearLayout(context);
        addView(row);
        toggle = new Switch(context);
        toggle.setText("划卡后自动恢复无障碍");
        toggle.setTextColor(PhoneControlPanel.TEXT);
        row.addView(toggle, new LayoutParams(0, -2, 1));
        Button help = PhoneControlPanel.button(context, "?", PhoneControlPanel.BUTTON,
                PhoneControlPanel.TEXT, () -> new AlertDialog.Builder(context)
                        .setTitle("划卡后自动恢复无障碍")
                        .setMessage("从手机桌面重开 XR Desk 时，恢复小米划卡清理前已连接的 XR Desk Input。授权将允许 XR Desk 修改系统安全设置。")
                        .setPositiveButton("确定", null).show());
        help.setContentDescription("划卡恢复说明");
        int height = Math.round(48 * getResources().getDisplayMetrics().density);
        row.addView(help, new LayoutParams(height, height));
        toggle.setOnClickListener(view -> {
            Bundle args = new Bundle();
            args.putBoolean("enabled", toggle.isChecked());
            show(call(SET_ENABLED, args));
        });
        status = PhoneControlPanel.label(context, "", 14, PhoneControlPanel.TEXT);
        addView(status);
        grant = PhoneControlPanel.button(context, "授权划卡恢复", PhoneControlPanel.BUTTON,
                PhoneControlPanel.TEXT, this::grantPermission);
        grant.setVisibility(Build.VERSION.SDK_INT >= 31 ? VISIBLE : GONE);
        addView(grant, new LayoutParams(-1, height));
    }

    private Bundle call(String method, Bundle args) {
        try {
            return getContext().getContentResolver().call(OWNER, method, null, args);
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return null;
        }
    }

    void refresh() { show(call(STATE, null)); }

    private void show(Bundle state) {
        boolean granted = state != null && state.getBoolean("granted");
        boolean paired = state != null && state.getBoolean("paired");
        toggle.setEnabled(state != null);
        toggle.setChecked(state != null && state.getBoolean("enabled"));
        grant.setEnabled(!granting && !granted && paired);
        status.setText(state == null ? GlobalSettings.unavailableMessage(getContext())
                : granted ? "已授予恢复权限" : granting ? "正在授权…"
                : paired ? "恢复权限未授予" : "恢复权限未授予，请先配对无线 ADB");
    }

    private void grantPermission() {
        granting = true;
        refresh();
        new Thread(() -> {
            Bundle result = call(GRANT, null);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                granting = false;
                if (!isAttachedToWindow()) return;
                show(result);
                if (result != null && !result.getBoolean("granted")) {
                    new AlertDialog.Builder(getContext()).setTitle("恢复权限未授予")
                            .setMessage("请确认无线调试已开启且配对有效。部分小米设备还需开启「USB 调试（安全设置）」。")
                            .setPositiveButton("确定", null).show();
                }
            });
        }, "xr-recovery-grant").start();
    }
}
