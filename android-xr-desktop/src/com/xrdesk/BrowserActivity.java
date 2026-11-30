package com.xrdesk;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowInsets;
import android.webkit.ConsoleMessage;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

public final class BrowserActivity extends Activity {
    static final String LABEL = "VR 浏览器";
    static final String EXTRA_STEREO = "stereo";
    private static final String TAG = "XRDeskWebXR";
    private static final String ORIGIN = "https://xrdesk.local";
    private static final String HOME = ORIGIN + "/index.html";
    private WebView web;
    private MainActivity controls;
    private UsbImuPoseSource imu;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        controls = WorkspaceSession.get(this).controls;
        if (controls == null || !controls.attachVrBrowser(this)) {
            finishAndRemoveTask();
            return;
        }
        web = new WebView(this);
        setContentView(web);
        web.setOnApplyWindowInsetsListener(new android.view.View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(android.view.View view, WindowInsets insets) {
                android.view.WindowInsetsController controller = view.getWindowInsetsController();
                if (controller != null && insets.isVisible(WindowInsets.Type.systemBars())) {
                    controller.hide(WindowInsets.Type.systemBars());
                }
                return insets;
            }
        });
        imu = new UsbImuPoseSource(this);
        web.addJavascriptInterface(HeadPoseBridge.INSTANCE, "xrDeskPose");
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.isForMainFrame() || !isPage(request.getUrl().toString());
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if ("GET".equals(request.getMethod())) {
                    try {
                        if (isPage(url) && request.isForMainFrame()) {
                            return new WebResourceResponse("text/html", "UTF-8", 200, "OK",
                                    Collections.singletonMap("Content-Security-Policy",
                                            "default-src 'none'; script-src 'self'; style-src 'self'; "
                                            + "base-uri 'none'; frame-ancestors 'none'"),
                                    openPage());
                        }
                        if (url.equals(ORIGIN + "/runtime.js") || url.equals(ORIGIN + "/test.js")
                                || url.equals(ORIGIN + "/stereo-page.js")) {
                            return new WebResourceResponse("text/javascript", "UTF-8",
                                    getAssets().open("webxr" + url.substring(ORIGIN.length())));
                        }
                        if (url.equals(ORIGIN + "/test.css")) {
                            return new WebResourceResponse("text/css", "UTF-8",
                                    getAssets().open("webxr/test.css"));
                        }
                    } catch (IOException e) {
                        Log.e(TAG, "Unable to read bundled page", e);
                    }
                }
                return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                        Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                Log.i(TAG, message.message());
                return true;
            }
        });
        web.loadUrl(HOME);
    }

    private InputStream openPage() throws IOException {
        try (InputStream page = getAssets().open("webxr/index.html")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int size;
            while ((size = page.read(buffer)) != -1) bytes.write(buffer, 0, size);
            String html = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            int head = html.indexOf("<head>");
            if (head < 0) throw new IOException("Bundled page is missing its head");
            int insertion = head + "<head>".length();
            // This parser-blocking script runs before the original page scripts.
            String injected = html.substring(0, insertion) + "\n<script src=\"/runtime.js\"></script>"
                    + html.substring(insertion);
            if (getIntent().getBooleanExtra(EXTRA_STEREO, false)) {
                injected = injected.replace("<body>", "<body class=\"stereo-page\">")
                        .replace("</body>", "<script src=\"/stereo-page.js\" defer></script></body>");
            }
            return new ByteArrayInputStream(injected.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static boolean isPage(String url) {
        return HOME.equals(url) || (ORIGIN + "/details.html").equals(url);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("Boolean(window.xrDeskEndSession?.())", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String handled) {
                if (isFinishing() || isDestroyed() || "true".equals(handled)) return;
                if (web.canGoBack()) web.goBack();
                else controls.leaveVrBrowser();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (imu == null) return;
        HeadPoseBridge.INSTANCE.attach(imu);
        imu.start();
    }

    @Override
    protected void onStop() {
        if (imu != null) {
            imu.stop();
            HeadPoseBridge.INSTANCE.detach(imu);
        }
        super.onStop();
    }

    @Override
    protected void onPause() {
        if (web != null) {
            web.evaluateJavascript("window.xrDeskEndSession?.()", null);
            web.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web == null) return;
        if (getDisplay() == null || getDisplay().getDisplayId() == android.view.Display.DEFAULT_DISPLAY) {
            finishAndRemoveTask();
            return;
        }
        web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            setContentView(new android.widget.FrameLayout(this));
            web.destroy();
        }
        if (controls != null) controls.browserDestroyed(this);
        super.onDestroy();
    }
}
