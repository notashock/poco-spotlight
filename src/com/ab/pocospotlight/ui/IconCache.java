package com.ab.pocospotlight.ui;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

/**
 * App icons kept in memory, so a row or bubble is drawn without asking the system again. An icon is dropped when
 * its app changes, and all of them when the look of the phone changes; the next draw then loads the new one.
 */
public final class IconCache {

    // One per screen: a Drawable has a single size, so two screens drawing the same one would fight over it.
    public static final IconCache SEARCH = new IconCache(64);
    public static final IconCache QUICKBALL = new IconCache(16);

    private final LruCache<String, Drawable> icons;

    private IconCache(int size) {
        icons = new LruCache<>(size);
    }

    /** The icon of one launcher entry, or of the app when activity is null. Null when the app is gone. */
    public Drawable get(PackageManager pm, String pkg, ComponentName activity) {
        String key = activity != null ? activity.flattenToShortString() : pkg;
        Drawable icon = icons.get(key);
        if (icon == null) {
            icon = load(pm, pkg, activity);
            if (icon != null) icons.put(key, icon);
        }
        return icon;
    }

    public boolean isEmpty() { return icons.size() == 0; }

    /** Uncached. Prefers the launcher entry's own icon: apps that switch icons change that, not the app's icon. */
    public static Drawable load(PackageManager pm, String pkg, ComponentName activity) {
        if (activity != null) {
            try {
                return pm.getActivityIcon(activity);
            } catch (Exception gone) { // the app switched to another entry
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    try {
                        return pm.getActivityIcon(launch);
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        try {
            return pm.getApplicationIcon(pkg);
        } catch (Exception e) {
            return null;
        }
    }

    /** Any thread. One app was installed, updated, removed or switched its icon. */
    public static void forget(String pkg) {
        SEARCH.drop(pkg);
        QUICKBALL.drop(pkg);
    }

    /** Any thread. The icon theme, dark mode or display size changed, or memory is short. */
    public static void forgetAll() {
        SEARCH.icons.evictAll();
        QUICKBALL.icons.evictAll();
    }

    private void drop(String pkg) {
        for (String key : icons.snapshot().keySet()) {
            if (IconRules.belongsTo(key, pkg)) icons.remove(key);
        }
    }
}
