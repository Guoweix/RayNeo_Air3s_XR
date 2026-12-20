package com.xrdesk;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Shared, main-thread state for the phone touchpad and the external desktop. */
final class WorkspaceSession {
    private static final long TRANSITION_TIMEOUT = 5000;
    private static final ComponentName MIUI_START_CONFIRMATION = new ComponentName(
            "com.miui.securitycenter", "com.miui.wakepath.ui.ConfirmStartActivity");
    private static final String ANDROID_PERMISSION_CONFIRMATION =
            "com.android.permissioncontroller.permission.ui.GrantPermissionsActivity";
    private static WorkspaceSession instance;

    static WorkspaceSession get(Context context) {
        if (instance == null) instance = new WorkspaceSession(context.getApplicationContext());
        return instance;
    }

    static final class Workspace {
        final String pkg;
        final ComponentName entry;
        final Intent launchIntent;
        boolean independent;
        IBinder launchCookie;
        boolean deskCreated;
        boolean removableTask() { return !independent || deskCreated; }
        String browserSession;
        int tabCount;
        ComponentName taskBase, taskTop;
        int verifiedDisplay = Display.INVALID_DISPLAY;
        long lastActivation;
        boolean browser() { return browserSession != null; }
        final Uri identity;
        WeakReference<WorkspaceHostActivity> host = new WeakReference<>(null);
        int taskId = -1;
        Bitmap thumbnail;
        Rect cardBounds;

        Workspace(Intent intent, boolean independent) {
            launchIntent = new Intent(intent);
            entry = intent.getComponent();
            this.pkg = entry.getPackageName();
            this.independent = independent;
            identity = new Uri.Builder().scheme("xrdesk").authority("workspace")
                    .appendPath(pkg).appendPath(UUID.randomUUID().toString()).build();
        }
    }

    private static final class OwnedTask {
        final ActivityManager.AppTask task;
        final ActivityManager.RecentTaskInfo info;

        OwnedTask(ActivityManager.AppTask task, ActivityManager.RecentTaskInfo info) {
            this.task = task;
            this.info = info;
        }
    }

    private static final class WorkspaceDrag {
        final WorkspaceMotion overlay;
        final Workspace source;
        Workspace destination;
        Drawable destinationIcon;
        Bitmap drawerFrame;
        Rect card;
        int direction;
        float progress;
        boolean covered;
        boolean released;
        boolean commit;
        boolean animationDone;
        boolean foregroundReady;

        WorkspaceDrag(WorkspaceMotion overlay, Workspace source) {
            this.overlay = overlay;
            this.source = source;
        }
    }

    private final Context context;
    private final ActivityManager tasks;
    private final DisplayManager displays;
    private final PackageManager packages;
    private final ComponentName hostComponent;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayList<Workspace> order = new ArrayList<>();
    private int displayId = Display.INVALID_DISPLAY;
    private DesktopActivity drawer;
    private Workspace current;
    private Workspace transition;
    private int lookupGeneration;
    private final Set<Integer> hiddenTasks = new HashSet<>();
    private int snapshotGeneration;
    private long activationOrder;
    private WorkspaceMotion motion;
    private WorkspaceDrag drag;
    private Bitmap lastDrawerFrame;
    private Rect expandFrom;
    private long taskRaisedAt;
    private boolean launchInProgress;
    private Intent pendingEntry;
    MainActivity controls;

    private String note = "";
    private int page;

    private WorkspaceSession(Context context) {
        this.context = context;
        tasks = context.getSystemService(ActivityManager.class);
        displays = context.getSystemService(DisplayManager.class);
        packages = context.getPackageManager();
        hostComponent = new ComponentName(context, WorkspaceHostActivity.class);
    }

    static void browserChanged(boolean active) {
        if (instance != null) instance.syncBrowser(active);
    }

    private android.content.SharedPreferences browserState() {
        return context.getSharedPreferences("xrWorkspace", 0);
    }

    private void syncBrowser(boolean active) {
        android.content.SharedPreferences state = browserState();
        String session = state.getString("session", null);
        if (session == null || state.getBoolean("hidden", false)) return;
        Intent entry = new Intent(RuntimeClient.ENTRY_ACTION).setPackage(RuntimeClient.BROWSER);
        ComponentName component = entry.resolveActivity(packages);
        if (component == null || packages.checkSignatures(context.getPackageName(), RuntimeClient.BROWSER)
                != PackageManager.SIGNATURE_MATCH) return;
        Workspace card = null;
        for (Workspace item : order) if (item.browser()) card = item;
        if (card == null) {
            card = new Workspace(entry.setComponent(component), true);
            order.add(Math.min(order.size(), state.getInt("position", order.size())), card);
        }
        if (!session.equals(card.browserSession)) card.thumbnail = null;
        card.browserSession = session;
        card.tabCount = state.getInt("tabs", 1);
        if (active) current = card;
        redraw();
    }

    private void syncTasks() {
        int target = displayId;
        int generation = ++snapshotGeneration;
        IDisplayAssistant assistant = BackInputBridge.displayAssistant();
        if (assistant == null || !hasDisplay(target)) return;
        long deadline = SystemClock.uptimeMillis() + TRANSITION_TIMEOUT;
        new Thread(() -> {
            try {
                Bundle result = assistant.workspaceTasks(target);
                if (result == null) return;
                ArrayList<Bundle> rows = result.getParcelableArrayList("tasks");
                if (rows == null) return;
                ui.post(() -> {
                    if (snapshotGeneration != generation || !hasDisplay(target)
                            || transition != null || SystemClock.uptimeMillis() > deadline) return;
                    mergeTasks(rows);
                });
            } catch (android.os.RemoteException | RuntimeException unavailable) {
                Log.w(XrInputService.TAG, "Workspace snapshot unavailable", unavailable);
            }
        }, "xr-workspaces").start();
    }

