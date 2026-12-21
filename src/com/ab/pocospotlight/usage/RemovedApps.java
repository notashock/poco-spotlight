package com.ab.pocospotlight.usage;

import com.ab.pocospotlight.TimeAppsWidgetProvider;
import com.ab.pocospotlight.index.SearchIndex;
import com.ab.pocospotlight.search.RecentItems;
import com.ab.pocospotlight.search.SearchMemory;

import android.content.Context;
import android.content.pm.PackageManager;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Forgets everything learned about apps that were uninstalled, so their old counts stop taking up places and
 * a reinstall starts fresh. The shared weights are not touched. Updated or disabled apps keep their data.
 */
public final class RemovedApps {

    private RemovedApps() {}

    /**
     * Background thread. titles: lower-case names of removed apps; renamed: old name -> new name of updated apps.
     * Search picks are stored by name, so only the install history (AppChanges) can say what these were.
     */
    public static void forget(Context ctx, Set<String> titles, Map<String, String> renamed) {
        Set<String> pkgs = new HashSet<>(SearchMemory.learnedPackages(ctx));
        for (String key : UsageHistory.load(ctx).keySet()) pkgs.add(TimeOfDayUsage.pkgOf(key));
        for (RecentItems.Entry r : RecentItems.decode(ctx.getSharedPreferences(SearchMemory.PREFS_NAME,
                Context.MODE_PRIVATE).getString(RecentItems.PREF_KEY, ""))) pkgs.add(r.appPackage);
        pkgs.removeIf(pkg -> pkg.isEmpty() || isInstalled(ctx, pkg));

        if (pkgs.isEmpty() && titles.isEmpty() && renamed.isEmpty()) {
            SwitchSuggestions.dropUninstalled(ctx);
            return;
        }
        UsageHistory.forget(ctx, pkgs);
        SearchMemory.forgetApps(ctx, pkgs, titles, renamed);
        SwitchSuggestions.dropUninstalled(ctx); // last: it predicts again from the data cleaned above
        SearchIndex.dropResults();
        TimeAppsWidgetProvider.refresh(ctx);
        android.util.Log.i("SpotlightUsage", "forgot " + pkgs.size() + " removed apps, " + renamed.size() + " renamed");
    }

    /** Idle clean-up: catches anything the install history missed. */
    public static void forget(Context ctx) {
        forget(ctx, Collections.emptySet(), Collections.emptyMap());
    }

    /** True unless Android clearly says the app is gone: a failed lookup must never erase learning. */
    static boolean isInstalled(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }
}
