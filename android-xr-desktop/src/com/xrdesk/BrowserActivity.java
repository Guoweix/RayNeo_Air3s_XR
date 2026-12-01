package com.xrdesk;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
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

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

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
    static final String EXTRA_URL = "url";
    private static final String TAG = "XRDeskWebXR";
    private static final String ORIGIN = "https://xrdesk.local";
    private static final String VIDEO =
            "https://d25a56pc18k0co.cloudfront.net/sloths_binaural_3840_180_3D-injected.mp4";
    private static final String TEST_PAGE = ORIGIN + "/index.html";
    private static final String HOME = "https://www.google.com/";
    private static final int TAB_LIMIT = 3;
    private static final String BOOKMARKS_KEY = "bookmarks";
    private static final String RECENT_VISITS_KEY = "recentVisits";
    private static final int RECENT_VISIT_LIMIT = 50;
    private static final Pattern CHROME_VERSION = Pattern.compile("\\bChrome/([0-9.]+)");
    private final Handler ui = new Handler();
    private final ArrayList<String> recentVisits = new ArrayList<>();
    private final ArrayList<LinearLayout> toolbars = new ArrayList<>();
    private final ArrayList<Button> bookmarkButtons = new ArrayList<>();
    private final ArrayList<Button> zoomLabels = new ArrayList<>();
    private final ArrayList<LinearLayout> bookmarkBars = new ArrayList<>();
    private final ArrayList<HorizontalScrollView> bookmarkScrolls = new ArrayList<>();
    private final LinkedHashMap<String, String> bookmarks = new LinkedHashMap<>();
    private boolean resumed;
    private boolean stereo;
    private EditText addressField;
    private EditText rightAddress;
    private FrameLayout contents;
    private LinearLayout toolbarRow;
    private LinearLayout bookmarkRow;
    private LinearLayout tabRow;
    private boolean externalImmersive;
    private BrowserTab immersiveTab;
    private FrameLayout externalOverlay;
    private String externalRuntimeSource;
    private final ArrayList<BrowserTab> tabs = new ArrayList<>();
    private final ArrayList<LinearLayout> tabBars = new ArrayList<>();
    private BrowserTab tab;

    private final class BrowserTab {
        final FrameLayout page = new FrameLayout(BrowserActivity.this);
        final ArrayList<String> history = new ArrayList<>();
        int historyIndex = -1;
        boolean restoringHistory;
        WebView web;
        WebView external;
        View externalContainer;
        WebView active;
        ImageView mirror;
        Bitmap visibleCopy;
        Bitmap nextCopy;
        boolean copying;
        boolean destroyed;
        int bundledZoom = 100;
        float externalBaseScale;
        float externalScale;

        String address() {
            return historyIndex >= 0 ? history.get(historyIndex) : HOME;
        }
    }
    private LinearLayout historyPanel;
    private LinearLayout linkMenu;
    private LinearLayout findRow;
    private final ArrayList<EditText> findInputs = new ArrayList<>();
    private final ArrayList<TextView> findResults = new ArrayList<>();
    private final ArrayList<Button> findNavigation = new ArrayList<>();
    private WebView findView;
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
        toolbarRow = toolbar;
        for (int eye = 0; eye < (stereo ? 2 : 1); eye++) addToolbar(toolbar, eye == 0);
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
        tabRow = new LinearLayout(this);
        for (int eye = 0; eye < toolbars.size(); eye++) {
            LinearLayout bar = new LinearLayout(this);
            bar.setPadding(dp(6), dp(3), dp(6), dp(3));
            bar.setBackgroundColor(0xff17283e);
            if (eye != 0) bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            tabRow.addView(bar, new LinearLayout.LayoutParams(0, -1, 1));
            tabBars.add(bar);
        }
        root.addView(tabRow, new LinearLayout.LayoutParams(-1, dp(42)));
        bookmarkRow = new LinearLayout(this);
        for (int eye = 0; eye < toolbars.size(); eye++) addBookmarkBar(eye == 0);
        root.addView(bookmarkRow, new LinearLayout.LayoutParams(-1, dp(44)));
        loadBookmarks();
        renderBookmarks();
        loadRecentVisits();
        addFindBar(root);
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
        String initialUrl = getIntent().getStringExtra(EXTRA_URL);
        openNewTab(initialUrl == null ? HOME : initialUrl);
    }

    private void createBundledView(BrowserTab owner) {
        owner.web = new WebView(this);
        owner.page.addView(owner.web, new FrameLayout.LayoutParams(-1, -1));
        owner.active = owner.web;
        useDesktopUserAgent(owner.web);
        owner.web.addJavascriptInterface(HeadPoseBridge.INSTANCE, "xrDeskPose");
        owner.web.getSettings().setJavaScriptEnabled(true);
        owner.web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        owner.web.getSettings().setAllowFileAccess(false);
        owner.web.getSettings().setAllowContentAccess(false);
        addLinkLongPress(owner, owner.web);
        owner.web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap icon) {
                if (owner == tab && view == owner.active) pageStarted();
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                recordVisit(owner, view, url, reload);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!owner.destroyed && url.equals(view.getUrl()) && isPage(url)) applyBundledZoom(owner);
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
                                            + "media-src " + VIDEO + "; base-uri 'none'; frame-ancestors 'none'"),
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
        owner.web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (!owner.destroyed && owner.active == view) renderTabs();
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                Log.i(TAG, message.message());
                return true;
            }
        });
    }

    private boolean openNewTab(String url) {
        if (tabs.size() == TAB_LIMIT) return false;
        BrowserTab item = new BrowserTab();
        createBundledView(item);
        tabs.add(item);
        contents.addView(item.page, new FrameLayout.LayoutParams(-1, -1));
        selectTab(item);
        openPageInBrowser(url, false);
        return true;
    }

    private void selectTab(BrowserTab selected) {
        if (selected == tab) return;
        exitExternalImmersive();
        closeLinkMenu();
        closeFind();
        closeHistoryPanel();
        controls.browserInputInvalidated(this);
        if (tab != null) {
            if (tab.active == tab.web) tab.web.evaluateJavascript("window.xrDeskEndSession?.()", null);
            tab.active.onPause();
            tab.page.setVisibility(View.GONE);
        }
        tab = selected;
        tab.page.setVisibility(View.VISIBLE);
        addressField.clearFocus();
        tab.active.requestFocus();
        if (resumed) tab.active.onResume();
        updateToolbar();
        renderTabs();
        ui.removeCallbacks(copyRightEye);
        ui.post(copyRightEye);
    }

    private void closeTab(BrowserTab item) {
        if (tabs.size() == 1) return;
        exitExternalImmersive();
        int index = tabs.indexOf(item);
        if (index < 0) return;
        tabs.remove(index);
        if (item == tab) selectTab(tabs.get(Math.min(index, tabs.size() - 1)));
        destroyTab(item);
        renderTabs();
    }

    private void destroyTab(BrowserTab item) {
        item.destroyed = true;
        if (item.page.getParent() == contents) contents.removeView(item.page);
        item.page.removeAllViews();
        item.web.destroy();
        if (item.external != null) {
            if (item.external.getParent() instanceof ViewGroup) {
                ((ViewGroup) item.external.getParent()).removeView(item.external);
            }
            item.external.destroy();
        }
    }

    private void renderTabs() {
        for (int eye = 0; eye < tabBars.size(); eye++) {
            LinearLayout bar = tabBars.get(eye);
            bar.removeAllViews();
            boolean interactive = eye == 0;
            for (int index = 0; index < tabs.size(); index++) {
                BrowserTab item = tabs.get(index);
                int number = index + 1;
                String title = item.active.getTitle();
                if (TextUtils.isEmpty(title)) title = Uri.parse(item.address()).getHost();
                Button entry = addButton(bar, title == null ? "标签 " + number : title,
                        "切换标签 " + number, interactive, new Runnable() {
                            @Override public void run() { selectTab(item); }
                        }, dp(160));
                entry.setSelected(item == tab);
                if (item == tab) entry.setBackground(toolbarSurface(0xff315874, 0xff88dad0));
                Button close = addButton(bar, "×", "关闭标签 " + number, interactive, new Runnable() {
                    @Override public void run() { closeTab(item); }
                }, dp(40));
                close.setEnabled(tabs.size() > 1);
                close.setAlpha(tabs.size() > 1 ? 1f : 0.45f);
            }
            Button add = addButton(bar, "+", "新建标签", interactive, new Runnable() {
                @Override public void run() { openNewTab(HOME); }
            }, dp(44));
            add.setEnabled(tabs.size() < TAB_LIMIT);
            add.setAlpha(tabs.size() < TAB_LIMIT ? 1f : 0.45f);
        }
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
            @Override public void run() { tab.active.reload(); }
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
        addButton(bar, "查找", "页内查找", interactive, new Runnable() {
            @Override public void run() {
                if (findView == null) openFind();
                else closeFind();
            }
        }, dp(64));
        addButton(bar, "−", "缩小页面", interactive, new Runnable() {
            @Override public void run() { changePageZoom(-25); }
        }, dp(44));
        zoomLabels.add(addButton(bar, "100%", "重置缩放", interactive, new Runnable() {
            @Override public void run() { changePageZoom(0); }
        }, dp(66)));
        addButton(bar, "+", "放大页面", interactive, new Runnable() {
            @Override public void run() { changePageZoom(25); }
        }, dp(44));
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
                tab.active.requestFocus();
                updateToolbar();
            } else addressField.setError("请输入有效的 HTTPS 网址");
        }
        return true;
    }

    boolean toolbarEditorAt(float x, float y) {
        Rect bounds = new Rect();
        int px = (int) x;
        int py = (int) y;
        return (addressField.getGlobalVisibleRect(bounds) && bounds.contains(px, py))
                || (findView != null && findInputs.get(0).getGlobalVisibleRect(bounds) && bounds.contains(px, py));
    }

    private boolean addressHasFocus() {
        return addressField != null && addressField.isFocused();
    }

    boolean toolbarEditorHasFocus() {
        return addressHasFocus() || (findView != null && findInputs.get(0).isFocused());
    }

    void showOriginalKeyboard() {
        final View editor = getCurrentFocus();
        if (editor == null) return;
        final android.view.inputmethod.InputMethodManager keyboard =
                getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (Build.VERSION.SDK_INT < 36) {
            keyboard.showSoftInput(editor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            return;
        }
        // Android 16 caches the editor's automatic IME request, which the system rejected
        // while the accessibility service was deferring the keyboard. Clear that request
        // before asking again, or the second show is treated as a duplicate and cancelled.
        WindowInsets insets = editor.getRootWindowInsets();
        if (insets != null && insets.isVisible(WindowInsets.Type.ime())) {
            keyboard.showSoftInput(editor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            return;
        }
        android.view.WindowInsetsController controller = editor.getWindowInsetsController();
        if (controller != null) controller.hide(WindowInsets.Type.ime());
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                View current = getCurrentFocus();
                if (current == null) current = editor;
                Log.i(TAG, "Renewed the deferred browser IME request");
                keyboard.showSoftInput(current,
                        android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        }, 180);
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
            String title = tab.active.getTitle();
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

    private void addFindBar(LinearLayout root) {
        findRow = new LinearLayout(this);
        findRow.setVisibility(View.GONE);
        root.addView(findRow, new LinearLayout.LayoutParams(-1, dp(48)));
        for (int eye = 0; eye < toolbars.size(); eye++) {
            boolean interactive = eye == 0;
            LinearLayout bar = new LinearLayout(this);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(dp(8), dp(4), dp(8), dp(4));
            bar.setBackgroundColor(0xff17283e);
            if (!interactive) bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            findRow.addView(bar, new LinearLayout.LayoutParams(0, -1, 1));

            EditText field = new EditText(this);
            field.setContentDescription("搜索此页面");
            field.setHint("搜索此页面");
            field.setTextSize(14);
            field.setTextColor(0xfff1f7ff);
            field.setHintTextColor(0xffa7bad2);
            field.setBackground(toolbarSurface(0xff243d57, 0xff49617b));
            field.setPadding(dp(12), 0, dp(12), 0);
            field.setSingleLine(true);
            field.setFocusable(interactive);
            field.setClickable(interactive);
            field.setCursorVisible(interactive);
            bar.addView(field, new LinearLayout.LayoutParams(0, -1, 1));
            findInputs.add(field);
            if (interactive) field.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
                @Override public void afterTextChanged(Editable value) {}
                @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                    searchPage(value.toString());
                }
            });

            TextView result = new TextView(this);
            result.setGravity(Gravity.CENTER);
            result.setTextColor(0xfff1f7ff);
            bar.addView(result, new LinearLayout.LayoutParams(dp(84), -1));
            findResults.add(result);
            findNavigation.add(addButton(bar, "‹", "上一处匹配", interactive, new Runnable() {
                @Override public void run() { findView.findNext(false); }
            }, dp(44)));
            findNavigation.add(addButton(bar, "›", "下一处匹配", interactive, new Runnable() {
                @Override public void run() { findView.findNext(true); }
            }, dp(44)));
            addButton(bar, "关闭", "关闭页内查找", interactive, new Runnable() {
                @Override public void run() { closeFind(); }
            }, dp(64));
        }
    }

    private void openFind() {
        closeLinkMenu();
        closeHistoryPanel();
        controls.browserInputInvalidated(this);
        WebView view = tab.active;
        findView = view;
        view.setFindListener(new WebView.FindListener() {
            @Override
            public void onFindResultReceived(int match, int count, boolean done) {
                if (findView == view && done && findInputs.get(0).length() > 0) {
                    showFindResult(count == 0 ? 0 : match + 1, count);
                }
            }
        });
        findInputs.get(0).setText("");
        showFindResult(0, 0);
        findRow.setVisibility(View.VISIBLE);
    }

    private void searchPage(String term) {
        if (findInputs.size() > 1) findInputs.get(1).setText(term);
        if (findView == null) return;
        showFindResult(0, 0);
        if (term.isEmpty()) findView.clearMatches();
        else findView.findAllAsync(term);
    }

    private void showFindResult(int match, int count) {
        for (TextView result : findResults) result.setText(match + " / " + count);
        for (Button button : findNavigation) {
            button.setEnabled(count > 0);
            button.setAlpha(count > 0 ? 1f : 0.45f);
        }
    }

    private void closeFind() {
        WebView view = findView;
        if (view == null) return;
        findView = null;
        view.setFindListener(null);
        view.clearMatches();
        boolean editorFocused = findInputs.get(0).isFocused();
        findRow.setVisibility(View.GONE);
        if (editorFocused) view.requestFocus();
        controls.browserInputInvalidated(this);
    }

    private void pageStarted() {
        exitExternalImmersive();
        closeLinkMenu();
        if (findView == null) controls.browserInputInvalidated(this);
        else closeFind();
    }

    private int pageZoom() {
        if (tab.active == tab.web) return tab.bundledZoom;
        if (tab.externalBaseScale <= 0 || tab.externalScale <= 0) return 100;
        return Math.round(100 * tab.externalScale / tab.externalBaseScale);
    }

    private void updateZoomLabels() {
        for (Button label : zoomLabels) label.setText(pageZoom() + "%");
    }

    private void changePageZoom(int change) {
        int percent = change == 0 ? 100 : Math.max(50, Math.min(250, pageZoom() + change));
        if (tab.active == tab.web) {
            if (!isPage(tab.web.getUrl())) return;
            tab.bundledZoom = percent;
            applyBundledZoom(tab);
            updateZoomLabels();
            return;
        }
        float current = tab.externalScale > 0 ? tab.externalScale : tab.external.getScale();
        if (current <= 0) return;
        if (tab.externalBaseScale <= 0) tab.externalBaseScale = current;
        tab.external.zoomBy(tab.externalBaseScale * percent / (100 * current));
    }

    private void applyBundledZoom(BrowserTab owner) {
        // Scale the page content per eye. The immersive canvas and the stereo split stay fixed.
        owner.web.evaluateJavascript("(function(){const page=document.querySelector('main');"
                + "if(page)page.style.zoom='" + owner.bundledZoom + "%';})()", null);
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
        closeLinkMenu();
        closeFind();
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
        return tab.address();
    }

    private void updateToolbar() {
        for (LinearLayout bar : toolbars) {
            bar.getChildAt(0).setEnabled(tab.historyIndex > 0);
            bar.getChildAt(1).setEnabled(tab.historyIndex + 1 < tab.history.size());
            bar.getChildAt(0).setAlpha(tab.historyIndex > 0 ? 1f : 0.45f);
            bar.getChildAt(1).setAlpha(tab.historyIndex + 1 < tab.history.size() ? 1f : 0.45f);
            EditText address = (EditText) bar.getChildAt(2);
            if (!addressHasFocus() && !TextUtils.equals(address.getText(), currentAddress())) {
                address.setText(currentAddress());
            }
        }
        updateBookmarkButtons();
        updateZoomLabels();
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
        tab.restoringHistory = false;
        openPageInBrowser(url, false);
        return true;
    }

    private void recordVisit(BrowserTab owner, WebView view, String url, boolean reload) {
        if (owner.destroyed || view != owner.active || url == null || !isHttps(url)) return;
        rememberVisit(url);
        if (owner == tab && !url.equals(owner.address())) controls.browserInputInvalidated(this);
        if (owner.restoringHistory && owner.historyIndex >= 0) {
            owner.history.set(owner.historyIndex, url);
            owner.restoringHistory = false;
        } else if (owner.historyIndex < 0 || !url.equals(owner.address())) {
            if (reload && owner.historyIndex >= 0) owner.history.set(owner.historyIndex, url);
            else {
                owner.history.subList(owner.historyIndex + 1, owner.history.size()).clear();
                owner.history.add(url);
                owner.historyIndex++;
            }
        }
        if (owner == tab) updateToolbar();
        renderTabs();
    }

    private void navigateHistory(int direction) {
        int next = tab.historyIndex + direction;
        if (next < 0 || next >= tab.history.size()) return;
        tab.historyIndex = next;
        tab.restoringHistory = true;
        openPageInBrowser(currentAddress(), true);
        updateToolbar();
    }

    private void openPageInBrowser(String url, boolean fromHistory) {
        exitExternalImmersive();
        closeLinkMenu();
        closeFind();
        closeHistoryPanel();
        controls.browserInputInvalidated(this);
        WebView destination = isPage(url) ? tab.web : externalView(tab);
        WebView previous = tab.active;
        if (previous == tab.web) tab.web.evaluateJavascript("window.xrDeskEndSession?.()", null);
        if (previous != destination) {
            previous.onPause();
            (previous == tab.web ? tab.web : tab.externalContainer).setVisibility(View.GONE);
            tab.active = destination;
            (tab.active == tab.web ? tab.web : tab.externalContainer).setVisibility(View.VISIBLE);
            if (resumed) tab.active.onResume();
            if (tab.mirror != null) {
                tab.mirror.setImageDrawable(null);
                ui.removeCallbacks(copyRightEye);
                ui.post(copyRightEye);
            }
        }

        if (fromHistory) {
            if (url.equals(destination.getUrl())) {
                tab.restoringHistory = false;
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

    private WebView externalView(BrowserTab owner) {
        if (owner.external != null) return owner.external;
        // Public pages get a read-only pose bridge and the same minimal WebXR runtime
        // as the bundled pages. Only the layout and eye output differ.
        owner.external = new WebView(this);
        useDesktopUserAgent(owner.external);
        owner.external.getSettings().setUseWideViewPort(true);
        owner.external.getSettings().setLoadWithOverviewMode(true);
        owner.external.getSettings().setJavaScriptEnabled(true);
        owner.external.getSettings().setDomStorageEnabled(true);
        owner.external.getSettings().setAllowFileAccess(false);
        owner.external.getSettings().setAllowContentAccess(false);
        owner.external.addJavascriptInterface(HeadPoseBridge.INSTANCE, "xrDeskPose");
        owner.external.addJavascriptInterface(new ExternalXrDisplay(owner), "xrDeskDisplay");
        installExternalRuntime(owner);
        addLinkLongPress(owner, owner.external);
        owner.external.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !isHttps(request.getUrl().toString());
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap icon) {
                owner.externalBaseScale = 0;
                owner.externalScale = 0;
                if (owner == tab && view == owner.active) pageStarted();
            }

            @Override
            public void onScaleChanged(WebView view, float oldScale, float newScale) {
                owner.externalScale = newScale;
                if (owner == tab && view == owner.active) updateZoomLabels();
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                recordVisit(owner, view, url, reload);
            }
        });
        owner.external.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (!owner.destroyed && owner.active == view) renderTabs();
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                Log.i(TAG, "page: " + message.message());
                return true;
            }
        });
        if (stereo) {
            LinearLayout eyes = new LinearLayout(this);
            eyes.addView(owner.external, new LinearLayout.LayoutParams(0, -1, 1));
            owner.mirror = new ImageView(this);
            owner.mirror.setScaleType(ImageView.ScaleType.FIT_XY);
            owner.mirror.setBackgroundColor(0xff122034);
            owner.mirror.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            eyes.addView(owner.mirror, new LinearLayout.LayoutParams(0, -1, 1));
            owner.externalContainer = eyes;
        } else {
            owner.externalContainer = owner.external;
        }
        owner.page.addView(owner.externalContainer, new FrameLayout.LayoutParams(-1, -1));
        return owner.external;
    }

    private void installExternalRuntime(BrowserTab owner) {
        String source = externalRuntimeSource();
        if (source.isEmpty()) return;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Log.w(TAG, "WebView does not support document-start scripts");
            return;
        }
        WebViewCompat.addDocumentStartJavaScript(owner.external, source, Collections.singleton("*"));
    }

    private String externalRuntimeSource() {
        if (externalRuntimeSource != null) return externalRuntimeSource;
        try (InputStream input = getAssets().open("webxr/runtime.js")) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int size;
            while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
            externalRuntimeSource = new String(output.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Log.e(TAG, "Unable to read the external WebXR runtime", e);
            externalRuntimeSource = "";
        }
        return externalRuntimeSource;
    }

    private final class ExternalXrDisplay {
        private final BrowserTab owner;

        ExternalXrDisplay(BrowserTab owner) {
            this.owner = owner;
        }

        @android.webkit.JavascriptInterface
        public void setImmersive(final boolean immersive) {
            ui.post(new Runnable() {
                @Override public void run() {
                    if (immersive) enterExternalImmersive(owner);
                    else if (immersiveTab == owner) exitExternalImmersive();
                }
            });
        }

    }

    private void enterExternalImmersive(BrowserTab owner) {
        if (owner == null || owner.destroyed || owner != tab || owner.active != owner.external
                || isFinishing() || isDestroyed()) return;
        if (immersiveTab != null && immersiveTab != owner) exitExternalImmersive();
        if (externalImmersive) return;
        externalImmersive = true;
        immersiveTab = owner;
        closeLinkMenu();
        closeFind();
        closeHistoryPanel();
        if (owner.mirror != null) owner.mirror.setVisibility(View.GONE);
        toolbarRow.setVisibility(View.GONE);
        tabRow.setVisibility(View.GONE);
        bookmarkRow.setVisibility(View.GONE);
        findRow.setVisibility(View.GONE);
        controls.browserInputInvalidated(this);
        showExternalOverlay();
        Log.i(TAG, "External XR session started");
    }

    private void exitExternalImmersive() {
        if (!externalImmersive) return;
        BrowserTab owner = immersiveTab;
        externalImmersive = false;
        immersiveTab = null;
        hideExternalOverlay();
        toolbarRow.setVisibility(View.VISIBLE);
        tabRow.setVisibility(View.VISIBLE);
        bookmarkRow.setVisibility(bookmarks.isEmpty() ? View.GONE : View.VISIBLE);
        findRow.setVisibility(View.GONE);
        if (owner != null && !owner.destroyed && owner.mirror != null) {
            owner.mirror.setVisibility(View.VISIBLE);
            owner.mirror.setImageDrawable(null);
            if (owner == tab && owner.active == owner.external && resumed) {
                ui.removeCallbacks(copyRightEye);
                ui.post(copyRightEye);
            }
        }
        Log.i(TAG, "External XR session ended");
    }

    private void showExternalOverlay() {
        if (externalOverlay == null) externalOverlay = buildExternalOverlay();
        externalOverlay.setAlpha(0f);
        externalOverlay.setVisibility(View.VISIBLE);
        contents.bringChildToFront(externalOverlay);
        externalOverlay.animate().alpha(1f).setDuration(180).start();
    }

    private void hideExternalOverlay() {
        if (externalOverlay != null) externalOverlay.setVisibility(View.GONE);
    }

    private FrameLayout buildExternalOverlay() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setClickable(false);
        overlay.setFocusable(false);
        LinearLayout eyes = new LinearLayout(this);
        eyes.setOrientation(LinearLayout.HORIZONTAL);
        int eyeCount = stereo ? 2 : 1;
        for (int eye = 0; eye < eyeCount; eye++) {
            boolean interactive = eye == 0;
            FrameLayout pane = new FrameLayout(this);
            if (!interactive) {
                pane.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
            LinearLayout card = buildExternalXrCard(interactive);
            FrameLayout.LayoutParams box = new FrameLayout.LayoutParams(-2, -2,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            box.bottomMargin = dp(22);
            pane.addView(card, box);
            eyes.addView(pane, new LinearLayout.LayoutParams(0, -1, 1));
        }
        overlay.addView(eyes, new FrameLayout.LayoutParams(-1, -1));
        contents.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        return overlay;
    }

    private LinearLayout buildExternalXrCard(boolean interactive) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable surface = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xee0d1a28, 0xee1a3044});
        surface.setCornerRadius(dp(26));
        surface.setStroke(dp(1), 0x554e6f8a);
        card.setBackground(surface);
        card.setElevation(dp(12));

        TextView badge = new TextView(this);
        badge.setText("XR");
        badge.setTextSize(12);
        badge.setTextColor(0xff73d3c8);
        badge.setLetterSpacing(0.12f);
        badge.setGravity(Gravity.CENTER);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(badge, new LinearLayout.LayoutParams(dp(36), dp(44)));

        View divider = new View(this);
        divider.setBackgroundColor(0x334e6f8a);
        LinearLayout.LayoutParams dividerSize = new LinearLayout.LayoutParams(dp(1), dp(26));
        dividerSize.setMarginStart(dp(2));
        dividerSize.setMarginEnd(dp(6));
        card.addView(divider, dividerSize);

        Button recenter = externalOverlayButton("角度居中", 0xff73d3c8, 0xff102b29,
                interactive, new Runnable() {
                    @Override public void run() {
                        HeadPoseBridge.INSTANCE.recenter();
                    }
                });
        Button exit = externalOverlayButton("退出 VR", 0xff4a2f35, 0xffffd6d6,
                interactive, new Runnable() {
                    @Override public void run() {
                        endExternalSession();
                    }
                });
        card.addView(recenter, externalOverlayButtonSize(6));
        card.addView(exit, externalOverlayButtonSize(2));
        if (!interactive) {
            card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        return card;
    }

    private LinearLayout.LayoutParams externalOverlayButtonSize(int endMargin) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, dp(44));
        size.setMarginStart(dp(4));
        size.setMarginEnd(dp(endMargin));
        return size;
    }

    private Button externalOverlayButton(String text, int fill, int textColor,
                                         boolean interactive, Runnable action) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText(text);
        button.setTextColor(textColor);
        button.setTextSize(16);
        button.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        button.setAllCaps(false);
        button.setSingleLine(true);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(18), 0, dp(18), 0);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(fill);
        surface.setCornerRadius(dp(16));
        surface.setStroke(dp(1), fill == 0xff73d3c8 ? 0x5573d3c8 : 0x557a4a55);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), surface, null));
        if (interactive) {
            button.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    action.run();
                }
            });
        } else {
            button.setClickable(false);
            button.setFocusable(false);
            button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        return button;
    }

    private void endExternalSession() {
        final BrowserTab owner = immersiveTab;
        if (owner != null && !owner.destroyed && owner.external != null) {
            owner.external.evaluateJavascript("window.xrDeskEndSession?.()", null);
        }
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (externalImmersive && (owner == null || immersiveTab == owner)) {
                    exitExternalImmersive();
                }
            }
        }, 400);
    }

    private static void useDesktopUserAgent(WebView view) {
        Matcher chrome = CHROME_VERSION.matcher(view.getSettings().getUserAgentString());
        String browser = chrome.find() ? "Chrome/" + chrome.group(1) + " " : "";
        view.getSettings().setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) " + browser + "Safari/537.36");
    }

    private void addLinkLongPress(BrowserTab owner, WebView view) {
        view.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View pressed) {
                if (tab != owner || owner.active != view || !resumed) return false;
                WebView.HitTestResult hit = view.getHitTestResult();
                if (hit == null) return false;
                if (hit.getType() == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
                    String url = hit.getExtra();
                    if (url == null || !isHttps(url)) return false;
                    showLinkMenu(url);
                    return true;
                }
                if (hit.getType() != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) return false;
                String page = view.getUrl();
                Handler reply = new Handler(Looper.getMainLooper(), new Handler.Callback() {
                    @Override public boolean handleMessage(Message message) {
                        String url = message.getData().getString("url");
                        if (tab == owner && !owner.destroyed && owner.active == view && resumed
                                && TextUtils.equals(page, view.getUrl()) && url != null && isHttps(url)) {
                            showLinkMenu(url);
                        }
                        return true;
                    }
                });
                view.requestFocusNodeHref(reply.obtainMessage());
                return true;
            }
        });
    }

    private void showLinkMenu(String url) {
        closeLinkMenu();
        closeHistoryPanel();
        closeFind();
        controls.browserInputInvalidated(this);
        linkMenu = new LinearLayout(this);
        linkMenu.setBackgroundColor(0x99000000);
        linkMenu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { closeLinkMenu(); }
        });
        for (int eye = 0; eye < toolbars.size(); eye++) {
            boolean interactive = eye == 0;
            FrameLayout pane = new FrameLayout(this);
            if (!interactive) pane.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            linkMenu.addView(pane, new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(12), dp(12), dp(12), dp(12));
            card.setBackground(toolbarSurface(0xff17283e, 0xff49617b));
            card.setClickable(true);
            FrameLayout.LayoutParams box = new FrameLayout.LayoutParams(dp(400), -2,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            box.topMargin = dp(24);
            pane.addView(card, box);

            TextView target = new TextView(this);
            target.setText(url);
            target.setTextColor(0xfff1f7ff);
            target.setPadding(dp(6), dp(4), dp(6), dp(10));
            target.setMaxLines(2);
            target.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(target, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout actions = new LinearLayout(this);
            card.addView(actions, new LinearLayout.LayoutParams(-1, dp(44)));
            addButton(actions, "在当前页打开", "在当前页打开", interactive, new Runnable() {
                @Override public void run() { openAddress(url); }
            }, dp(120));
            Button inTab = addButton(actions, "在新标签打开", "在新标签打开", interactive, new Runnable() {
                @Override public void run() { openNewTab(url); }
            }, dp(120));
            inTab.setEnabled(tabs.size() < TAB_LIMIT);
            inTab.setAlpha(tabs.size() < TAB_LIMIT ? 1f : 0.45f);
            addButton(actions, "取消", "取消打开链接", interactive, new Runnable() {
                @Override public void run() { closeLinkMenu(); }
            }, dp(72));
        }
        contents.addView(linkMenu, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeLinkMenu() {
        if (linkMenu == null) return;
        contents.removeView(linkMenu);
        linkMenu = null;
    }

    void findWebTextField(float x, float y, java.util.function.Consumer<WebTextField> result) {
        WebView view = tab == null ? null : tab.active;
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
                if (tab == null || view != tab.active || !TextUtils.equals(url, view.getUrl())) return;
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
            return tab != null && tab.active == view && resumed
                    && TextUtils.equals(url, view.getUrl()) && !isFinishing();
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
        BrowserTab owner = tab;
        if (owner == null || !resumed || owner.mirror == null || owner.active != owner.external || isFinishing()) return;
        int width = owner.external.getWidth();
        int height = owner.external.getHeight();
        if (owner.copying || width == 0 || height == 0) {
            ui.postDelayed(copyRightEye, 50);
            return;
        }
        if (owner.nextCopy == null || owner.nextCopy.getWidth() != width || owner.nextCopy.getHeight() != height) {
            owner.nextCopy = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        Bitmap target = owner.nextCopy;
        int[] position = new int[2];
        owner.external.getLocationInWindow(position);
        Rect rect = new Rect(position[0], position[1], position[0] + width, position[1] + height);
        owner.copying = true;
        try {
            PixelCopy.request(getWindow(), rect, target, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int result) {
                    owner.copying = false;
                    if (tab != owner || owner.destroyed) return;
                    if (result == PixelCopy.SUCCESS && owner.active == owner.external && resumed && !isFinishing()) {
                        owner.nextCopy = owner.visibleCopy;
                        owner.visibleCopy = target;
                        owner.mirror.setImageBitmap(target);
                    }
                    ui.removeCallbacks(copyRightEye);
                    if (resumed) ui.postDelayed(copyRightEye, 50);
                }
            }, ui);
        } catch (IllegalArgumentException ignored) {
            owner.copying = false;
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
        if (tab == null) {
            super.onBackPressed();
            return;
        }
        if (linkMenu != null) {
            closeLinkMenu();
            return;
        }
        if (findView != null) {
            closeFind();
            return;
        }
        if (historyPanel != null) {
            closeHistoryPanel();
            return;
        }
        if (tab.active == tab.external) {
            backOrDesk();
            return;
        }
        if (tab == null) return;
        BrowserTab owner = tab;
        owner.web.evaluateJavascript("Boolean(window.xrDeskEndSession?.())", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String handled) {
                if (tab != owner || isFinishing() || isDestroyed() || "true".equals(handled)) return;
                backOrDesk();
            }
        });
    }

    private void backOrDesk() {
        if (tab.historyIndex > 0) navigateHistory(-1);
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
        if (tab != null && tab.active != null) {
            if (tab.active == tab.web) tab.web.evaluateJavascript("window.xrDeskEndSession?.()", null);
            tab.active.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tab == null) return;
        if (getDisplay() == null || getDisplay().getDisplayId() == android.view.Display.DEFAULT_DISPLAY) {
            finishAndRemoveTask();
            return;
        }
        resumed = true;
        tab.active.onResume();
        ui.post(copyRightEye);
    }

    @Override
    protected void onDestroy() {
        exitExternalImmersive();
        closeFind();
        ui.removeCallbacks(copyRightEye);
        for (BrowserTab item : tabs) destroyTab(item);
        tabs.clear();
        tab = null;
        if (contents != null) setContentView(new FrameLayout(this));
        if (controls != null) controls.browserDestroyed(this);
        super.onDestroy();
    }
}
