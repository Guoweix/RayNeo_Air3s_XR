package com.xrdesk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.view.View;
import android.webkit.WebView;
import android.widget.LinearLayout;

final class StereoWebViewLayout extends LinearLayout {
    private final WebView webView;
    private final View secondEyeSpace;
    private final RenderNode pageLayer = new RenderNode("Stereo web page");

    StereoWebViewLayout(Context context, WebView webView) {
        super(context);
        this.webView = webView;
        secondEyeSpace = new View(context);
        addView(webView, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        addView(secondEyeSpace, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        pageLayer.setUseCompositingLayer(true, null);
    }

    void setImmersive(boolean immersive) {
        secondEyeSpace.setVisibility(immersive ? GONE : VISIBLE);
        if (immersive) pageLayer.discardDisplayList();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int eyeWidth = webView.getWidth();
        int height = getHeight();
        if (secondEyeSpace.getVisibility() == GONE || !canvas.isHardwareAccelerated()
                || eyeWidth == 0 || height == 0) {
            super.dispatchDraw(canvas);
            return;
        }

        pageLayer.setPosition(0, 0, eyeWidth, height);
        RecordingCanvas pageCanvas = pageLayer.beginRecording(eyeWidth, height);
        try {
            // Leave the WebView attached in the first eye so it handles Android input and focus.
            super.dispatchDraw(pageCanvas);
        } finally {
            pageLayer.endRecording();
        }
        // HWUI rasterizes the compositing layer once. Both eyes sample it in this window frame.
        canvas.drawRenderNode(pageLayer);
        int saved = canvas.save();
        canvas.translate(getWidth() - eyeWidth, 0);
        canvas.drawRenderNode(pageLayer);
        canvas.restoreToCount(saved);
    }

    @Override
    protected void onDetachedFromWindow() {
        pageLayer.discardDisplayList();
        super.onDetachedFromWindow();
    }
}
