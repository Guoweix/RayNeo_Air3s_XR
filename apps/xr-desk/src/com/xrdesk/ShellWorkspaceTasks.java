package com.xrdesk;

import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Display;

import java.util.HashSet;
import java.util.List;

/** Runs in the existing shell helper. Never send document URIs or intent extras to Desk. */
final class ShellWorkspaceTasks {
    private ShellWorkspaceTasks() {}

    // A cookie survives Binder round trips by identity. Never export cookies
    // from other launchers, or accept a cookie supplied by a different helper.
    private static final class Launch extends Binder {
        final int display;
        final String entry;
        final HashSet<Integer> existing = new HashSet<>();

        Launch(int display, String entry) {
            this.display = display;
            this.entry = entry;
        }
    }

    static IBinder prepare(int display, String entry) throws ReflectiveOperationException {
        Launch launch = new Launch(display, entry);
        Class<?> api = Class.forName("android.app.IActivityTaskManager");
        Object manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        List<?> roots = (List<?>) api.getMethod("getAllRootTaskInfos").invoke(manager);
        // A launcher intent can deliver onNewIntent to an existing task on any screen.
        for (Object root : roots) {
            launch.existing.add(((TaskInfo) root).taskId);
            int[] children = (int[]) root.getClass().getField("childTaskIds").get(root);
            if (children != null) for (int id : children) launch.existing.add(id);
        }
        return launch;
    }

    static Bundle snapshot(int displayId, int userId) throws ReflectiveOperationException {
        Class<?> api = Class.forName("android.app.IActivityTaskManager");
        Object manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        List<?> roots = (List<?>) api.getMethod("getAllRootTaskInfos").invoke(manager);
        java.util.ArrayList<Bundle> rows = new java.util.ArrayList<>();
        for (Object root : roots) {
            TaskInfo task = (TaskInfo) root;
            Class<?> type = root.getClass();
            if (type.getField("displayId").getInt(root) != displayId
                    || type.getField("userId").getInt(root) != userId || !task.isRunning) continue;
            int[] children = (int[]) type.getField("childTaskIds").get(root);
            if (children == null || children.length != 1 || children[0] != task.taskId) continue;
            ComponentName base = task.baseIntent == null ? null : task.baseIntent.getComponent();
            if (base == null) base = task.baseActivity;
            if (base == null || task.topActivity == null) continue;
            Bundle row = new Bundle();
            row.putInt("id", task.taskId);
            row.putString("base", base.flattenToString());
            row.putString("top", task.topActivity.flattenToString());
            if (task.baseIntent != null && task.baseIntent.getData() == null
                    && (task.baseIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_DOCUMENT) == 0) {
                try {
                    List<?> cookies = (List<?>) TaskInfo.class.getField("launchCookies").get(task);
                    if (cookies != null && !cookies.isEmpty()) {
                        Object last = cookies.get(cookies.size() - 1);
                        if (last instanceof Launch) {
                            Launch launch = (Launch) last;
                            if (launch.display == displayId && launch.entry.equals(row.getString("base"))
                                    && !launch.existing.contains(task.taskId)) row.putBinder("cookie", launch);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException unsupported) {
                    // Older Android releases can still list tasks without launch cookies.
                }
            }
            rows.add(row);
        }
        Bundle result = new Bundle();
        result.putParcelableArrayList("tasks", rows);
        return result;
    }

    static boolean closeLaunched(int displayId, int userId, int id, String entry, IBinder cookie)
            throws ReflectiveOperationException {
        ComponentName component = ComponentName.unflattenFromString(entry);
        if (component == null || cookie == null || id < 0
                || RuntimeClient.DESK.equals(component.getPackageName())
                || RuntimeClient.BROWSER.equals(component.getPackageName())) return false;
        List<Bundle> rows = snapshot(displayId, userId).getParcelableArrayList("tasks");
        for (Bundle row : rows) {
            if (row.getInt("id") != id || !entry.equals(row.getString("base"))
                    || row.getBinder("cookie") != cookie) continue;
            ComponentName top = ComponentName.unflattenFromString(row.getString("top"));
            if (top == null || !component.getPackageName().equals(top.getPackageName())) return false;
            Class<?> api = Class.forName("android.app.IActivityTaskManager");
            Object manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            return Boolean.TRUE.equals(api.getMethod("removeTask", int.class).invoke(manager, id));
        }
        return false;
    }

    static int reuse(String entry, int preferredTask, int displayId, int userId)
            throws ReflectiveOperationException {
        ComponentName component = ComponentName.unflattenFromString(entry);
        if (component == null || RuntimeClient.DESK.equals(component.getPackageName())) return -1;
        Class<?> api = Class.forName("android.app.IActivityTaskManager");
        Object manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        List<?> roots = (List<?>) api.getMethod("getAllRootTaskInfos").invoke(manager);
        int phoneTask = -1;
        for (Object root : roots) {
            TaskInfo task = (TaskInfo) root;
            if (preferredTask >= 0 && task.taskId != preferredTask) continue;
            if (!task.isRunning || task.baseIntent == null || !component.equals(task.baseIntent.getComponent())
                    || task.topActivity == null) continue;
            Class<?> type = root.getClass();
            if (type.getField("userId").getInt(root) != userId) continue;
            // A split-screen root may contain several unrelated applications.
            int[] children = (int[]) type.getField("childTaskIds").get(root);
            if (children == null || children.length != 1 || children[0] != task.taskId) continue;
            int source = type.getField("displayId").getInt(root);
            if (source == displayId && preferredTask == task.taskId) return task.taskId;
            if (!component.getPackageName().equals(task.topActivity.getPackageName())
                    || task.baseIntent.getData() != null
                    || (task.baseIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_DOCUMENT) != 0) continue;
            if (source == displayId) return task.taskId;
            if (source == Display.DEFAULT_DISPLAY && phoneTask < 0) phoneTask = task.taskId;
        }
        if (phoneTask < 0) return -1;
        api.getMethod("moveRootTaskToDisplay", int.class, int.class).invoke(manager, phoneTask, displayId);
        return phoneTask;
    }
}
