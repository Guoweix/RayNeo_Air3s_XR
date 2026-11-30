package com.xrdesk;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.util.Log;
import android.view.WindowInsets;
import android.webkit.ConsoleMessage;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebBackForwardList;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class BrowserActivity extends Activity {
    static final String LABEL = "VR 浏览器";
    static final String EXTRA_STEREO = "stereo";
    private static final String TAG = "XRDeskWebXR";
    private static final String ORIGIN = "https://xrdesk.local";
    private static final String VIDEO = "https://cdn.aframe.io/360-video-boilerplate/video/city.mp4";
    private static final String TEST_PAGE = ORIGIN + "/index.html";
    private static final String HOME = "https://www.google.com/";
    private static final String BOOKMARKS_KEY = "bookmarks";
    private static final String RECENT_VISITS_KEY = "recentVisits";
    private static final int RECENT_VISIT_LIMIT = 50;
    private static final Pattern CHROME_VERSION = Pattern.compile("\\bChrome/([0-9.]+)");
    private final Handler ui = new Handler();
    private final ArrayList<String> history = new ArrayList<>();
    private final ArrayList<String> recentVisits = new ArrayList<>();
    private final ArrayList<LinearLayout> toolbars = new ArrayList<>();
    private final ArrayList<Button> bookmarkButtons = new ArrayList<>();
    private final ArrayList<LinearLayout> bookmarkBars = new ArrayList<>();
    private final ArrayList<HorizontalScrollView> bookmarkScrolls = new ArrayList<>();
    private final LinkedHashMap<String, String> bookmarks = new LinkedHashMap<>();
    private int historyIndex = -1;
    private boolean restoringHistory;
    private boolean resumed;
    private boolean stereo;
    private EditText addressField;
    private EditText rightAddress;
    private WebView web;
    private WebView external;
    private View externalContainer;
    private WebView active;
    private FrameLayout contents;
    private LinearLayout bookmarkRow;
    private LinearLayout historyPanel;
    private ImageView mirror;
    private Bitmap visibleCopy;
    private Bitmap nextCopy;
    private boolean copying;
    private final Runnable copyRightEye = new Runnable() {
        @Override
        public void run() {
            updateRightEye();
        }
    };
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
        stereo = getIntent().getBooleanExtra(EXTRA_STEREO, false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff122034);
        LinearLayout toolbar = new LinearLayout(this);
        for (int eye = 0; eye < (stereo ? 2 : 1); eye++) addToolbar(toolbar, eye == 0);
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
        bookmarkRow = new LinearLayout(this);
        for (int eye = 0; eye < toolbars.size(); eye++) addBookmarkBar(eye == 0);
        root.addView(bookmarkRow, new LinearLayout.LayoutParams(-1, dp(44)));
        loadBookmarks();
        renderBookmarks();
        loadRecentVisits();
        contents = new FrameLayout(this);
        root.addView(contents, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.setOnApplyWindowInsetsListener(new android.view.View.OnApplyWindowInsetsListener() {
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
        web = new WebView(this);
        contents.addView(web, new FrameLayout.LayoutParams(-1, -1));
        active = web;
        useDesktopUserAgent(web);
        web.addJavascriptInterface(HeadPoseBridge.INSTANCE, "xrDeskPose");
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap icon) {
                if (view == active) controls.browserInputInvalidated(BrowserActivity.this);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                recordVisit(view, url, reload);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.isForMainFrame() || !isPage(request.getUrl().toString());
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if ("GET".equals(request.getMethod())) {
                    try {
                        if (VIDEO.equals(url) && !request.isForMainFrame()) return null;
                        if (isPage(url) && request.isForMainFrame()) {
                            return new WebResourceResponse("text/html", "UTF-8", 200, "OK",
                                    Collections.singletonMap("Content-Security-Policy",
                                            "default-src 'none'; script-src 'self'; style-src 'self'; "
                                            + "connect-src https://cdn.aframe.io; media-src blob:; base-uri 'none'; frame-ancestors 'none'"),
                                    openPage(url));
                        }
                        if (url.equals(ORIGIN + "/runtime.js") || url.equals(ORIGIN + "/test.js")
                                || url.equals(ORIGIN + "/stereo-page.js")
                                || url.equals(ORIGIN + "/benchmark.js")) {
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
        updateToolbar();
        openPageInBrowser(HOME, false);
    }

    private void addToolbar(LinearLayout container, boolean interactive) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xff17283e);
        bar.setPadding(dp(6), dp(6), dp(6), dp(6));
        container.addView(bar, new LinearLayout.LayoutParams(0, -1, 1));
        addButton(bar, "‹", "后退", interactive, new Runnable() { public void run() { navigateHistory(-1); } }, dp(44));
        addButton(bar, "›", "前进", interactive, new Runnable() { public void run() { navigateHistory(1); } }, dp(44));
        addAddress(bar, interactive);
        addButton(bar, "首页", "首页", interactive, new Runnable() {
            @Override public void run() { openAddress(HOME); }
        }, dp(64));
        addButton(bar, "刷新", "刷新", interactive, new Runnable() {
            @Override public void run() { active.reload(); }
        }, dp(64));
        bookmarkButtons.add(addButton(bar, "☆", "收藏当前页", interactive, new Runnable() {
            @Override public void run() { toggleBookmark(); }
        }, dp(48)));
        addButton(bar, "历史", "访问历史", interactive, new Runnable() {
            @Override public void run() {
                if (historyPanel == null) showHistoryPanel();
                else closeHistoryPanel();
            }
        }, dp(64));
        addButton(bar, "回正", "回正", interactive, new Runnable() {
            @Override
            public void run() {
                HeadPoseBridge.INSTANCE.recenter();
            }
        }, dp(64));
        if (!interactive) bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        toolbars.add(bar);
    }

    private void addAddress(LinearLayout bar, boolean interactive) {
        EditText field = new EditText(this);
        field.setContentDescription("输入网址");
        field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        field.setTextSize(14);
        field.setTextColor(0xfff1f7ff);
        field.setBackground(toolbarSurface(0xff243d57, 0xff49617b));
        field.setPadding(dp(12), 0, dp(12), 0);
        field.setFocusable(interactive);
        field.setClickable(interactive);
        field.setCursorVisible(interactive);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -1, 1);
        size.setMarginStart(dp(4));
        size.setMarginEnd(dp(4));
        bar.addView(field, size);
        if (!interactive) {
            rightAddress = field;
            return;
        }

        addressField = field;
        field.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(android.widget.TextView view, int action, android.view.KeyEvent event) {
                return submitAddress(action, event);
            }
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (rightAddress != null) rightAddress.setText(value);
            }
            @Override public void afterTextChanged(Editable value) {}
        });
    }

    private boolean submitAddress(int action, android.view.KeyEvent event) {
        boolean enter = event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER;
        if (action != android.view.inputmethod.EditorInfo.IME_ACTION_GO && !enter) return false;
        if (!enter || event.getAction() == android.view.KeyEvent.ACTION_UP) {
            if (openAddress(addressField.getText().toString())) {
                addressField.clearFocus();
                active.requestFocus();
                updateToolbar();
            } else addressField.setError("请输入有效的 HTTPS 网址");
        }
        return true;
    }

    boolean addressAt(float x, float y) {
        Rect bounds = new Rect();
        return addressField != null && addressField.getGlobalVisibleRect(bounds)
                && bounds.contains((int) x, (int) y);
    }

    boolean addressHasFocus() {
        return addressField != null && addressField.isFocused();
    }

    void showOriginalKeyboard() {
        View editor = getCurrentFocus();
        if (editor == null) return;
        getSystemService(android.view.inputmethod.InputMethodManager.class)
                .showSoftInput(editor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    }

    private Button addButton(LinearLayout bar, String text, String label, boolean interactive,
                             Runnable action, int width) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText(text);
        button.setTextColor(0xfff1f7ff);
        button.setTextSize(text.length() == 1 ? 24 : 14);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x407ccacc),
                toolbarSurface(0xff223850, 0), null));
        button.setContentDescription(label);
        button.setSingleLine();
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(6), 0, dp(6), 0);
        button.setAllCaps(false);
        if (interactive) {
            button.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    action.run();
                }
            });
        } else {
            button.setClickable(false);
            button.setFocusable(false);
        }
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(width, -1);
        size.setMarginStart(dp(2));
        size.setMarginEnd(dp(2));
        bar.addView(button, size);
        return button;
    }

    private GradientDrawable toolbarSurface(int fill, int border) {
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(fill);
        surface.setCornerRadius(dp(9));
        if (border != 0) surface.setStroke(dp(1), border);
        return surface;
    }

    private int dp(int pixels) {
        return Math.round(pixels * getResources().getDisplayMetrics().density);
    }

    private void addBookmarkBar(boolean interactive) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xff17283e);
        scroll.setHorizontalScrollBarEnabled(false);
        if (interactive) {
            scroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override
                public void onScrollChange(View view, int x, int y, int previousX, int previousY) {
                    if (bookmarkScrolls.size() == 2) bookmarkScrolls.get(1).scrollTo(x, 0);
                }
            });
        } else {
            scroll.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(dp(6), dp(2), dp(6), dp(4));
        scroll.addView(bar, new FrameLayout.LayoutParams(-2, -1));
        bookmarkRow.addView(scroll, new LinearLayout.LayoutParams(0, -1, 1));
        bookmarkScrolls.add(scroll);
        bookmarkBars.add(bar);
    }

    private void loadBookmarks() {
        String value = getPreferences(MODE_PRIVATE).getString(BOOKMARKS_KEY, "[]");
        try {
            JSONArray saved = new JSONArray(value);
            for (int index = 0; index < saved.length(); index++) {
                JSONObject item = saved.optJSONObject(index);
                if (item == null) continue;
                String url = item.optString("url");
                if (isHttps(url)) bookmarks.put(url, item.optString("title", url));
            }
        } catch (JSONException e) {
            Log.w(TAG, "Unable to read saved bookmarks", e);
        }
    }

    private void saveBookmarks() {
        JSONArray saved = new JSONArray();
        for (Map.Entry<String, String> item : bookmarks.entrySet()) {
            JSONObject entry = new JSONObject();
            try {
                entry.put("url", item.getKey());
                entry.put("title", item.getValue());
            } catch (JSONException e) {
                Log.w(TAG, "Unable to encode a bookmark", e);
                continue;
            }
            saved.put(entry);
        }
        getPreferences(MODE_PRIVATE).edit().putString(BOOKMARKS_KEY, saved.toString()).apply();
        renderBookmarks();
        updateBookmarkButtons();
    }

    private void toggleBookmark() {
        String url = currentAddress();
        if (bookmarks.remove(url) == null) {
            String title = active.getTitle();
            bookmarks.put(url, TextUtils.isEmpty(title) ? url : title);
        }
        saveBookmarks();
    }

    private void renderBookmarks() {
        bookmarkRow.setVisibility(bookmarks.isEmpty() ? View.GONE : View.VISIBLE);
        for (int eye = 0; eye < bookmarkBars.size(); eye++) {
            LinearLayout bar = bookmarkBars.get(eye);
            bar.removeAllViews();
            for (Map.Entry<String, String> bookmark : bookmarks.entrySet()) {
                String title = bookmark.getValue();
                String url = bookmark.getKey();
                addButton(bar, title, "打开收藏 " + title, eye == 0, new Runnable() {
                    @Override public void run() { openAddress(url); }
                }, dp(184));
                addButton(bar, "×", "删除收藏 " + title, eye == 0, new Runnable() {
                    @Override public void run() {
                        bookmarks.remove(url);
                        saveBookmarks();
                    }
                }, dp(44));
            }
        }
    }

    private void updateBookmarkButtons() {
        boolean saved = bookmarks.containsKey(currentAddress());
        for (Button button : bookmarkButtons) {
            button.setText(saved ? "★" : "☆");
            button.setContentDescription(saved ? "取消收藏当前页" : "收藏当前页");
        }
    }

    private void loadRecentVisits() {
        try {
            JSONArray saved = new JSONArray(getPreferences(MODE_PRIVATE).getString(RECENT_VISITS_KEY, "[]"));
            for (int index = 0; index < saved.length() && recentVisits.size() < RECENT_VISIT_LIMIT; index++) {
                String url = saved.optString(index);
                if (isHttps(url) && !recentVisits.contains(url)) recentVisits.add(url);
            }
        } catch (JSONException e) {
            Log.w(TAG, "Unable to read saved browsing history", e);
        }
    }

    private void saveRecentVisits() {
        getPreferences(MODE_PRIVATE).edit()
                .putString(RECENT_VISITS_KEY, new JSONArray(recentVisits).toString()).apply();
    }

    private void rememberVisit(String url) {
        if (!recentVisits.isEmpty() && url.equals(recentVisits.get(0))) return;
        recentVisits.remove(url);
        recentVisits.add(0, url);
        if (recentVisits.size() > RECENT_VISIT_LIMIT) recentVisits.remove(RECENT_VISIT_LIMIT);
        saveRecentVisits();
        if (historyPanel != null) showHistoryPanel();
    }

    private void showHistoryPanel() {
        closeHistoryPanel();
        controls.browserInputInvalidated(this);
        historyPanel = new LinearLayout(this);
        historyPanel.setBackgroundColor(0xff122034);
        historyPanel.setClickable(true);
        ScrollView leftScroll = null;
        for (int eye = 0; eye < toolbars.size(); eye++) {
            boolean interactive = eye == 0;
            LinearLayout pane = new LinearLayout(this);
            pane.setOrientation(LinearLayout.VERTICAL);
            pane.setPadding(dp(16), dp(12), dp(16), dp(12));
            if (!interactive) pane.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            historyPanel.addView(pane, new LinearLayout.LayoutParams(0, -1, 1));

            LinearLayout heading = new LinearLayout(this);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = new TextView(this);
            title.setText("历史记录");
            title.setTextSize(20);
            title.setTextColor(0xfff1f7ff);
            heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            Button clear = addButton(heading, "清空", "清空历史", interactive, new Runnable() {
                @Override public void run() {
                    recentVisits.clear();
                    saveRecentVisits();
                    showHistoryPanel();
                }
            }, dp(72));
            clear.setEnabled(!recentVisits.isEmpty());
            addButton(heading, "关闭", "关闭历史", interactive, new Runnable() {
                @Override public void run() { closeHistoryPanel(); }
            }, dp(72));
            pane.addView(heading, new LinearLayout.LayoutParams(-1, dp(44)));
            if (recentVisits.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("暂无访问记录");
                empty.setTextColor(0xffa7bad2);
                empty.setPadding(0, dp(16), 0, 0);
                pane.addView(empty);
                continue;
            }
            ScrollView scroll = new ScrollView(this);
            if (interactive) leftScroll = scroll;
            else if (leftScroll != null) {
                leftScroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                    @Override public void onScrollChange(View view, int x, int y, int oldX, int oldY) {
                        scroll.scrollTo(x, y);
                    }
                });
            }
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(list);
            pane.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            for (String url : recentVisits) {
                LinearLayout row = new LinearLayout(this);
                list.addView(row, new LinearLayout.LayoutParams(-1, dp(44)));
                Button item = addButton(row, url, "打开历史 " + url, interactive, new Runnable() {
                    @Override public void run() {
                        closeHistoryPanel();
                        openAddress(url);
                    }
                }, -1);
                item.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            }
        }
        contents.addView(historyPanel, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeHistoryPanel() {
        if (historyPanel == null) return;
        contents.removeView(historyPanel);
        historyPanel = null;
    }

    String currentAddress() {
        return historyIndex >= 0 ? history.get(historyIndex) : HOME;
    }

    private void updateToolbar() {
        for (LinearLayout bar : toolbars) {
            bar.getChildAt(0).setEnabled(historyIndex > 0);
            bar.getChildAt(1).setEnabled(historyIndex + 1 < history.size());
            bar.getChildAt(0).setAlpha(historyIndex > 0 ? 1f : 0.45f);
            bar.getChildAt(1).setAlpha(historyIndex + 1 < history.size() ? 1f : 0.45f);
            EditText address = (EditText) bar.getChildAt(2);
            if (!addressHasFocus() && !TextUtils.equals(address.getText(), currentAddress())) {
                address.setText(currentAddress());
            }
        }
        updateBookmarkButtons();
    }

    private static boolean isHttps(String url) {
        Uri uri = Uri.parse(url);
        String host = uri.getHost();
        return "https".equalsIgnoreCase(uri.getScheme()) && host != null && !host.isEmpty()
                && uri.getUserInfo() == null;
    }

    boolean openAddress(String text) {
        String url = text.trim();
        if (url.isEmpty()) return false;
        if (!url.contains("://")) url = "https://" + url;
        if (ORIGIN.equals(url) || (ORIGIN + "/").equals(url)) url = TEST_PAGE;
        if (!isHttps(url) || isDestroyed() || isFinishing()) return false;
        restoringHistory = false;
        openPageInBrowser(url, false);
        return true;
    }

    private void recordVisit(WebView view, String url, boolean reload) {
        if (view != active || url == null || !isHttps(url)) return;
        rememberVisit(url);
        if (!url.equals(currentAddress())) controls.browserInputInvalidated(this);
        if (restoringHistory && historyIndex >= 0) {
            history.set(historyIndex, url);
            restoringHistory = false;
        } else if (historyIndex < 0 || !url.equals(currentAddress())) {
            if (reload && historyIndex >= 0) history.set(historyIndex, url);
            else {
                history.subList(historyIndex + 1, history.size()).clear();
                history.add(url);
                historyIndex++;
            }
        }
        updateToolbar();
    }

    private void navigateHistory(int direction) {
        int next = historyIndex + direction;
        if (next < 0 || next >= history.size()) return;
        historyIndex = next;
        restoringHistory = true;
        openPageInBrowser(currentAddress(), true);
        updateToolbar();
    }

    private void openPageInBrowser(String url, boolean fromHistory) {
        closeHistoryPanel();
        controls.browserInputInvalidated(this);
        WebView destination = isPage(url) ? web : externalView();
        WebView previous = active;
        if (previous == web) web.evaluateJavascript("window.xrDeskEndSession?.()", null);
        if (previous != destination) {
            previous.onPause();
            (previous == web ? web : externalContainer).setVisibility(View.GONE);
            active = destination;
            (active == web ? web : externalContainer).setVisibility(View.VISIBLE);
            if (resumed) active.onResume();
            if (mirror != null) {
                mirror.setImageDrawable(null);
                ui.removeCallbacks(copyRightEye);
                ui.post(copyRightEye);
            }
        }

        if (fromHistory) {
            if (url.equals(destination.getUrl())) {
                restoringHistory = false;
                return;
            }
            WebBackForwardList nativeHistory = destination.copyBackForwardList();
            int current = nativeHistory.getCurrentIndex();
            for (int offset : new int[]{-1, 1}) {
                int index = current + offset;
                if (index >= 0 && index < nativeHistory.getSize()
                        && url.equals(nativeHistory.getItemAtIndex(index).getUrl())) {
                    destination.goBackOrForward(offset);
                    return;
                }
            }
        }
        destination.loadUrl(url);
    }

    private WebView externalView() {
        if (external != null) return external;
        // The public web runs in a WebView that has no XR Desk JavaScript interfaces.
        external = new WebView(this);
        useDesktopUserAgent(external);
        external.getSettings().setUseWideViewPort(true);
        external.getSettings().setLoadWithOverviewMode(true);
        external.getSettings().setJavaScriptEnabled(true);
        external.getSettings().setDomStorageEnabled(true);
        external.getSettings().setAllowFileAccess(false);
        external.getSettings().setAllowContentAccess(false);
        external.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !isHttps(request.getUrl().toString());
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap icon) {
                if (view == active) controls.browserInputInvalidated(BrowserActivity.this);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                recordVisit(view, url, reload);
            }
        });
        if (stereo) {
            LinearLayout eyes = new LinearLayout(this);
            eyes.addView(external, new LinearLayout.LayoutParams(0, -1, 1));
            mirror = new ImageView(this);
            mirror.setScaleType(ImageView.ScaleType.FIT_XY);
            mirror.setBackgroundColor(0xff122034);
            mirror.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            eyes.addView(mirror, new LinearLayout.LayoutParams(0, -1, 1));
            externalContainer = eyes;
        } else {
            externalContainer = external;
        }
        contents.addView(externalContainer, new FrameLayout.LayoutParams(-1, -1));
        return external;
    }

    private static void useDesktopUserAgent(WebView view) {
        Matcher chrome = CHROME_VERSION.matcher(view.getSettings().getUserAgentString());
        String browser = chrome.find() ? "Chrome/" + chrome.group(1) + " " : "";
        view.getSettings().setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) " + browser + "Safari/537.36");
    }

    void findWebTextField(float x, float y, java.util.function.Consumer<WebTextField> result) {
        WebView view = active;
        Rect bounds = new Rect();
        if (view == null || !resumed || !view.getGlobalVisibleRect(bounds)
                || !bounds.contains((int) x, (int) y)) {
            result.accept(null);
            return;
        }

        double horizontal = (x - bounds.left) / bounds.width();
        double vertical = (y - bounds.top) / bounds.height();
        String url = view.getUrl();
        String token = java.util.UUID.randomUUID().toString();
        String script = "(function() {"
                + "const field = document.activeElement;"
                + "if (!field || field.disabled || field.readOnly || "
                + "!(field.isContentEditable || field instanceof HTMLTextAreaElement "
                + "|| (field instanceof HTMLInputElement "
                + "&& /^(text|search|email|url|tel|password|number)$/.test(field.type)))) return false;"
                + "const viewport = window.visualViewport;"
                + "const x = viewport.offsetLeft + viewport.width * " + horizontal + ";"
                + "const y = viewport.offsetTop + viewport.height * " + vertical + ";"
                + "const box = field.getBoundingClientRect();"
                + "if (x < box.left || x > box.right || y < box.top || y > box.bottom) return false;"
                + "window.__xrDeskTextField = {field, token:" + JSONObject.quote(token) + "};"
                + "return true;})()";
        view.evaluateJavascript(script, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String found) {
                if (view != active || !TextUtils.equals(url, view.getUrl())) return;
                result.accept("true".equals(found) ? new WebTextField(view, url, token) : null);
            }
        });
    }

    final class WebTextField {
        private final WebView view;
        private final String url;
        private final String token;

        WebTextField(WebView view, String url, String token) {
            this.view = view;
            this.url = url;
            this.token = token;
        }

        private boolean isCurrentPage() {
            return active == view && resumed && TextUtils.equals(url, view.getUrl()) && !isFinishing();
        }

        void checkFocus(ValueCallback<String> result) {
            if (!isCurrentPage()) {
                result.onReceiveValue("false");
                return;
            }
            view.evaluateJavascript("(function() {const target = window.__xrDeskTextField;"
                    + "return !!target && target.token === " + JSONObject.quote(token)
                    + " && target.field === document.activeElement && target.field.isConnected;})()", result);
        }
    }

    private void updateRightEye() {
        if (!resumed || mirror == null || active != external || isFinishing()) return;
        int width = external.getWidth();
        int height = external.getHeight();
        if (copying || width == 0 || height == 0) {
            ui.postDelayed(copyRightEye, 50);
            return;
        }
        if (nextCopy == null || nextCopy.getWidth() != width || nextCopy.getHeight() != height) {
            nextCopy = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        Bitmap target = nextCopy;
        int[] position = new int[2];
        external.getLocationInWindow(position);
        Rect rect = new Rect(position[0], position[1], position[0] + width, position[1] + height);
        copying = true;
        try {
            PixelCopy.request(getWindow(), rect, target, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int result) {
                    copying = false;
                    if (result == PixelCopy.SUCCESS && active == external && resumed && !isFinishing()) {
                        nextCopy = visibleCopy;
                        visibleCopy = target;
                        mirror.setImageBitmap(target);
                    }
                    ui.removeCallbacks(copyRightEye);
                    if (resumed) ui.postDelayed(copyRightEye, 50);
                }
            }, ui);
        } catch (IllegalArgumentException ignored) {
            copying = false;
            ui.postDelayed(copyRightEye, 50);
        }
    }

    private InputStream openPage(String url) throws IOException {
        try (InputStream page = getAssets().open(url.equals(ORIGIN + "/benchmark.html")
                ? "webxr/benchmark.html" : "webxr/index.html")) {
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
        return TEST_PAGE.equals(url) || (ORIGIN + "/details.html").equals(url)
                || (ORIGIN + "/benchmark.html").equals(url);
    }

    @Override
    public void onBackPressed() {
        if (historyPanel != null) {
            closeHistoryPanel();
            return;
        }
        if (active == external) {
            backOrDesk();
            return;
        }
        if (web == null) return;
        web.evaluateJavascript("Boolean(window.xrDeskEndSession?.())", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String handled) {
                if (isFinishing() || isDestroyed() || "true".equals(handled)) return;
                backOrDesk();
            }
        });
    }

    private void backOrDesk() {
        if (historyIndex > 0) navigateHistory(-1);
        else controls.leaveVrBrowser();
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
        resumed = false;
        ui.removeCallbacks(copyRightEye);
        if (active != null) {
            if (active == web) web.evaluateJavascript("window.xrDeskEndSession?.()", null);
            active.onPause();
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
        resumed = true;
        active.onResume();
        ui.post(copyRightEye);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(copyRightEye);
        if (contents != null) {
            if (web != null) {
                ((ViewGroup) web.getParent()).removeView(web);
                web.destroy();
            }
            if (external != null) {
                ((ViewGroup) external.getParent()).removeView(external);
                external.destroy();
            }
            setContentView(new FrameLayout(this));
        }
        if (controls != null) controls.browserDestroyed(this);
        super.onDestroy();
    }
}
