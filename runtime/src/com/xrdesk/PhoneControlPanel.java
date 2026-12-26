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
    private final LinearLayout settingsSlot;
    final LinearLayout systemSettings, adbSettings, cursorSettings, gestureSettings, audioSettings, headSettings, displaySettings;
    static final String DESK_GROUP = "com.xrdesk.settings.GROUP";
    static final String GROUP_ADB = "adb", GROUP_GESTURES = "gestures";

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
        statusRow.setMinimumHeight(dp(44));
        controlsPage.addView(statusRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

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
        systemSettings = appendSettingsGroup("系统设置授权");
        adbSettings = appendSettingsGroup("无线 ADB");
        audioSettings = appendSettingsGroup("音频输出");
        cursorSettings = appendSettingsGroup("光标控制");
        displaySettings = appendSettingsGroup("眼镜显示");
        headSettings = appendSettingsGroup("眼镜头部追踪");
        gestureSettings = appendSettingsGroup("手势绑定");
        settingsScroll.addView(settingsSlot, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        settingsPage.addView(settingsScroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
    }

    LinearLayout appendSettingsGroup(String title) {
        TextView heading = label(getContext(), title, 17, TEXT);
        heading.setAccessibilityHeading(true);
        heading.setPadding(0, dp(20), 0, dp(6));
        settingsSlot.addView(heading);
        LinearLayout card = column(getContext());
        card.setPadding(dp(12), dp(4), dp(12), dp(10));
        card.setBackground(surface(getContext(), 0xff17202c, 14, 0xff314255));
        settingsSlot.addView(card);
        return card;
    }

    void scrollToGroup(LinearLayout group) {
        ScrollView scroll = (ScrollView) settingsSlot.getParent();
        scroll.post(() -> scroll.scrollTo(0,
                settingsSlot.getChildAt(settingsSlot.indexOfChild(group) - 1).getTop()));
    }

    static final class TopActions {
        final Button connection, desktop, settings, input, screenshot;

        TopActions(PhoneControlPanel panel, Runnable connection, Runnable desktop,
                   Runnable settings, Runnable input, Runnable screenshot) {
            this.connection = panel.addAction("连接眼镜", true, connection);
            this.desktop = panel.addAction("打开桌面", false, desktop);
            this.settings = panel.addAction("设置", false, settings);
            this.input = panel.addAction("输入", true, input);
            this.screenshot = panel.addAction("截屏", false, screenshot);
        }
    }

    TopActions addTopActions(Runnable connection, Runnable desktop, Runnable settings,
                             Runnable input, Runnable screenshot) {
        if (actions.getChildCount() != 0) throw new IllegalStateException("Top actions already installed");
        return new TopActions(this, connection, desktop, settings, input, screenshot);
    }

    private Button addAction(String title, boolean primary, Runnable operation) {
        Button button = button(getContext(), title, primary ? 0xff73d3c8 : BUTTON,
                primary ? 0xff122527 : TEXT, operation);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(48), 1);
        if (actions.getChildCount() > 0) size.setMarginStart(dp(6));
        actions.addView(button, size);
        return button;
    }

    void addStatusReplacement(View control) {
        statusRow.addView(control, 0, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
    }

    Button addSecondRowAction(String title, Runnable operation) {
        Button button = button(getContext(), title, BUTTON, TEXT, operation);
        statusRow.addView(button, new LinearLayout.LayoutParams(dp(64), dp(44)));
        return button;
    }

    void addEditor(View editor) {
        controlsPage.addView(editor, controlsPage.indexOfChild(pad));
    }

    void removeEditor(View editor) {
        controlsPage.removeView(editor);
    }

    void setGyroEnabled(boolean enabled) {
        padHint.setText(enabled ? "陀螺仪模式 · 轻点或连点" : "触控板");
    }

    void setPadVisible(boolean visible) {
        // Keep playback controls under the user's thumb when the pad is hidden.
        pad.setVisibility(visible ? VISIBLE : INVISIBLE);
    }

    boolean isPadVisible() {
        return pad.getVisibility() == VISIBLE;
    }

    boolean isSettingsOpen() {
        return settingsPage.getVisibility() == VISIBLE;
    }

    Runnable settingsChanged;

    void showSettings(boolean open) {
        controlsPage.setVisibility(open ? GONE : VISIBLE);
        settingsPage.setVisibility(open ? VISIBLE : GONE);
        if (settingsChanged != null) settingsChanged.run();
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
