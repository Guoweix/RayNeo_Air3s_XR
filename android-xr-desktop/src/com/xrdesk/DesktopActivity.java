package com.xrdesk;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

public final class DesktopActivity extends Activity {
    private static final int BACKGROUND = Color.rgb(13, 19, 27);
    private static final int PANEL = Color.rgb(23, 32, 44);
    private static final int CARD = Color.rgb(33, 45, 59);
    private static final int TEXT = Color.rgb(237, 243, 249);
    private static final int MUTED = Color.rgb(166, 184, 202);
    private static final int CARD_WIDTH = 180;
    private static final int CARD_GAP = 10;
    private static final int PREVIEW_WIDTH = 156;
    private static final int PREVIEW_HEIGHT = 88;
    private static final int CARD_LABEL_HEIGHT = 23;
    private static final int ACCENT = Color.rgb(113, 211, 200);

    private static final class AppEntry {
        final String pkg;
        final String label;
        final Drawable icon;

        AppEntry(String pkg, String label, Drawable icon) {
            this.pkg = pkg;
            this.label = label;
            this.icon = icon;
        }

        AppEntry(ResolveInfo info, PackageManager pm) {
            pkg = info.activityInfo.packageName;
            label = info.loadLabel(pm).toString();
            icon = info.loadIcon(pm);
        }
    }

    private final ArrayList<AppEntry> apps = new ArrayList<>();
    private final HashMap<WorkspaceSession.Workspace, ImageView> previews = new HashMap<>();
    private final Rect bounds = new Rect();
    private WorkspaceSession session;
    private TextView position;
    private TextView notice;
    private HorizontalScrollView deck;
    private LinearLayout cards;
    private View drawerContent;
    private FrameLayout grid;
    private LinearLayout currentPage;
    private LinearLayout adjacentPage;
    private int adjacentIndex = -1;
    private ValueAnimator pageAnimation;
    private LinearLayout pagination;
    private int columns = 1;
    private int rows = 1;
    private View draggedCard;
    private float dragRawX;
    private boolean loading;

    private final Runnable edgeScroll = new Runnable() {
        @Override
        public void run() {
            if (draggedCard == null) return;
            deck.getGlobalVisibleRect(bounds);
            int delta = 0;
            if (dragRawX < bounds.left + dp(42)) delta = -dp(12);
            if (dragRawX > bounds.right - dp(42)) delta = dp(12);
            int before = deck.getScrollX();
            deck.scrollBy(delta, 0);
            draggedCard.setTranslationX(draggedCard.getTranslationX() + deck.getScrollX() - before);
            deck.postDelayed(this, 24);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = WorkspaceSession.get(this);
        buildDrawer();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (getDisplay() == null || !session.hasDisplay(getDisplay().getDisplayId())) {
            finishAndRemoveTask();
            return;
        }
        getWindow().getInsetsController().hide(android.view.WindowInsets.Type.statusBars());
        if (!session.drawerResumed(this)) {
            drawerContent.setTranslationY(drawerContent.getResources().getDisplayMetrics().heightPixels);
            drawerContent.animate().translationY(0).setDuration(230)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
        loadApps();
    }

    @Override
    protected void onPause() {
        clearDrag();
        drawerContent.animate().cancel();
        drawerContent.setTranslationY(0);
        resetPageMotion();
        session.drawerPaused(this);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        session.dismissDrawer();
    }

    private void buildDrawer() {
        getWindow().setNavigationBarColor(BACKGROUND);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BACKGROUND);
        drawerContent = root;
        getWindow().setBackgroundDrawable(new ColorDrawable(BACKGROUND));
        root.setPadding(dp(22), 0, dp(22), dp(8));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("工作区", 16, TEXT);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        position = text("", 13, MUTED);
        header.addView(position, new LinearLayout.LayoutParams(-2, -1));
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(36)));

        deck = new HorizontalScrollView(this);
        deck.setFillViewport(true);
        deck.setHorizontalScrollBarEnabled(false);
        deck.setBackground(surface(PANEL, 12, 0));
        cards = new LinearLayout(this);
        cards.setGravity(Gravity.CENTER_VERTICAL);
        cards.setPadding(dp(12), dp(8), dp(12), dp(8));
        deck.addView(cards, new HorizontalScrollView.LayoutParams(-2, -1));
        root.addView(deck, new LinearLayout.LayoutParams(-1, 0, 0.36f));

