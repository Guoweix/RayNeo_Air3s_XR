package com.xrdesk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.view.View;
import android.widget.LinearLayout;

/** Renders the browser window once and presents the same image to both eyes in 2D mode. */
final class StereoBrowserLayout extends LinearLayout {
    private final View browser;
    private final View secondEyeSpace;
    private final RenderNode browserLayer = new RenderNode("Browser left eye");

    StereoBrowserLayout(Context context, View browser) {
        super(context);
        this.browser = browser;
        secondEyeSpace = new View(context);
        secondEyeSpace.setVisibility(GONE);
        addView(browser, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        addView(secondEyeSpace, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        browserLayer.setUseCompositingLayer(true, null);
    }

    void setMirroring(boolean enabled) {
        if (enabled == isMirroring()) return;
        secondEyeSpace.setVisibility(enabled ? VISIBLE : GONE);
        if (!enabled) browserLayer.discardDisplayList();
    }

    boolean isMirroring() {
        return secondEyeSpace.getVisibility() == VISIBLE;
    }

    boolean isFullWidth() {
        return getWidth() > 0 && browser.getWidth() == getWidth();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int eyeWidth = browser.getWidth();
        int height = getHeight();
        if (secondEyeSpace.getVisibility() == GONE || !canvas.isHardwareAccelerated()
                || eyeWidth == 0 || height == 0) {
            super.dispatchDraw(canvas);
            return;
        }

        browserLayer.setPosition(0, 0, eyeWidth, height);
        RecordingCanvas eyeCanvas = browserLayer.beginRecording(eyeWidth, height);
        try {
            // Only the left eye contains live views and receives Android input.
            super.dispatchDraw(eyeCanvas);
        } finally {
            browserLayer.endRecording();
        }
        // HWUI rasterizes the compositing layer once. Both eyes sample it in this window frame.
        canvas.drawRenderNode(browserLayer);
        int saved = canvas.save();
        canvas.translate(getWidth() - eyeWidth, 0);
        canvas.drawRenderNode(browserLayer);
        canvas.restoreToCount(saved);
    }

    @Override
    protected void onDetachedFromWindow() {
        browserLayer.discardDisplayList();
        super.onDetachedFromWindow();
    }
}