    private void mergeTasks(ArrayList<Bundle> rows) {
        Set<Integer> present = new HashSet<>();
        ComponentName home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .resolveActivity(packages);
        String ime = android.provider.Settings.Secure.getString(context.getContentResolver(),
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
        ComponentName keyboard = ime == null ? null : ComponentName.unflattenFromString(ime);
        Workspace front = null;
        boolean changed = false;
        for (Bundle row : rows) {
            int id = row.getInt("id");
            if (!present.add(id) || hiddenTasks.contains(id)) continue;
            ComponentName base = ComponentName.unflattenFromString(row.getString("base"));
            ComponentName top = ComponentName.unflattenFromString(row.getString("top"));
            if (base == null || top == null) continue;
            Workspace card = null;
            for (Workspace item : order) if (item.taskId == id) card = item;
            if (card == null && row.getBinder("cookie") != null) {
                for (Workspace item : order) {
                    if (item.taskId < 0 && item.launchCookie == row.getBinder("cookie")) {
                        card = item;
                        card.taskId = id;
                        break;
                    }
                }
            }
            if (card == null) {
                String pkg = base.getPackageName();
                if (RuntimeClient.DESK.equals(pkg) || RuntimeClient.BROWSER.equals(pkg)
                        || "android".equals(pkg) || "com.android.systemui".equals(pkg)
                        || (home != null && home.getPackageName().equals(pkg))
                        || (keyboard != null && keyboard.getPackageName().equals(pkg))
                        || pkg.endsWith(".permissioncontroller")
                        || MIUI_START_CONFIRMATION.equals(base)) continue;
                Intent launcher = packages.getLaunchIntentForPackage(pkg);
                if (launcher == null) continue;
                if (packages.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), 0).stream()
                        .anyMatch(info -> info.activityInfo.name.equals(base.getClassName()))) {
                    launcher.setComponent(base);
                }
                for (Workspace item : order) {
                    if (item.taskId < 0 && !item.browser() && item.entry.equals(launcher.getComponent())
                            && (item.launchCookie == null || rows.stream().noneMatch(candidate ->
                                    candidate.getBinder("cookie") == item.launchCookie))) {
                        card = item;
                        break;
                    }
                }
                if (card == null) {
                    card = new Workspace(launcher, true);
                    order.add(card);
                    changed = true;
                }
                card.taskId = id;
            }
            boolean created = card.launchCookie != null && card.launchCookie == row.getBinder("cookie")
                    && card.entry.equals(base) && card.pkg.equals(top.getPackageName());
            if (created != card.deskCreated) {
                card.deskCreated = created;
                changed = true;
            }
            card.verifiedDisplay = displayId;
            card.taskBase = base;
            card.taskTop = top;
            if (front == null) front = card;
        }
        hiddenTasks.retainAll(present);
        for (Workspace item : new ArrayList<>(order)) {
            if (!present.contains(item.taskId)) item.verifiedDisplay = Display.INVALID_DISPLAY;
            if (item.independent && !item.browser() && item.taskId >= 0
                    && !present.contains(item.taskId)) {
                removeFromOrder(item);
                changed = true;
            }
        }
        if (front != null && (current == null || !current.browser()) && current != front) {
            current = front;
            front.lastActivation = ++activationOrder;
            changed = true;
        }
        if (changed) {
            Log.i(XrInputService.TAG, "Synced workspace display=" + displayId + " cards=" + order.size());
            redraw();
        }
    }

    void attachDisplay(int id) {
        if (displayId != id) {
            stop();
            displayId = id;
            syncBrowser(false);
        }
        reconcile();
    }

    void stop() {
        clearConfirmation();
        snapshotGeneration++;
        hiddenTasks.clear();
        for (Workspace card : order) {
            card.verifiedDisplay = Display.INVALID_DISPLAY;
            card.launchCookie = null;
            card.deskCreated = false;
        }
        lookupGeneration++;
        clearMotionAndPreviews();
        transition = null;
        pendingEntry = null;
        displayId = Display.INVALID_DISPLAY;
        if (drawer != null) drawer.finishAndRemoveTask();
        drawer = null;
        note = "";
    }

    void clearMotionAndPreviews() {
        finishMotion(motion);
        lastDrawerFrame = null;
        for (Workspace workspace : order) {
            workspace.thumbnail = null;
            workspace.cardBounds = null;
        }
        redraw();
    }

    boolean hasDisplay(int id) {
        if (id <= Display.DEFAULT_DISPLAY || id != displayId) return false;
        Display display = displays.getDisplay(id);
        return display != null && display.isValid();
    }

    boolean isDrawerVisible() {
        return drawer != null;
    }

    boolean isTransitioning() {
        return transition != null || motion != null;
    }

    static boolean isLaunchConfirmation(ComponentName top) {
        if (top == null) return false;
        String pkg = top.getPackageName();
        return MIUI_START_CONFIRMATION.equals(top)
                || (ANDROID_PERMISSION_CONFIRMATION.equals(top.getClassName())
                && ("com.android.permissioncontroller".equals(pkg)
                || "com.google.android.permissioncontroller".equals(pkg)));
    }

    private int checkedWindow = -1;
    private int confirmationWindow = -1;
    private String confirmationPackage;

    boolean waitingForConfirmation() {
        return transition != null && confirmationWindow >= 0;
    }

    boolean tapLaunchConfirmation(int targetDisplay, float x, float y) {
        XrInputService service = XrInputService.get();
        return waitingForConfirmation() && hasDisplay(targetDisplay) && service != null
                && service.tapForegroundConfirmation(targetDisplay, confirmationWindow, confirmationPackage, x, y);
    }

    private void clearConfirmation() {
        checkedWindow = -1;
        confirmationWindow = -1;
        confirmationPackage = null;
    }

    private void showConfirmation(int window, String pkg) {
        if (confirmationWindow == window) return;
        confirmationWindow = window;
        confirmationPackage = pkg;
        finishMotion(motion);
        if (controls != null) controls.freezeCompositedDesk(false);
        Log.i(XrInputService.TAG, "Launch confirmation visible display=" + displayId
                + " window=" + window + " package=" + pkg);
    }

    // Reused HyperOS dialogs can resume without a new accessibility activity event.
    // Check the actual component once per candidate window, never just its package.
    private void verifyPromptTask(Workspace workspace, XrInputService service, String front) {
        if (!MIUI_START_CONFIRMATION.getPackageName().equals(front)
                && !"com.android.permissioncontroller".equals(front)
                && !"com.google.android.permissioncontroller".equals(front)) return;
        IDisplayAssistant assistant = BackInputBridge.displayAssistant();
        if (assistant == null) return;
        int target = displayId;
        int window = service.frontWindowId(target);
        if (window < 0 || checkedWindow == window) return;
        checkedWindow = window;
        new Thread(() -> {
            try {
                Bundle result = assistant.workspaceTasks(target);
                ArrayList<Bundle> rows = result == null ? null : result.getParcelableArrayList("tasks");
                if (rows == null || rows.isEmpty()) return;
                ComponentName top = ComponentName.unflattenFromString(rows.get(0).getString("top"));
                if (!isLaunchConfirmation(top) || !front.equals(top.getPackageName())) return;
                ui.post(() -> {
                    if (transition == workspace && hasDisplay(target) && service == XrInputService.get()
                            && service.isForegroundWindow(target, window)
                            && front.equals(service.frontApplicationPackage(target))) {
                        showConfirmation(window, front);
                    }
                });
            } catch (android.os.RemoteException | RuntimeException unavailable) {
                Log.w(XrInputService.TAG, "Cannot inspect system prompt", unavailable);
            }
        }, "xr-confirmation").start();
    }

    ArrayList<Workspace> snapshot() {
        return new ArrayList<>(order);
    }

    Workspace current() {
        return current;
    }

    String note() {
        return note;
    }

    int page() {
        return page;
    }

    void setPage(int page) {
        this.page = page;
    }

    boolean drawerResumed(DesktopActivity activity) {
        drawer = activity;
        reconcile();
        syncTasks();
        redraw();
        if (controls != null) controls.showCompositedDesk(activity);
        WorkspaceMotion overlay = motion;
        Workspace workspace = current;
        if (overlay == null || overlay.mode != WorkspaceMotion.Mode.SHRINK) return false;
        activity.afterDrawerLayout(new Runnable() {
            @Override
            public void run() {
                if (motion != overlay || drawer != activity) return;
                Rect card = activity.thumbnailBounds(workspace);
                if (card != null && workspace != null) workspace.cardBounds = card;
                if (drag != null && drag.overlay == overlay) {
                    WorkspaceDrag active = drag;
                    if (card != null) overlay.setCard(card);
                    active.foregroundReady = true;
                    endCommittedDrag(active);
                } else if (card == null) {
                    finishMotion(overlay);
                } else {
                    playMotion(overlay, null, card);
                }
            }
        });
        return true;
    }

    void drawerPaused(DesktopActivity activity) {
        if (drawer == activity) drawer = null;
    }

    void openDrawer() {
        if (!hasDisplay(displayId) || isTransitioning()) return;
        reconcile();
        if (drawer != null) {
            syncTasks();
            redraw();
            if (controls != null) controls.showCompositedDesk(drawer);
            return;
        }
        if (current == null) {
            showDrawer();
            return;
        }
        if (controls != null && controls.usesFixedSbs()) {
            controls.freezeCompositedDesk(true);
            showDrawer();
            return;
        }
        beginMotion(WorkspaceMotion.Mode.SHRINK, 0, current, new Runnable() {
            @Override
            public void run() {
                showDrawer();
            }
        });
    }

    private void showDrawer() {
        if (!hasDisplay(displayId)) return;
        Intent intent = new Intent(context, DesktopActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_USER_ACTION
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            context.startActivity(intent, launchOptions());
        } catch (RuntimeException e) {
            finishMotion(motion);
            Log.w(XrInputService.TAG, "Unable to show workspace drawer", e);
        }
    }

    void dismissDrawer() {
        if (current != null) activate(current);
    }

    void step(int direction) {
        if (!hasDisplay(displayId) || isTransitioning() || isDrawerVisible()) return;
        reconcile();
        int index = order.indexOf(current);
        int destination = index + direction;
        if (index >= 0 && destination >= 0 && destination < order.size()) {
            activate(order.get(destination), direction);
        } else if (order.isEmpty()) {
            openDrawer();
        }
    }

    boolean dragAppPage(float x, float y, float progress) {
        return !isTransitioning() && drawer != null && drawer.dragAppPage(x, y, progress);
    }

    void finishHorizontalGesture(float x, float y, int direction, boolean draggingPage) {
        if (!isTransitioning() && drawer != null) drawer.finishHorizontalGesture(x, y, direction, draggingPage);
    }

    void launch(AppCatalog.Entry app) {
        if (!hasDisplay(displayId) || isTransitioning()) return;
        switch (app.kind) {
            case OWN_XR:
                if (controls == null || !controls.openXrEntry(app.component, null)) {
                    fail("XR 启动入口已不可用");
                }
                break;
            case THIRD_PARTY_VR:
                fail("此 VR 入口需要兼容的 Runtime，暂不可启动");
                break;
            case ANDROID:
                launchAndroidEntry(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(app.component));
                break;
        }
    }

    void launch(String pkg) {
        if (pkg == null || !hasDisplay(displayId) || isTransitioning()) return;
        if (controls != null && controls.openXrApp(pkg, null)) return;
        launchAndroidEntry(packages.getLaunchIntentForPackage(pkg));
    }

    private void launchAndroidEntry(Intent entry) {
        if (entry == null || entry.getComponent() == null) {
            fail("系统无法在眼镜屏打开该应用");
            return;
        }
        ComponentName component = entry.getComponent();
        reconcile();
        Workspace recent = null;
        for (Workspace workspace : order) {
            if (workspace.entry.equals(component) && (recent == null
                    || workspace.lastActivation > recent.lastActivation)) recent = workspace;
        }
        if (recent != null) {
            activate(recent);
            return;
        }

        ActivityInfo info = resolveEntry(entry);
        if (info == null) {
            fail("系统无法在眼镜屏打开该应用");
            return;
        }

        Workspace workspace = new Workspace(entry, !canHost(info));
        if (drawer != null) {
            workspace.cardBounds = drawer.nextThumbnailBounds(order.size());
            rememberDrawer(drawer);
        }
        openWorkspace(workspace, true);
    }

    private void openWorkspace(Workspace workspace, boolean opening) {
        snapshotGeneration++;
        IDisplayAssistant assistant = BackInputBridge.displayAssistant();
        if (assistant == null && workspace.taskId >= 0 && workspace.verifiedDisplay == displayId) {
            bringTaskForward(workspace, opening);
            return;
        }
        if (assistant == null) {
            launchEntry(workspace, opening);
            return;
        }
        int target = displayId;
        int preferred = workspace.taskId;
        int generation = ++lookupGeneration;
        transition = workspace;
        launchInProgress = opening;
        note = "";
        Runnable timeout = () -> {
            if (generation == lookupGeneration && transition == workspace) {
                lookupGeneration++;
                launchFailed(workspace);
            }
        };
        ui.postDelayed(timeout, TRANSITION_TIMEOUT);
        new Thread(() -> {
            int found;
            IBinder cookie = null;
            try {
                ComponentName base = workspace.taskBase == null ? workspace.entry : workspace.taskBase;
                found = assistant.reuseTask(base.flattenToString(), preferred, target);
                if (found < 0 && opening && workspace.independent) {
                    cookie = assistant.prepareLaunch(target, workspace.entry.flattenToString());
                }
            } catch (android.os.RemoteException | RuntimeException error) {
                Log.w(XrInputService.TAG, "Task lookup unavailable", error);
                found = -1;
            }
            int taskId = found;
            IBinder prepared = cookie;
            ui.post(() -> {
                ui.removeCallbacks(timeout);
                if (generation != lookupGeneration || transition != workspace) return;
                if (!hasDisplay(target)) {
                    launchFailed(workspace);
                    return;
                }
                if (taskId < 0 && preferred >= 0) {
                    launchFailed(workspace);
                    return;
                }
                if (taskId < 0) {
                    workspace.launchCookie = prepared;
                    launchEntry(workspace, opening);
                    return;
                }
                workspace.independent = true;
                hiddenTasks.remove(taskId);
                workspace.taskId = taskId;
                workspace.verifiedDisplay = target;
                bringTaskForward(workspace, opening);
            });
        }, "xr-reuse-task").start();
    }

    private void launchEntry(Workspace workspace, boolean opening) {
        Intent entry = new Intent(workspace.launchIntent);
        if (workspace.independent) {
            if (!opening) {
                workspace.launchCookie = null;
                workspace.deskCreated = false;
            }
            workspace.taskId = -1;
            launchIndependent(workspace, entry, opening);
            return;
        }
        Intent host = new Intent(context, WorkspaceHostActivity.class)
                .setData(workspace.identity)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        transition = workspace;
        launchInProgress = true;
        pendingEntry = entry.setFlags(0);
        note = "";
        if (controls != null) controls.freezeCompositedDesk(true);
        try {
            context.startActivity(host, launchOptions());
            awaitForeground(workspace, SystemClock.uptimeMillis() + TRANSITION_TIMEOUT);
        } catch (RuntimeException e) {
            Log.w(XrInputService.TAG, "Unable to launch workspace " + workspace.pkg, e);
            launchFailed(workspace);
        }
    }

    private ActivityInfo resolveEntry(Intent entry) {
        if (entry == null || entry.getComponent() == null) return null;
        try {
            if (!tasks.isActivityStartAllowedOnDisplay(context, displayId, entry)) return null;
            ActivityInfo info = packages.getActivityInfo(entry.getComponent(), 0);
            if (info.targetActivity != null) {
                info = packages.getActivityInfo(new ComponentName(info.packageName, info.targetActivity), 0);
            }
            return info;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return null;
        }
    }

    private boolean canHost(ActivityInfo info) {
        boolean sameTask = info.launchMode == ActivityInfo.LAUNCH_MULTIPLE
                || info.launchMode == ActivityInfo.LAUNCH_SINGLE_TOP;
        return sameTask && info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_ALWAYS
                && info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_INTO_EXISTING;
    }

    private void launchIndependent(Workspace workspace, Intent entry, boolean opening) {
        transition = workspace;
        launchInProgress = opening;
        note = "";
        taskRaisedAt = SystemClock.uptimeMillis();
        if (controls != null) controls.freezeCompositedDesk(true);
        try {
            Bundle options = launchOptions();
            // ActivityOptions.KEY_LAUNCH_COOKIE is hidden on the public SDK.
            // A platform that drops the marker leaves this card remove-only.
            if (opening && workspace.launchCookie != null) {
                options.putBinder("android.activity.launchCookie", workspace.launchCookie);
            }
            context.startActivity(entry.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options);
            awaitForeground(workspace, taskRaisedAt + TRANSITION_TIMEOUT);
        } catch (RuntimeException failure) {
            Log.w(XrInputService.TAG, "Unable to open independent workspace " + workspace.pkg, failure);
            launchFailed(workspace);
        }
    }

    void attachHost(WorkspaceHostActivity host) {
        Uri identity = host.getIntent().getData();
        Workspace workspace = transition;
        if (workspace != null && workspace.identity.equals(identity)
                && host.getDisplay() != null && hasDisplay(host.getDisplay().getDisplayId())) {
            workspace.host = new WeakReference<>(host);
            workspace.taskId = host.getTaskId();
            return;
        }
        for (Workspace item : order) {
            if (item.identity.equals(identity) && item.taskId == host.getTaskId()) {
                item.host = new WeakReference<>(host);
                return;
            }
        }
    }

    void resumeHost(WorkspaceHostActivity host) {
        if (transition != null && transition.host.get() == host && pendingEntry != null) {
            Intent entry = pendingEntry;
            pendingEntry = null;
            try {
                host.launchChild(entry);
            } catch (RuntimeException e) {
                Log.w(XrInputService.TAG, "Workspace child launch failed", e);
                launchFailed(transition);
            }
        } else if (!isTransitioning() && hasDisplay(displayId)) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (isTransitioning() || !hasDisplay(displayId)) return;
                    Workspace previous = current;
                    reconcile();
                    if (previous != null && !order.contains(previous)) openDrawer();
                }
            }, 150);
        }
    }

    void activate(Workspace workspace) {
        activate(workspace, 0);
    }

    private void activate(Workspace workspace, int direction) {
        if (isTransitioning() || !hasDisplay(displayId)) return;
        if (workspace.browser()) {
            raiseTask(workspace);
            return;
        }
        OwnedTask owned = ownedOnDisplay(workspace);
        if (!workspace.independent && (owned == null || owned.info.numActivities < 2)) {
            reconcile();
            fail("该工作区的任务已退出");
            return;
        }
        Rect card = drawer == null ? null : drawer.thumbnailBounds(workspace);
        if (card != null) workspace.cardBounds = card;
        if ((controls != null && controls.usesFixedSbs()) || (direction == 0 && card == null)) {
            raiseTask(workspace);
            return;
        }
        WorkspaceMotion.Mode mode = direction == 0 ? WorkspaceMotion.Mode.EXPAND : WorkspaceMotion.Mode.SLIDE;
        beginMotion(mode, direction, current, new Runnable() {
            @Override
            public void run() {
                expandFrom = card;
                raiseTask(workspace);
            }
        });
    }

    boolean isWorkspacePreviewVisible() {
        return drag != null && !drag.released && drag.covered && drag.progress > 0f;
    }

    boolean dragWorkspace(boolean horizontal, float signedProgress) {
        if (controls != null && controls.usesFixedSbs()) return false;
        WorkspaceDrag active = drag;
        if (active == null) {
            if (isTransitioning() || !hasDisplay(displayId) || current == null || signedProgress == 0f) {
                return false;
            }
            WorkspaceMotion.Mode mode;
            if (horizontal && drawer == null) {
                int adjacent = order.indexOf(current) + (signedProgress > 0 ? 1 : -1);
                if (adjacent < 0 || adjacent >= order.size()) return false;
                mode = WorkspaceMotion.Mode.SLIDE;
            }
            else if (!horizontal && drawer == null && signedProgress > 0) mode = WorkspaceMotion.Mode.SHRINK;
            else if (!horizontal && drawer != null && signedProgress < 0) mode = WorkspaceMotion.Mode.EXPAND;
            else return false;
            XrInputService service = XrInputService.get();
            Display display = displays.getDisplay(displayId);
            if (service == null || display == null) return false;
            WorkspaceMotion overlay = new WorkspaceMotion(service, display, mode, 0,
                    mode == WorkspaceMotion.Mode.EXPAND ? null : appIcon(current));
            active = new WorkspaceDrag(overlay, current);
            active.drawerFrame = lastDrawerFrame;
            active.card = mode == WorkspaceMotion.Mode.EXPAND ? drawer.thumbnailBounds(current) : current.cardBounds;
            if (mode == WorkspaceMotion.Mode.EXPAND && active.card == null) return false;
            if (mode == WorkspaceMotion.Mode.SHRINK && active.card == null) {
                android.graphics.Point size = new android.graphics.Point();
                display.getRealSize(size);
                active.card = new Rect(size.x / 45, size.y / 10, size.x / 8, size.y / 5);
            }
            motion = overlay;
            drag = active;
            updateWorkspaceDrag(active, signedProgress);
            prepareWorkspaceDrag(active, service);
            return true;
        }
        if (!active.released) updateWorkspaceDrag(active, signedProgress);
        return true;
    }

    private void updateWorkspaceDrag(WorkspaceDrag active, float signedProgress) {
        int direction = signedProgress < 0 ? -1 : 1;
        if (active.overlay.mode == WorkspaceMotion.Mode.SLIDE) {
            int index = order.indexOf(active.source) + direction;
            Workspace adjacent = index >= 0 && index < order.size() ? order.get(index) : null;
            if (active.destination != adjacent) {
                active.destination = adjacent;
                active.destinationIcon = appIcon(adjacent);
            }
        } else {
            active.destination = active.source;
        }
        active.direction = direction;
        boolean valid = active.destination != null
                && !(active.overlay.mode == WorkspaceMotion.Mode.SHRINK && signedProgress < 0)
                && !(active.overlay.mode == WorkspaceMotion.Mode.EXPAND && signedProgress > 0);
        active.progress = valid ? Math.min(1f, Math.abs(signedProgress)) : 0f;
        if (active.covered) drawWorkspaceDrag(active);
    }

    private void drawWorkspaceDrag(WorkspaceDrag active) {
        Workspace destination = active.destination;
        active.overlay.preview(active.direction, active.progress,
                destination == null ? null : destination.thumbnail,
                active.destinationIcon, active.drawerFrame, active.card);
    }

    private void prepareWorkspaceDrag(WorkspaceDrag active, XrInputService service) {
        Log.d(XrInputService.TAG, "Interactive workspace preview " + active.overlay.mode);
        Consumer<Bitmap> ready = new Consumer<Bitmap>() {
            @Override
            public void accept(Bitmap image) {
                if (drag != active || active.covered) return;
                boolean expanding = active.overlay.mode == WorkspaceMotion.Mode.EXPAND;
                if (expanding && image != null) lastDrawerFrame = image;
                if (!expanding && image != null) active.source.thumbnail = makeThumbnail(image);
                Bitmap fallback = expanding ? active.drawerFrame : active.source.thumbnail;
                try {
                    active.overlay.cover(image == null ? fallback : image);
                    active.covered = true;
                    drawWorkspaceDrag(active);
                    if (active.released) settleWorkspaceDrag(active);
                } catch (RuntimeException e) {
                    Log.w(XrInputService.TAG, "Unable to attach workspace preview", e);
                    boolean commit = active.released && active.commit;
                    finishMotion(active.overlay);
                    if (commit) {
                        if (active.overlay.mode == WorkspaceMotion.Mode.SHRINK) openDrawer();
                        else activate(active.destination, expanding ? 0 : active.direction);
                    }
                }
            }
        };
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                ready.accept(null);
            }
        }, 120);
        if (active.overlay.mode == WorkspaceMotion.Mode.EXPAND && drawer != null) drawer.copyDrawer(ready);
        else captureSource(active.source, service, ready);
    }

    boolean finishWorkspaceDrag(boolean commit) {
        WorkspaceDrag active = drag;
        if (active == null) return false;
        if (active.released) return false;
        active.released = true;
        active.commit = commit && active.destination != null && active.progress > 0f;
        if (active.covered) settleWorkspaceDrag(active);
        else if (!active.commit) finishMotion(active.overlay);
        return true;
    }

    private void settleWorkspaceDrag(WorkspaceDrag active) {
        Log.d(XrInputService.TAG, "Interactive workspace settle commit=" + active.commit
                + " mode=" + active.overlay.mode + " progress=" + active.progress);
        if (!active.commit) {
            active.overlay.animateTo(0f, 200, new Runnable() {
                @Override
                public void run() {
                    finishMotion(active.overlay);
                }
            });
            return;
        }
        active.overlay.animateTo(1f, 250, new Runnable() {
            @Override
            public void run() {
                active.animationDone = true;
                endCommittedDrag(active);
            }
        });
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                finishMotion(active.overlay);
            }
        }, TRANSITION_TIMEOUT + 500);
        if (active.overlay.mode == WorkspaceMotion.Mode.SHRINK) {
            showDrawer();
        } else {
            raiseTask(active.destination);
        }
    }

    private void endCommittedDrag(WorkspaceDrag active) {
        if (drag != active || !active.animationDone || !active.foregroundReady) return;
        long readyAt = active.overlay.mode == WorkspaceMotion.Mode.SHRINK ? 0 : taskRaisedAt + 450;
        if (SystemClock.uptimeMillis() >= readyAt) {
            finishMotion(active.overlay);
        } else {
            ui.postAtTime(new Runnable() {
                @Override
                public void run() {
                    finishMotion(active.overlay);
                }
            }, readyAt);
        }
    }

    private Drawable appIcon(Workspace workspace) {
        if (workspace == null) return null;
        if (context.getPackageName().equals(workspace.pkg)) {
            return context.getDrawable(android.R.drawable.ic_menu_compass);
        }
        try {
            return packages.getApplicationIcon(workspace.pkg);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private void captureSource(Workspace source, XrInputService service, Consumer<Bitmap> result) {
        OwnedTask owned = source == null ? null : ownedOnDisplay(source);
        ComponentName top = owned == null ? null : owned.info.topActivity;
        String expected = source != null && source.independent ? source.pkg
                : top == null ? null : top.getPackageName();
        service.captureWorkspaceFrame(displayId, expected, result);
    }

    private void rememberDrawer(DesktopActivity activity) {
        int capturedDisplay = displayId;
        activity.copyDrawer(new Consumer<Bitmap>() {
            @Override
            public void accept(Bitmap image) {
                if (image != null && capturedDisplay == displayId && XrInputService.get() != null) {
                    lastDrawerFrame = image;
                }
            }
        });
    }

    private void raiseTask(Workspace workspace) {
        if (workspace.browser()) {
            snapshotGeneration++;
            finishMotion(motion);
            if (controls != null && controls.openXrEntry(workspace.entry, null)) current = workspace;
            else fail("VR 浏览器不可用");
            return;
        }
        if (workspace.independent) {
            openWorkspace(workspace, false);
            return;
        }
        bringTaskForward(workspace, false);
    }

    private void bringTaskForward(Workspace workspace, boolean opening) {
        transition = workspace;
        launchInProgress = opening;
        note = "";
        taskRaisedAt = SystemClock.uptimeMillis();
        if (controls != null) controls.freezeCompositedDesk(true);
        try {
            tasks.moveTaskToFront(workspace.taskId, ActivityManager.MOVE_TASK_NO_USER_ACTION);
            awaitForeground(workspace, SystemClock.uptimeMillis() + TRANSITION_TIMEOUT);
        } catch (RuntimeException e) {
            Log.w(XrInputService.TAG, "Unable to switch workspace", e);
            launchFailed(workspace);
        }
    }

    private void beginMotion(WorkspaceMotion.Mode mode, int direction, Workspace source, Runnable change) {
        XrInputService service = XrInputService.get();
        Display display = displays.getDisplay(displayId);
        if (service == null || display == null) {
            change.run();
            return;
        }
        Drawable icon = mode == WorkspaceMotion.Mode.EXPAND ? null : appIcon(source);
        WorkspaceMotion overlay = new WorkspaceMotion(service, display, mode, direction, icon);
        motion = overlay;
        Log.d(XrInputService.TAG, "Workspace transition " + mode + " direction=" + direction);
        Consumer<Bitmap> ready = new Consumer<Bitmap>() {
            private boolean delivered;

            @Override
            public void accept(Bitmap frame) {
                if (delivered || motion != overlay) return;
                delivered = true;
                if (mode == WorkspaceMotion.Mode.EXPAND && frame != null) lastDrawerFrame = frame;
                if (mode != WorkspaceMotion.Mode.EXPAND && source != null && frame != null) {
                    source.thumbnail = makeThumbnail(frame);
                }
                try {
                    overlay.cover(frame);
                    Log.d(XrInputService.TAG, "Covered workspace transition " + mode
                            + " outgoingFrame=" + (frame != null));
                } catch (RuntimeException e) {
                    Log.w(XrInputService.TAG, "Unable to attach workspace transition", e);
                    finishMotion(overlay);
                    change.run();
                    return;
                }
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (motion == overlay) change.run();
                    }
                }, 40);
            }
        };
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                ready.accept(null);
            }
        }, 300);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                finishMotion(overlay);
            }
        }, TRANSITION_TIMEOUT + 500);
        if (mode == WorkspaceMotion.Mode.EXPAND && drawer != null) {
            drawer.copyDrawer(ready);
        } else {
            captureSource(source, service, ready);
        }
    }

    private Bitmap makeThumbnail(Bitmap frame) {
        if (frame == null) return null;
        float scale = Math.min(1f, 320f / Math.max(frame.getWidth(), frame.getHeight()));
        try {
            return Bitmap.createScaledBitmap(frame, Math.max(1, Math.round(frame.getWidth() * scale)),
                    Math.max(1, Math.round(frame.getHeight() * scale)), true);
        } catch (IllegalArgumentException | IllegalStateException e) {
            Log.w(XrInputService.TAG, "Unable to scale workspace thumbnail", e);
            return null;
        }
    }

    private void playMotion(WorkspaceMotion overlay, Bitmap image, Rect card) {
        Log.d(XrInputService.TAG, "Playing workspace transition " + overlay.mode
                + " incomingFrame=" + (image != null));
        overlay.play(image, card, new Runnable() {
            @Override
            public void run() {
                finishMotion(overlay);
            }
        });
    }

    private void finishMotion(WorkspaceMotion overlay) {
        if (overlay == null || motion != overlay) return;
        motion = null;
        if (drag != null && drag.overlay == overlay) drag = null;
        expandFrom = null;
        overlay.close();
    }

    private void revealWorkspace(XrInputService service, String expectedPackage) {
        WorkspaceMotion overlay = motion;
        if (overlay == null) return;
        if (drag != null && drag.overlay == overlay) {
            drag.foregroundReady = true;
            endCommittedDrag(drag);
            return;
        }
        Rect card = expandFrom;
        // Keep the native task transition behind our cover until the new window has settled.
        ui.postAtTime(new Runnable() {
            @Override
            public void run() {
                if (motion != overlay) return;
                Consumer<Bitmap> ready = new Consumer<Bitmap>() {
                    private boolean delivered;

                    @Override
                    public void accept(Bitmap frame) {
                        if (delivered || motion != overlay) return;
                        delivered = true;
                        playMotion(overlay, frame, card);
                    }
                };
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        ready.accept(null);
                    }
                }, 300);
                service.captureWorkspaceFrame(displayId, expectedPackage, ready);
            }
        }, Math.max(SystemClock.uptimeMillis(), taskRaisedAt + 450));
    }

    private void awaitForeground(final Workspace workspace, final long deadline) {
        if (transition != workspace) return;
        OwnedTask owned = ownedOnDisplay(workspace);
        XrInputService service = XrInputService.get();
        // HyperOS can put ConfirmStartActivity in its own task, outside our host.
        String front = service == null ? null : service.frontApplicationPackage(displayId);
        int window = service == null || !launchInProgress ? -1
                : service.confirmationWindow(displayId, front, owned == null ? null : owned.info.topActivity);
        if (service != null && launchInProgress && window < 0) {
            if (waitingForConfirmation() && confirmationPackage.equals(front)
                    && service.isForegroundWindow(displayId, confirmationWindow)) {
                window = confirmationWindow;
            } else {
                verifyPromptTask(workspace, service, front);
            }
        }
        if (window >= 0) {
            showConfirmation(window, front);
            // Time spent reading a system prompt is not application start-up time.
            ui.postDelayed(() -> awaitForeground(workspace,
                    SystemClock.uptimeMillis() + TRANSITION_TIMEOUT), 250);
            return;
        }
        if (waitingForConfirmation()) {
            clearConfirmation();
            Log.i(XrInputService.TAG, "Launch confirmation dismissed display=" + displayId);
        }
        if (service != null && (workspace.independent || (owned != null && owned.info.numActivities > 1))) {
            ComponentName top = owned == null ? null : owned.info.topActivity;
            String expected = workspace.taskTop == null ? workspace.pkg : workspace.taskTop.getPackageName();
            if (!launchInProgress && top != null && !top.getPackageName().isEmpty()) {
                expected = top.getPackageName();
            }
            boolean matchesTask = !launchInProgress || top == null
                    || top.getPackageName().isEmpty() || expected.equals(top.getPackageName());
            if (matchesTask && expected.equals(front)) {
                if (launchInProgress && !order.contains(workspace)) order.add(workspace);
                current = workspace;
                workspace.lastActivation = ++activationOrder;
                clearConfirmation();
                transition = null;
                syncTasks();
                pendingEntry = null;
                if (controls != null) controls.resumeCompositedDeskAfterLaunch();
                revealWorkspace(service, expected);
                Log.i(XrInputService.TAG, "workspace active " + workspace.pkg
                        + " task=" + workspace.taskId + " display=" + displayId);
                return;
            }
        }
        if (SystemClock.uptimeMillis() >= deadline) {
            Log.w(XrInputService.TAG, "workspace verification task=" + workspace.taskId
                    + " owned=" + (owned == null ? "none" : owned.info.numActivities + "/" + owned.info.topActivity)
                    + " front=" + (service == null ? "no service" : service.frontApplicationPackage(displayId)));
            launchFailed(workspace);
            return;
        }
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                awaitForeground(workspace, deadline);
            }
        }, 100);
    }

    private void launchFailed(Workspace workspace) {
        if (transition != workspace) return;
        if (controls != null) controls.freezeCompositedDesk(false);
        clearConfirmation();
        boolean opening = launchInProgress;
        finishMotion(motion);
        transition = null;
        pendingEntry = null;
        if (opening) {
            OwnedTask task = ownedOnDisplay(workspace);
            if (task != null && task.info.numActivities < 2) removeTask(task);
            else if (task != null && !order.contains(workspace)) order.add(workspace);
        }
        syncTasks();
        Log.w(XrInputService.TAG, "workspace transition failed " + workspace.pkg);
        fail(workspace.independent ? "无法确认该应用的界面已在眼镜屏打开"
                : opening ? "无法确认该应用在眼镜屏的可关闭任务" : "未能切回工作区，请再试一次");
    }

    private void closeLaunched(Workspace card, IDisplayAssistant assistant) {
        int target = displayId;
        int id = card.taskId;
        IBinder cookie = card.launchCookie;
        snapshotGeneration++;
        transition = card;
        launchInProgress = false;
        int generation = ++lookupGeneration;
        Runnable timeout = () -> {
            if (transition != card || generation != lookupGeneration) return;
            transition = null;
            fail("无法确认任务已关闭，请重试");
            syncTasks();
        };
        ui.postDelayed(timeout, TRANSITION_TIMEOUT);
        new Thread(() -> {
            boolean removed = false;
            try {
                if (assistant.closeLaunchedTask(target, id, card.entry.flattenToString(), cookie)) {
                    Bundle result = assistant.workspaceTasks(target);
                    ArrayList<Bundle> rows = result == null ? null : result.getParcelableArrayList("tasks");
                    removed = rows != null && rows.stream().noneMatch(row -> row.getInt("id") == id);
                }
            } catch (android.os.RemoteException | RuntimeException error) {
                Log.w(XrInputService.TAG, "Task close unavailable", error);
            }
            boolean success = removed;
            ui.post(() -> {
                ui.removeCallbacks(timeout);
                if (transition != card || generation != lookupGeneration) return;
                transition = null;
                if (!hasDisplay(target)) return;
                if (success) {
                    removeFromOrder(card);
                    note = "";
                    if (drawer == null) showDrawer();
                    else redraw();
                } else {
                    fail("未能关闭该任务，请重试");
                }
                syncTasks();
            });
        }, "xr-close-task").start();
    }

    void close(Workspace workspace) {
        if (isTransitioning() || !hasDisplay(displayId) || !order.contains(workspace)) return;
        if (workspace.independent) {
            IDisplayAssistant assistant = BackInputBridge.displayAssistant();
            if (workspace.deskCreated && assistant != null && workspace.verifiedDisplay == displayId) {
                closeLaunched(workspace, assistant);
                return;
            }
            if (workspace.browser()) browserState().edit().putBoolean("hidden", true).apply();
            else if (workspace.taskId >= 0) hiddenTasks.add(workspace.taskId);
            removeFromOrder(workspace);
            syncTasks();
            note = workspace.browser() ? "已移出工作区，标签已保存" : "已从工作区移出。应用任务由 Android 管理";
            if (drawer == null) showDrawer();
            else redraw();
            return;
        }
        OwnedTask owned = ownedOnDisplay(workspace);
        if (owned == null) {
            reconcile();
            redraw();
            return;
        }
        if (!removeTask(owned) || findOwned(workspace) != null) {
            fail("工作区关闭失败，请重试");
            return;
        }
        removeFromOrder(workspace);
        syncTasks();
        note = "";
        Log.i(XrInputService.TAG, "workspace closed " + workspace.pkg + " task=" + workspace.taskId);
        redraw();
    }

    void reorder(Workspace workspace, int destination) {
        int from = order.indexOf(workspace);
        if (from < 0 || destination < 0 || destination >= order.size() || from == destination) return;
        order.remove(from);
        order.add(destination, workspace);
        for (Workspace item : order) if (item.browser()) {
            browserState().edit().putInt("position", order.indexOf(item)).apply();
        }
        redraw();
    }

    private void reconcile() {
        if (!hasDisplay(displayId)) return;
        for (Workspace workspace : new ArrayList<>(order)) {
            if (workspace.independent) {
                try {
                    packages.getActivityInfo(workspace.entry, 0);
                } catch (PackageManager.NameNotFoundException removed) {
                    removeFromOrder(workspace);
                }
                continue;
            }
            OwnedTask owned = ownedOnDisplay(workspace);
            if (owned == null) {
                if (findOwned(workspace) == null) removeFromOrder(workspace);
            } else if (owned.info.numActivities < 2) {
                if (removeTask(owned)) removeFromOrder(workspace);
            }
        }
    }

    private void removeFromOrder(Workspace workspace) {
        int index = order.indexOf(workspace);
        if (index < 0) return;
        order.remove(index);
        if (current == workspace) {
            current = order.isEmpty() ? null : order.get(Math.min(index, order.size() - 1));
        }
    }

    private OwnedTask ownedOnDisplay(Workspace workspace) {
        if (workspace.independent) return null;
        WorkspaceHostActivity host = workspace.host.get();
        if (host == null || host.isDestroyed()) {
            return hasDisplay(workspace.verifiedDisplay) && hostComponent.equals(workspace.taskBase)
                    ? findOwned(workspace) : null;
        }
        if (host.getTaskId() != workspace.taskId || host.getDisplay() == null
                || !hasDisplay(host.getDisplay().getDisplayId())) return null;
        return findOwned(workspace);
    }

    private OwnedTask findOwned(Workspace workspace) {
        if (workspace.taskId < 0) return null;
        for (ActivityManager.AppTask task : tasks.getAppTasks()) {
            try {
                ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                if (info != null && info.taskId == workspace.taskId
                        && hostComponent.equals(info.baseIntent.getComponent())
                        && workspace.identity.equals(info.baseIntent.getData())) {
                    return new OwnedTask(task, info);
                }
            } catch (IllegalArgumentException e) {
                // The system can remove a task between the list and info queries.
            }
        }
        return null;
    }

    private boolean removeTask(OwnedTask owned) {
        try {
            owned.task.finishAndRemoveTask();
            return true;
        } catch (RuntimeException e) {
            Log.w(XrInputService.TAG, "Unable to finish XR task " + owned.info.taskId, e);
            return false;
        }
    }

    private Bundle launchOptions() {
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        return options.toBundle();
    }

    void fail(String message) {
        note = message;
        if (drawer == null) showDrawer();
        else redraw();
    }

    private void redraw() {
        if (drawer != null) drawer.renderWorkspaces();
    }
}
