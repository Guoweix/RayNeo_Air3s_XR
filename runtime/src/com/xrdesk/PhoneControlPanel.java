package com.xrdesk;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shared phone UI. The host supplies the touch surface and owns its gestures. */
final class PhoneControlPanel extends FrameLayout {
    static final int BACKGROUND = 0xff0d131b;
    static final int BUTTON = 0xff202c3a;
    static final int TEXT = 0xffedf3f9;
    private static final int MUTED = 0xffa6b8ca;

    final TextView status;
    final LinearLayout controlsSlot;
    final LinearLayout settingsSlot;

    private final LinearLayout controlsPage;
    private final LinearLayout actions;
    private final LinearLayout statusRow;
    private final FrameLayout pad;
    private final TextView padHint;
    private final LinearLayout settingsPage;

    PhoneControlPanel(Context context, View touchSurface, String settingsTitle,
                      String closeSettingsLabel, Runnable closeSettings) {
        super(context);
        setBackgroundColor(BACKGROUND);
        controlsPage = column(context);
        controlsPage.setPadding(dp(14), dp(8), dp(14), dp(8));
        addView(controlsPage, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        actions = new LinearLayout(context);
        controlsPage.addView(actions);

        statusRow = new LinearLayout(context);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        status = label(context, "", 13, MUTED);
        status.setMaxLines(1);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        controlsPage.addView(statusRow, new LinearLayout.LayoutParams(MATCH_PARENT, dp(44)));

        pad = new FrameLayout(context);
        pad.setBackground(surface(context, 0xff17202c, 22, 0xff314255));
        touchSurface.setContentDescription("XR 触控板");
        pad.addView(touchSurface, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        padHint = label(context, "触控板", 17, 0xff8298af);
        padHint.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        pad.addView(padHint, new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER));
        controlsPage.addView(pad, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));

        controlsSlot = column(context);
        controlsPage.addView(controlsSlot);

        settingsPage = column(context);
        settingsPage.setVisibility(GONE);
        addView(settingsPage, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(8), dp(14), 0);
        header.addView(label(context, settingsTitle, 22, TEXT), new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        header.addView(button(context, closeSettingsLabel, BUTTON, TEXT, closeSettings),
                new LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)));
        settingsPage.addView(header, new LinearLayout.LayoutParams(MATCH_PARENT, dp(60)));

        ScrollView settingsScroll = new ScrollView(context);
        settingsScroll.setFillViewport(true);
        settingsSlot = column(context);
        settingsSlot.setPadding(dp(14), dp(8), dp(14), dp(16));
        settingsScroll.addView(settingsSlot, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        settingsPage.addView(settingsScroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
    }

    Button addAction(String title, boolean primary, Runnable operation) {
        Button button = button(getContext(), title, primary ? 0xff73d3c8 : BUTTON,
                primary ? 0xff122527 : TEXT, operation);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(48), 1);
        if (actions.getChildCount() > 0) size.setMarginStart(dp(6));
        actions.addView(button, size);
        return button;
    }

    Button addStatusAction(String title, Runnable operation) {
        Button button = button(getContext(), title, BUTTON, TEXT, operation);
        statusRow.addView(button, new LinearLayout.LayoutParams(dp(64), MATCH_PARENT));
        return button;
    }

    void addEditor(View editor) {
        controlsPage.addView(editor, controlsPage.indexOfChild(pad));
    }

    void removeEditor(View editor) {
        controlsPage.removeView(editor);
    }

    void setGyroEnabled(boolean enabled) {
        padHint.setText(enabled ? "陀螺仪模式 · 点按和手势" : "触控板");
    }

    void setPadVisible(boolean visible) {
        pad.setVisibility(visible ? VISIBLE : GONE);
    }

    boolean isPadVisible() {
        return pad.getVisibility() == VISIBLE;
    }

    boolean isSettingsOpen() {
        return settingsPage.getVisibility() == VISIBLE;
    }

    void showSettings(boolean open) {
        controlsPage.setVisibility(open ? GONE : VISIBLE);
        settingsPage.setVisibility(open ? VISIBLE : GONE);
    }

    static Button button(Context context, String title, int background, int textColor, Runnable operation) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setPadding(dp(context, 4), 0, dp(context, 4), 0);
        button.setMaxLines(1);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setText(title);
        button.setTextColor(textColor);
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),
                surface(context, background, 14, 0), null));
        button.setOnClickListener(view -> operation.run());
        return button;
    }

    static TextView label(Context context, String text, int size, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    static GradientDrawable surface(Context context, int fill, int radius, int stroke) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(context, radius));
        if (stroke != 0) background.setStroke(dp(context, 1), stroke);
        return background;
    }

    private static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private int dp(int value) {
        return dp(getContext(), value);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
