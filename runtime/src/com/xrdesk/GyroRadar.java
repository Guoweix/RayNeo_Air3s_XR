package com.xrdesk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** The same normalized, dead-zone corrected displacement as the glasses pointer. */
final class GyroRadar extends View implements PhoneGyroMouse.Listener {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float x, y;
    private int percent = -1;
    private final android.widget.TextView status;
    private final View reset;

    GyroRadar(Context context, android.widget.TextView status, View reset) {
        super(context);
        this.status = status;
        this.reset = reset;
        waiting();
    }

    void waiting() {
        percent = -1;
        reset.setEnabled(false);
        reset.setAlpha(.45f);
        status.setText("等待姿态数据");
        invalidate();
    }

    @Override public void aim(float x, float y) {
        this.x = x;
        this.y = y;
        int next = x == 0 && y == 0 ? 0 : Math.max(1, Math.round(100 * Math.max(Math.abs(x), Math.abs(y))));
        if (percent != next) {
            percent = next;
            reset.setEnabled(true);
            reset.setAlpha(1);
            status.setText(next == 0 ? "已居中" : "偏移 " + next + "%");
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float radius = Math.min(getWidth(), getHeight()) / 2f;
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(radius / 80, radius / 80);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff0c1927);
        canvas.drawCircle(0, 0, 72, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1);
        paint.setColor(0xff2a4659);
        for (int r = 18; r <= 72; r += 18) canvas.drawCircle(0, 0, r, paint);
        canvas.drawLine(-72, 0, 72, 0, paint);
        canvas.drawLine(0, -72, 0, 72, paint);
        paint.setColor(0xff648598);
        for (int i = 0; i < 36; i++) {
            canvas.drawLine(0, -72, 0, i % 9 == 0 ? -64 : -69, paint);
            canvas.rotate(10);
        }
        if (percent < 0) return;
        // Map the rectangular cursor range onto the disk without changing direction.
        float magnitude = Math.max(Math.abs(x), Math.abs(y));
        float scale = magnitude == 0 ? 0 : 72 * magnitude / (float) Math.hypot(x, y);
        float dx = x * scale, dy = y * scale;
        paint.setColor(0xff64e0d0);
        paint.setStrokeWidth(1.6f);
        canvas.drawLine(0, 0, dx, dy, paint);
        canvas.drawCircle(0, 0, 3, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x4456e3cf);
        canvas.drawCircle(dx, dy, 8, paint);
        paint.setColor(0xff72edda);
        canvas.drawCircle(dx, dy, 4.5f, paint);
    }
}
