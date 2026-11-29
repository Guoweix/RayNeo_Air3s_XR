package com.xrdesk;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Temporary keypad that leaves the system pairing dialog focused on the phone. */
final class WirelessPairingPanel {
    private final XrInputService service;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder code = new StringBuilder(6);
    private final StringBuilder port = new StringBuilder(5);
    private final Runnable expire = new Runnable() {
        @Override public void run() { close(); }
    };
    private final Runnable watchSettings = new Runnable() {
        @Override
        public void run() {
            refresh();
            if (active) ui.postDelayed(this, 500);
        }
    };

    private WindowManager windowManager;
    private LinearLayout panel;
    private Button codeField;
    private Button portField;
    private Button submit;
    private TextView status;
    private boolean active;
    private boolean editingPort;
    private boolean pairing;
    private int generation;

    WirelessPairingPanel(XrInputService service) {
        this.service = service;
    }

    void begin() {
        close();
        active = true;
        ui.postDelayed(expire, 240_000);
        ui.post(watchSettings);
    }

    void refresh() {
        if (!active) return;
        if (!"com.android.settings".equals(service.frontApplicationPackage(Display.DEFAULT_DISPLAY))) {
            hide();
            return;
        }
        if (panel != null) return;
        Display display = service.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) return;
        Context context = service.createDisplayContext(display);
        windowManager = context.getSystemService(WindowManager.class);
        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.addView(button("XR Desk 配对", new Runnable() {
            @Override public void run() { expand(); }
        }));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        params.setTitle("XR Desk 配对");
        params.gravity = Gravity.TOP | Gravity.END;
        params.x = dp(12);
        params.y = dp(48);
        try {
            windowManager.addView(panel, params);
        } catch (RuntimeException e) {
            close();
            Toast.makeText(service, "无法显示 XR Desk 配对面板", Toast.LENGTH_SHORT).show();
        }
    }

    void close() {
        active = false;
        pairing = false;
        generation++;
        ui.removeCallbacks(expire);
        ui.removeCallbacks(watchSettings);
        hide();
    }

    private void hide() {
        if (panel != null && panel.getParent() != null) {
            windowManager.removeViewImmediate(panel);
        }
        panel = null;
        code.setLength(0);
        port.setLength(0);
        editingPort = false;
        codeField = null;
        portField = null;
        submit = null;
        status = null;
    }

    private void expand() {
        panel.removeAllViews();
        panel.setPadding(dp(10), dp(10), dp(10), dp(8));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xff15212e);
        background.setCornerRadius(dp(16));
        panel.setBackground(background);

        row(button("收起", new Runnable() {
            @Override public void run() { hide(); refresh(); }
        }), button("关闭", new Runnable() {
            @Override public void run() { close(); }
        }));
        codeField = button("", new Runnable() {
            @Override public void run() { editingPort = false; update(); }
        });
        portField = button("", new Runnable() {
            @Override public void run() { editingPort = true; update(); }
        });
        row(codeField, portField);

        for (int line = 0; line < 3; line++) {
            row(digit(line * 3 + 1), digit(line * 3 + 2), digit(line * 3 + 3));
        }
        submit = button("配对", new Runnable() {
            @Override public void run() { pair(); }
        });
        row(button("删除", new Runnable() {
            @Override
            public void run() {
                StringBuilder field = editingPort ? port : code;
                if (!pairing && field.length() > 0) field.setLength(field.length() - 1);
                update();
            }
        }), digit(0), submit);
        status = new TextView(panel.getContext());
        status.setTextColor(0xffb9c7d4);
        status.setTextSize(12);
        status.setGravity(Gravity.CENTER);
        status.setText("请保持系统配对窗口打开");
        panel.addView(status);
        update();
    }

    private Button digit(int number) {
        return button(Integer.toString(number), new Runnable() {
            @Override
            public void run() {
                if (pairing) return;
                StringBuilder field = editingPort ? port : code;
                if (field.length() >= (editingPort ? 5 : 6)) return;
                field.append(number);
                update();
            }
        });
    }

    private void update() {
        if (codeField == null) return;
        codeField.setText("配对码 " + new String(new char[code.length()]).replace('\0', '•'));
        portField.setText(port.length() == 0 ? "配对端口" : "端口 " + port);
        codeField.setSelected(!editingPort);
        portField.setSelected(editingPort);
        int pairingPort = WirelessBackAccess.parsePort(port.toString());
        submit.setEnabled(!pairing && code.length() == 6 && (port.length() == 0 || pairingPort > 0));
    }

    private void pair() {
        String value = code.toString();
        int pairingPort = WirelessBackAccess.parsePort(port.toString());
        int current = generation;
        code.setLength(0);
        pairing = true;
        status.setText("正在配对…");
        update();
        WirelessBackAccess.worker.execute(new Runnable() {
            @Override
            public void run() {
                boolean paired = false;
                try {
                    paired = WirelessBackAccess.pair(service.getApplicationContext(), value, pairingPort);
                } catch (Exception e) {
                    WirelessBackAccess.logFailure("Pairing", e);
                }
                boolean success = paired;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (generation != current) return;
                        pairing = false;
                        if (success) {
                            close();
                            Toast.makeText(service, "已配对，回到 XR Desk 自动启动副屏返回",
                                    Toast.LENGTH_LONG).show();
                        } else if (status != null) {
                            status.setText("配对未完成，请核对新配对码和端口");
                            editingPort = false;
                            update();
                        }
                    }
                });
            }
        });
    }

    private Button button(String label, Runnable action) {
        Button button = new Button(panel.getContext());
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(Color.WHITE);
        button.setTextSize(13);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setBackgroundTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_selected}, new int[]{}},
                new int[]{0xff247987, 0xff28384a}));
        button.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { action.run(); }
        });
        return button;
    }

    private void row(Button... buttons) {
        LinearLayout row = new LinearLayout(panel.getContext());
        for (Button button : buttons) {
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(40), 1f);
            cell.setMargins(dp(2), dp(1), dp(2), dp(1));
            row.addView(button, cell);
        }
        panel.addView(row, new LinearLayout.LayoutParams(dp(244), -2));
    }

    private int dp(int value) {
        return Math.round(service.getResources().getDisplayMetrics().density * value);
    }
}
