package com.xrdesk;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class AppCatalog {
    private static final String OPENXR_ENTRY = "org.khronos.openxr.intent.category.IMMERSIVE_HMD";
    private static final String META_VR_ENTRY = "com.oculus.intent.category.VR";
    private static final String META_PANEL_ENTRY = "com.oculus.intent.category.2D";
    private static final String ANDROID_OPENXR = "android.software.xr.api.openxr";

    enum Kind {
        OWN_XR("XR 应用"),
        THIRD_PARTY_VR("VR · 待适配"),
        ANDROID("普通应用");

        final String label;

        Kind(String label) { this.label = label; }
    }

    static final class Entry {
        final ComponentName component;
        final Kind kind;
        final String label;
        final Drawable icon;

        Entry(ResolveInfo info, Kind kind, PackageManager packages) {
            component = componentOf(info);
            this.kind = kind;
            label = info.loadLabel(packages).toString();
            icon = info.loadIcon(packages);
        }
    }

    static List<Entry> load(PackageManager packages, String deskPackage) {
        Map<ComponentName, Entry> entries = new LinkedHashMap<>();
        List<ResolveInfo> nativeEntries = packages.queryIntentActivities(
                new Intent(RuntimeClient.ENTRY_ACTION), PackageManager.MATCH_DEFAULT_ONLY);
        for (ResolveInfo info : nativeEntries) {
            ComponentName component = componentOf(info);
            if (component == null || deskPackage.equals(component.getPackageName())
                    || packages.checkSignatures(deskPackage, component.getPackageName())
                        != PackageManager.SIGNATURE_MATCH) continue;
            entries.put(component, new Entry(info, Kind.OWN_XR, packages));
        }

        Set<String> packagesWithVrEntry = new HashSet<>();
        for (String category : new String[] { OPENXR_ENTRY, META_VR_ENTRY }) {
            for (ResolveInfo info : queryMain(packages, category)) {
                ComponentName component = componentOf(info);
                if (component == null || deskPackage.equals(component.getPackageName())) continue;
                packagesWithVrEntry.add(component.getPackageName());
                entries.computeIfAbsent(component, key -> new Entry(info, Kind.THIRD_PARTY_VR, packages));
            }
        }
        Set<ComponentName> panelEntries = new HashSet<>();
        for (ResolveInfo info : queryMain(packages, META_PANEL_ENTRY)) {
            panelEntries.add(componentOf(info));
        }

        List<ResolveInfo> launcherEntries = queryMain(packages, Intent.CATEGORY_LAUNCHER);
        Map<String, Set<ComponentName>> launchersByPackage = new HashMap<>();
        for (ResolveInfo info : launcherEntries) {
            ComponentName component = componentOf(info);
            if (component != null) {
                launchersByPackage.computeIfAbsent(component.getPackageName(), key -> new HashSet<>())
                        .add(component);
            }
        }
        for (ResolveInfo info : launcherEntries) {
            ComponentName component = componentOf(info);
            if (component == null || deskPackage.equals(component.getPackageName())
                    || entries.containsKey(component)) continue;
            String pkg = component.getPackageName();
            // A package-wide feature is only a fallback when it identifies one unambiguous launcher.
            boolean requiresOpenXr = !packagesWithVrEntry.contains(pkg) && !panelEntries.contains(component)
                    && launchersByPackage.getOrDefault(pkg, Collections.emptySet()).size() == 1
                    && requiresAndroidOpenXr(packages, pkg);
            entries.put(component, new Entry(info, requiresOpenXr ? Kind.THIRD_PARTY_VR : Kind.ANDROID, packages));
        }

        Collator collator = Collator.getInstance();
        ArrayList<Entry> sorted = new ArrayList<>(entries.values());
        sorted.sort((left, right) -> {
            int byKind = left.kind.compareTo(right.kind);
            if (byKind != 0) return byKind;
            int byLabel = collator.compare(left.label, right.label);
            if (byLabel != 0) return byLabel;
            return left.component.flattenToString().compareTo(right.component.flattenToString());
        });
        return sorted;
    }

    private static List<ResolveInfo> queryMain(PackageManager packages, String category) {
        return packages.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0);
    }

    private static ComponentName componentOf(ResolveInfo info) {
        if (info.activityInfo == null || !info.activityInfo.exported) return null;
        return new ComponentName(info.activityInfo.packageName, info.activityInfo.name);
    }

    private static boolean requiresAndroidOpenXr(PackageManager packages, String pkg) {
        try {
            FeatureInfo[] features = packages.getPackageInfo(pkg, PackageManager.GET_CONFIGURATIONS).reqFeatures;
            if (features == null) return false;
            for (FeatureInfo feature : features) {
                if (ANDROID_OPENXR.equals(feature.name) && (feature.flags & FeatureInfo.FLAG_REQUIRED) != 0) {
                    return true;
                }
            }
        } catch (PackageManager.NameNotFoundException removed) {
            return false;
        }
        return false;
    }
}
