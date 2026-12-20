package com.xrdesk;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.media.AudioManager;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;

/** Read-only media volume feedback on the glasses. No audio focus or key interception. */
final class VolumeHud extends View {
    private final AudioManager audio;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path speaker = new Path();
    private final ValueAnimator progress = new ValueAnimator();
    private boolean stereo;
    private float level;
    private boolean silent;
    private String label;

    static VolumeHud attach(Activity activity, boolean stereo) {
        VolumeHud hud = new VolumeHud(activity, stereo);
        activity.addContentView(hud, new ViewGroup.LayoutParams(-1, -1));
        return hud;
    }

    VolumeHud(Context context, boolean stereo) {
        super(context);
        this.stereo = stereo;
        audio = context.getSystemService(AudioManager.class);
        setVisibility(INVISIBLE);
        speaker.moveTo(26, 35);
        speaker.lineTo(26, 45);
        speaker.lineTo(33, 45);
        speaker.lineTo(42, 53);
        speaker.lineTo(42, 27);
        speaker.lineTo(33, 35);
        speaker.close();
        progress.setDuration(110);
        progress.addUpdateListener(a -> {
            level = (float) a.getAnimatedValue();
            invalidate();
        });
    }

    void setStereo(boolean stereo) {
        this.stereo = stereo;
        invalidate();
    }

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
                    == AudioManager.STREAM_MUSIC
                    && getWindowVisibility() == VISIBLE) {
                showVolume();
            }
        }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        filter.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
        if (Build.VERSION.SDK_INT >= 33) {
            getContext().registerReceiver(changes, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            getContext().registerReceiver(changes, filter);
        }
    }

    @Override protected void onDetachedFromWindow() {
        getContext().unregisterReceiver(changes);
        removeCallbacks(hide);
        animate().cancel();
        progress.cancel();
        super.onDetachedFromWindow();
    }

    private final Runnable hide = () -> animate().alpha(0).translationY(-getWidth() * .004f)
            .setDuration(220).withEndAction(() -> setVisibility(INVISIBLE)).start();

    private void showVolume() {
        int stream = AudioManager.STREAM_MUSIC;
        int min = audio.getStreamMinVolume(stream);
        int range = Math.max(1, audio.getStreamMaxVolume(stream) - min);
        float target = audio.isStreamMute(stream) ? 0 :
                Math.max(0, Math.min(1, (audio.getStreamVolume(stream) - min) / (float) range));
        silent = target == 0;
        label = Math.round(target * 100) + "%";
        setContentDescription("媒体音量 " + label);
        removeCallbacks(hide);
        animate().cancel();
        progress.cancel();
        if (getVisibility() != VISIBLE) {
            level = target;
            setAlpha(0);
            setTranslationY(-getWidth() * .008f);
            setVisibility(VISIBLE);
        } else {
            progress.setFloatValues(level, target);
            progress.start();
        }
        animate().alpha(1).translationY(0).setDuration(140).start();
        postDelayed(hide, 1500);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        int eyes = stereo ? 2 : 1;
        float width = getWidth() / (float) eyes;
        float scale = Math.min(width / 1920f, getHeight() / 300f);
        for (int eye = 0; eye < eyes; eye++) {
            canvas.save();
            canvas.translate(width * (eye + .5f) - 240 * scale, 116 * scale);
            canvas.scale(scale, scale);
            drawBar(canvas);
            canvas.restore();
        }
    }

    private void drawBar(Canvas c) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xeb101c2c);
        c.drawRoundRect(0, 0, 480, 80, 40, 40, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2);
        paint.setColor(0x506997ad);
        c.drawRoundRect(1, 1, 479, 79, 39, 39, paint);
        paint.setColor(0xfff1f8ff);
        paint.setStyle(Paint.Style.FILL);
        c.drawPath(speaker, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        paint.setStrokeCap(Paint.Cap.ROUND);
        if (silent) {
            c.drawLine(50, 35, 60, 45, paint);
            c.drawLine(50, 45, 60, 35, paint);
        } else {
            c.drawArc(33, 29, 55, 51, -40, 80, false, paint);
            c.drawArc(26, 22, 62, 58, -40, 80, false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(26);
        paint.setTextAlign(Paint.Align.RIGHT);
        c.drawText(label, 454, 49, paint);
        paint.setColor(0xff43546a);
        c.drawRoundRect(84, 34, 366, 46, 6, 6, paint);
        paint.setColor(0xff55e3cf);
        c.drawRoundRect(84, 34, 84 + 282 * level, 46, 6, 6, paint);
    }
}