        LinearLayout appHeader = new LinearLayout(this);
        appHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView appTitle = text("应用", 15, TEXT);
        appTitle.setTypeface(null, Typeface.BOLD);
        appHeader.addView(appTitle, new LinearLayout.LayoutParams(0, -1, 1));
        notice = text("", 13, ACCENT);
        notice.setEllipsize(TextUtils.TruncateAt.END);
        appHeader.addView(notice, new LinearLayout.LayoutParams(-2, -1));
        root.addView(appHeader, new LinearLayout.LayoutParams(-1, dp(34)));

        grid = new FrameLayout(this);
        grid.setBackground(surface(PANEL, 12, 0));
        grid.setPadding(dp(8), dp(4), dp(8), dp(4));
        grid.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View view, int l, int t, int r, int b,
                                       int oldL, int oldT, int oldR, int oldB) {
                int nextColumns = Math.min(10, Math.max(1, (r - l - dp(16)) / dp(128)));
                int nextRows = Math.min(4, Math.max(1, (b - t - dp(8)) / dp(120)));
                if (r - l == oldR - oldL && b - t == oldB - oldT) return;
                int first = session.page() * columns * rows;
                columns = nextColumns;
                rows = nextRows;
                session.setPage(first / (columns * rows));
                grid.post(new Runnable() {
                    @Override
                    public void run() {
                        renderApps();
                    }
                });
            }
        });
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 0.64f));

        pagination = new LinearLayout(this);
        pagination.setGravity(Gravity.CENTER);
        root.addView(pagination, new LinearLayout.LayoutParams(-1, dp(38)));
        setContentView(root);
    }

    private void loadApps() {
        if (loading) return;
        loading = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                PackageManager pm = getPackageManager();
                Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> available = pm.queryIntentActivities(main, 0);
                Collator collator = Collator.getInstance();
                HashSet<String> seen = new HashSet<>();
                ArrayList<AppEntry> entries = new ArrayList<>();
                for (ResolveInfo info : available) {
                    if (info.activityInfo == null || getPackageName().equals(info.activityInfo.packageName)
                            || !seen.add(info.activityInfo.packageName)) continue;
                    entries.add(new AppEntry(info, pm));
                }
                entries.sort(new java.util.Comparator<AppEntry>() {
                    @Override
                    public int compare(AppEntry a, AppEntry b) {
                        int byName = collator.compare(a.label, b.label);
                        return byName == 0 ? a.pkg.compareTo(b.pkg) : byName;
                    }
                });
                entries.add(0, new AppEntry(getPackageName(), BrowserActivity.LABEL,
                        getDrawable(android.R.drawable.ic_menu_compass)));
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        loading = false;
                        if (isDestroyed()) return;
                        apps.clear();
                        apps.addAll(entries);
                        renderWorkspaces();
                        renderApps();
                    }
                });
            }
        }, "xrdesk-apps").start();
    }

    void renderWorkspaces() {
        clearDrag();
        ArrayList<WorkspaceSession.Workspace> workspaces = session.snapshot();
        WorkspaceSession.Workspace current = session.current();
        int index = workspaces.indexOf(current);
        position.setText(index < 0 ? workspaces.size() + " 个" : (index + 1) + " / " + workspaces.size());
        notice.setText(session.note());

        int scroll = deck.getScrollX();
        cards.removeAllViews();
        previews.clear();
        if (workspaces.isEmpty()) {
            TextView empty = text("从下方打开应用", 15, MUTED);
            empty.setGravity(Gravity.CENTER);
            cards.addView(empty, new LinearLayout.LayoutParams(-1, -1));
        } else {
            for (WorkspaceSession.Workspace workspace : workspaces) {
                AppEntry app = findApp(workspace.pkg);
                FrameLayout card = workspaceCard(workspace, app, workspace == current);
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(CARD_WIDTH), -1);
                size.setMarginEnd(dp(CARD_GAP));
                cards.addView(card, size);
            }
        }
        deck.post(new Runnable() {
            @Override
            public void run() {
                deck.scrollTo(scroll, 0);
            }
        });
    }

    void afterDrawerLayout(Runnable action) {
        drawerContent.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                drawerContent.getViewTreeObserver().removeOnPreDrawListener(this);
                action.run();
                return true;
            }
        });
    }

    Rect thumbnailBounds(WorkspaceSession.Workspace workspace) {
        ImageView preview = previews.get(workspace);
        if (preview == null || !preview.isLaidOut()) return null;
        int[] location = new int[2];
        preview.getLocationOnScreen(location);
        Rect viewport = new Rect();
        if (!deck.getGlobalVisibleRect(viewport)) return null;
        if (location[0] < viewport.left) {
            deck.scrollBy(location[0] - viewport.left - dp(8), 0);
        } else if (location[0] + preview.getWidth() > viewport.right) {
            deck.scrollBy(location[0] + preview.getWidth() - viewport.right + dp(8), 0);
        }
        preview.getLocationOnScreen(location);
        return new Rect(location[0], location[1],
                location[0] + preview.getWidth(), location[1] + preview.getHeight());
    }

    Rect nextThumbnailBounds(int index) {
        int[] location = new int[2];
        deck.getLocationOnScreen(location);
        int width = dp(PREVIEW_WIDTH);
        int height = dp(PREVIEW_HEIGHT);
        int x = dp(12) + index * (dp(CARD_WIDTH) + dp(CARD_GAP))
                + (dp(CARD_WIDTH) - width) / 2 - deck.getScrollX();
        x = Math.max(dp(8), Math.min(x, deck.getWidth() - width - dp(8)));
        int y = (deck.getHeight() - height - dp(CARD_LABEL_HEIGHT)) / 2;
        return new Rect(location[0] + x, location[1] + y,
                location[0] + x + width, location[1] + y + height);
    }

    void copyDrawer(Consumer<Bitmap> result) {
        int width = drawerContent.getWidth();
        int height = drawerContent.getHeight();
        if (width <= 0 || height <= 0) {
            result.accept(null);
            return;
        }
        int[] location = new int[2];
        drawerContent.getLocationInWindow(location);
        Rect area = new Rect(location[0], location[1], location[0] + width, location[1] + height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request(getWindow(), area, bitmap, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int status) {
                    result.accept(status == PixelCopy.SUCCESS ? bitmap : null);
                }
            }, drawerContent.getHandler());
        } catch (IllegalArgumentException | IllegalStateException e) {
            result.accept(null);
        }
    }

    private AppEntry findApp(String pkg) {
        for (AppEntry app : apps) {
            if (app.pkg.equals(pkg)) return app;
        }
        return null;
    }

    private FrameLayout workspaceCard(final WorkspaceSession.Workspace workspace, AppEntry app,
                                      boolean current) {
        FrameLayout card = new FrameLayout(this);
        card.setBackground(surface(CARD, 10, current ? ACCENT : 0));
        String label = app == null ? workspace.pkg : app.label;
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        ImageView preview = new ImageView(this);
        preview.setBackground(surface(BACKGROUND, 6, 0));
        preview.setClipToOutline(true);
        preview.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        if (workspace.thumbnail != null) {
            preview.setScaleType(ImageView.ScaleType.FIT_XY);
            preview.setImageBitmap(workspace.thumbnail);
        } else if (app != null) {
            preview.setImageDrawable(app.icon);
        }
        body.addView(preview, new LinearLayout.LayoutParams(dp(PREVIEW_WIDTH), dp(PREVIEW_HEIGHT)));
        previews.put(workspace, preview);
        TextView name = text(label, 13, TEXT);
        name.setGravity(Gravity.CENTER);
        name.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(name, new LinearLayout.LayoutParams(dp(PREVIEW_WIDTH), dp(CARD_LABEL_HEIGHT)));
        card.addView(body, new FrameLayout.LayoutParams(-1, -1));
        body.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                session.activate(workspace);
            }
        });
        body.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private int initialScroll;
            private final int slop = ViewConfiguration.get(DesktopActivity.this).getScaledTouchSlop();

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        initialScroll = deck.getScrollX();
                        deck.requestDisallowInterceptTouchEvent(true);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        dragRawX = event.getRawX();
                        if (draggedCard == null
                                && Math.hypot(dragRawX - downX, event.getRawY() - downY) > slop) {
                            draggedCard = card;
                            card.setTranslationZ(dp(8));
                            card.setAlpha(0.88f);
                            deck.post(edgeScroll);
                        }
                        if (draggedCard == card) {
                            card.setTranslationX(dragRawX - downX + deck.getScrollX() - initialScroll);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        boolean dragging = draggedCard == card;
                        clearDrag();
                        deck.requestDisallowInterceptTouchEvent(false);
                        if (!dragging) view.performClick();
                        else {
                            deck.getGlobalVisibleRect(bounds);
                            if (bounds.contains((int) event.getRawX(), (int) event.getRawY())) {
                                int x = (int) event.getRawX() - bounds.left + deck.getScrollX();
                                session.reorder(workspace, dropIndex(x));
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        clearDrag();
                        deck.requestDisallowInterceptTouchEvent(false);
                        return true;
                    default:
                        return true;
                }
            }
        });

        TextView close = text("×", 24, TEXT);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭 " + label);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                session.close(workspace);
            }
        });
        card.addView(close, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.END));
        return card;
    }

    private int dropIndex(int x) {
        for (int i = 0; i < cards.getChildCount(); i++) {
            if (x < cards.getChildAt(i).getRight()) return i;
        }
        return cards.getChildCount() - 1;
    }

    private void clearDrag() {
        deck.removeCallbacks(edgeScroll);
        if (draggedCard == null) return;
        draggedCard.setTranslationZ(0);
        draggedCard.setTranslationX(0);
        draggedCard.setAlpha(1);
        draggedCard = null;
    }

    boolean dragAppPage(float x, float y, float progress) {
        if (currentPage == null || !grid.getGlobalVisibleRect(bounds)
                || !bounds.contains((int) x, (int) y)) return false;
        if (pageAnimation != null) resetPageMotion();
        int target = session.page() + (progress < 0 ? 1 : -1);
        showAdjacentPage(target);
        float width = pageWidth();
        float offset = Math.max(-1f, Math.min(1f, progress)) * width;
        if (adjacentPage == null) offset = Math.max(-0.12f * width, Math.min(0.12f * width, offset * 0.3f));
        positionPages(offset);
        return true;
    }

    void finishHorizontalGesture(float x, float y, int direction, boolean draggingPage) {
        if (draggingPage) {
            boolean advance = direction != 0 && adjacentPage != null
                    && adjacentIndex == session.page() + direction
                    && Math.abs(currentPage.getTranslationX()) >= pageWidth() * 0.14f;
            settlePage(advance ? adjacentIndex : session.page());
        } else if (direction != 0 && deck.getGlobalVisibleRect(bounds)
                && bounds.contains((int) x, (int) y)) {
            deck.smoothScrollBy(direction * dp(170), 0);
        }
    }

    private int pageWidth() {
        return grid.getWidth() - grid.getPaddingLeft() - grid.getPaddingRight();
    }

    private int pageCount() {
        int capacity = columns * rows;
        return Math.max(1, (apps.size() + capacity - 1) / capacity);
    }

    private void selectPage(int page) {
        if (currentPage == null || page < 0 || page >= pageCount() || page == session.page()) return;
        resetPageMotion();
        showAdjacentPage(page);
        positionPages(0);
        settlePage(page);
    }

    private void showAdjacentPage(int page) {
        if (adjacentIndex == page) return;
        if (adjacentPage != null) grid.removeView(adjacentPage);
        adjacentPage = null;
        adjacentIndex = -1;
        if (page < 0 || page >= pageCount()) return;
        adjacentIndex = page;
        adjacentPage = createPage(page);
        adjacentPage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        grid.addView(adjacentPage, new FrameLayout.LayoutParams(-1, -1));
    }

    private void positionPages(float offset) {
        currentPage.setTranslationX(offset);
        if (adjacentPage != null) {
            adjacentPage.setTranslationX(offset + Math.signum(adjacentIndex - session.page()) * pageWidth());
        }
    }

    private void settlePage(int selected) {
        if (currentPage == null) return;
        float end = Math.signum(session.page() - selected) * pageWidth();
        pageAnimation = ValueAnimator.ofFloat(currentPage.getTranslationX(), end);
        pageAnimation.setDuration(210);
        pageAnimation.setInterpolator(new DecelerateInterpolator());
        pageAnimation.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                positionPages((float) animation.getAnimatedValue());
            }
        });
        pageAnimation.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (pageAnimation != animation) return;
                pageAnimation = null;
                if (selected != session.page()) {
                    grid.removeView(currentPage);
                    currentPage = adjacentPage;
                    currentPage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                    adjacentPage = null;
                    session.setPage(selected);
                    renderPagination();
                }
                resetPageMotion();
            }
        });
        pageAnimation.start();
    }

    private void resetPageMotion() {
        if (pageAnimation != null) {
            ValueAnimator animation = pageAnimation;
            pageAnimation = null;
            animation.cancel();
        }
        if (adjacentPage != null) grid.removeView(adjacentPage);
        adjacentPage = null;
        adjacentIndex = -1;
        if (currentPage != null) currentPage.setTranslationX(0);
    }

    private void renderApps() {
        if (pageWidth() <= 0 || grid.getHeight() <= dp(8)) return;
        resetPageMotion();
        session.setPage(Math.min(session.page(), pageCount() - 1));
        grid.removeAllViews();
        currentPage = createPage(session.page());
        grid.addView(currentPage, new FrameLayout.LayoutParams(-1, -1));
        renderPagination();
    }

    private LinearLayout createPage(int page) {
        int start = page * columns * rows;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        for (int row = 0; row < rows; row++) {
            LinearLayout line = new LinearLayout(this);
            content.addView(line, new LinearLayout.LayoutParams(
                    Math.min(pageWidth(), dp(144) * columns),
                    Math.min(dp(156), (grid.getHeight() - grid.getPaddingTop() - grid.getPaddingBottom()) / rows)));
            for (int col = 0; col < columns; col++) {
                int index = start + row * columns + col;
                if (index >= apps.size()) {
                    line.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 1));
                    continue;
                }
                AppEntry app = apps.get(index);
                LinearLayout cell = appCell(app.label, app.icon, dp(66));
                cell.setFocusable(true);
                cell.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        session.launch(app.pkg);
                    }
                });
                line.addView(cell, new LinearLayout.LayoutParams(0, -1, 1));
            }
        }

        return content;
    }

    private void renderPagination() {
        int pageCount = pageCount();
        pagination.removeAllViews();
        if (pageCount > 1) {
            addPageButton("‹", session.page() - 1, "上一页");
            TextView indicator = text((session.page() + 1) + " / " + pageCount, 13, MUTED);
            indicator.setGravity(Gravity.CENTER);
            pagination.addView(indicator, new LinearLayout.LayoutParams(dp(70), -1));
            addPageButton("›", session.page() + 1, "下一页");
        }
    }

    private void addPageButton(String symbol, int page, String description) {
        TextView button = text(symbol, 22, TEXT);
        button.setGravity(Gravity.CENTER);
        button.setContentDescription(description);
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                selectPage(page);
            }
        });
        pagination.addView(button, new LinearLayout.LayoutParams(dp(48), -1));
    }

    private LinearLayout appCell(String label, Drawable icon, int iconSize) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(4), dp(3), dp(4), dp(3));
        ImageView image = new ImageView(this);
        image.setImageDrawable(icon);
        cell.addView(image, new LinearLayout.LayoutParams(iconSize, iconSize));
        TextView name = text(label, 13, TEXT);
        name.setGravity(Gravity.CENTER);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams textSize = new LinearLayout.LayoutParams(-1, -2);
        textSize.topMargin = dp(4);
        cell.addView(name, textSize);
        return cell;
    }

    private TextView text(String label, int size, int color) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setSingleLine(true);
        return view;
    }

    private GradientDrawable surface(int color, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(dp(2), stroke);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
