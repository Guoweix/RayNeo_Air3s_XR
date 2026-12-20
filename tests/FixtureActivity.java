package com.xrdesk.fixture;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** A separately installed app with an Activity stack and a drag target. */
public final class FixtureActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String label = getApplicationInfo().loadLabel(getPackageManager()).toString();
        LinearLayout body = new LinearLayout(this);
        body.setGravity(Gravity.CENTER);
        body.setOrientation(LinearLayout.VERTICAL);
        setContentView(body);
        boolean detail = getIntent().getBooleanExtra("detail", false);
        TextView title = new TextView(this);
        title.setText((detail ? "Detail " : "Home ") + label);
        title.setTextSize(30);
        body.addView(title);

        if (!detail) {
            title.setOnClickListener(new android.view.View.OnClickListener() {
                private int taps;
                private long firstTap;
                @Override public void onClick(android.view.View view) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (taps++ == 0) firstTap = now;
                    title.setContentDescription(taps == 2 && now - firstTap <= android.view.ViewConfiguration.getDoubleTapTimeout()
                            ? "Thumb double tap" : "Thumb taps " + taps);
                }
            });
            Button enter = new Button(this);
            enter.setText("Enter detail");
            enter.setAllCaps(false);
            enter.setOnClickListener(new android.view.View.OnClickListener() {
                @Override
                public void onClick(android.view.View view) {
                    startActivity(new Intent(FixtureActivity.this, FixtureActivity.class)
                            .putExtra("detail", true));
                }
            });
            body.addView(enter);
            EditText field = new EditText(this);
            field.setSingleLine(true);
            field.setHint("Native test input");
            field.setText("ABCD");
            body.addView(field, new LinearLayout.LayoutParams(dp(340), dp(48)));
            body.setFocusableInTouchMode(true);
            body.requestFocus();
            return;
        }

        SeekBar seek = new SeekBar(this);
        seek.setContentDescription("XR progress");
        seek.setProgress(25);
        body.addView(seek, new LinearLayout.LayoutParams(dp(340), dp(56)));
        TextView drag = new TextView(this);
        drag.setContentDescription("XR drag target");
        drag.setGravity(Gravity.CENTER);
        drag.setText("Drag target");
        drag.setBackgroundColor(0xffdee8ed);
        body.addView(drag, new LinearLayout.LayoutParams(dp(340), dp(112)));
        drag.setOnTouchListener(new android.view.View.OnTouchListener() {
            private float start;
            private long down;
            private boolean held;

            @Override
            public boolean onTouch(android.view.View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        start = event.getX();
                        down = event.getEventTime();
                        held = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(event.getX() - start) > dp(20)) {
                            held |= event.getEventTime() - down >= 500;
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (Math.abs(event.getX() - start) > dp(30)) {
                            drag.setText(held ? "Held drag complete" : "Drag complete");
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setContentDescription("XR scroll list");
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 1; i <= 24; i++) {
            TextView row = new TextView(this);
            row.setText("Scroll row " + i);
            list.addView(row, new LinearLayout.LayoutParams(-1, dp(34)));
        }
        scroll.addView(list);
        scroll.setOnScrollChangeListener(new android.view.View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(android.view.View view, int x, int y, int oldX, int oldY) {
                if (y > dp(40)) view.setContentDescription("XR scroll moved");
            }
        });
        body.addView(scroll, new LinearLayout.LayoutParams(dp(340), dp(170)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
