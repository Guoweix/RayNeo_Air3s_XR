package com.xrdesk;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;

/** Draws over the external display while Android changes the underlying task. */
final class WorkspaceMotion extends View {
    enum Mode { SLIDE, SHRINK, EXPAND }

    private final WindowManager manager;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF full = new RectF();
    private final RectF thumbnail = new RectF();
    private final RectF frame = new RectF();
    private final int[] location = new int[2];
    final Mode mode;
    private int direction;
    private final Drawable outgoingIcon;
    private Bitmap outgoing;
    private Bitmap incoming;
    private Bitmap drawerPreview;
    private Drawable incomingIcon;
    private boolean interactive;
    private float progress;
    private ValueAnimator animator;
    private boolean playing;

    WorkspaceMotion(XrInputService service, Display display, Mode mode, int direction,
                    Drawable outgoingIcon) {
        super(service.createDisplayContext(display));
        manager = getContext().getSystemService(WindowManager.class);
        this.mode = mode;
        this.direction = direction;
        this.outgoingIcon = outgoingIcon;
    }

    void cover(Bitmap image) {
        outgoing = image;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                -1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        manager.addView(this, params);
    }

    void preview(int direction, float progress, Bitmap image, Drawable icon, Bitmap drawer, Rect card) {
        this.direction = direction;
        this.progress = progress;
        incoming = image;
        incomingIcon = icon;
        drawerPreview = drawer;
        setCard(card);
        interactive = true;
        playing = true;
        invalidate();
    }

    void setCard(Rect card) {
        if (card == null) return;
        getLocationOnScreen(location);
        thumbnail.set(card);
        thumbnail.offset(-location[0], -location[1]);
    }

    void play(Bitmap image, Rect card, Runnable finish) {
        incoming = image;
        setCard(card);
        animateTo(1f, 280, finish);
    }

    void animateTo(float end, int maxDuration, Runnable finish) {
        playing = true;
        animator = ValueAnimator.ofFloat(progress, end);
        animator.setDuration(Math.max(80L, Math.round(maxDuration * Math.abs(end - progress))));
        animator.setInterpolator(new AccelerateDecelerateInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator value) {
                progress = (float) value.getAnimatedValue();
                invalidate();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                finish.run();
            }
        });
        animator.start();
    }

    void close() {
        if (animator != null) {
            animator.removeAllListeners();
            animator.cancel();
            animator = null;
        }
        if (getParent() != null) {
            try {
                manager.removeViewImmediate(this);
            } catch (IllegalArgumentException ignored) {
                // Android may remove this window first when the display disconnects.
            }
        }
        outgoing = null;
        incoming = null;
        drawerPreview = null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        full.set(0, 0, getWidth(), getHeight());
        if (!playing) {
            drawFrame(canvas, outgoing, outgoingIcon, full);
            return;
        }
        if (mode == Mode.SLIDE) {
            float distance = direction * full.width();
            frame.set(full);
            frame.offset(-progress * distance, 0);
            drawFrame(canvas, outgoing, outgoingIcon, frame);
            if (interactive || incoming != null) {
                frame.set(full);
                frame.offset((1 - progress) * distance, 0);
                drawFrame(canvas, incoming, incomingIcon, frame);
            }
        } else if (mode == Mode.SHRINK) {
            if (interactive) drawFrame(canvas, drawerPreview, null, full);
            interpolate(full, thumbnail);
            drawFrame(canvas, outgoing, outgoingIcon, frame);
        } else {
            interpolate(thumbnail, full);
            if (!interactive && incoming == null) {
                canvas.save();
                canvas.clipOutRect(frame);
                drawFrame(canvas, outgoing, null, full);
                canvas.restore();
            } else {
                drawFrame(canvas, outgoing, null, full);
                drawFrame(canvas, incoming, incomingIcon, frame);
            }
        }
    }

    private void interpolate(RectF start, RectF end) {
        frame.set(start.left + (end.left - start.left) * progress,
                start.top + (end.top - start.top) * progress,
                start.right + (end.right - start.right) * progress,
                start.bottom + (end.bottom - start.bottom) * progress);
    }

    private void drawFrame(Canvas canvas, Bitmap image, Drawable icon, RectF rect) {
        paint.setColor(Color.rgb(13, 19, 27));
        canvas.drawRect(rect, paint);
        if (image != null) {
            canvas.drawBitmap(image, null, rect, paint);
        } else if (icon != null) {
            int radius = Math.round(Math.min(rect.width(), rect.height()) * 0.22f);
            int x = Math.round(rect.centerX());
            int y = Math.round(rect.centerY());
            icon.setBounds(x - radius, y - radius, x + radius, y + radius);
            icon.draw(canvas);
        }
    }
}
