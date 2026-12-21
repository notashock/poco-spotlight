package com.ab.pocospotlight.usage;

import com.ab.pocospotlight.*;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Process;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Android's own usage history (Usage access) as the base of the day-and-hour model, so suggestions are
 * good from day one and weighted by time spent. The accessibility service's live opens stack on top.
 * Without Usage access the base is empty and everything works as before. Data never leaves the device.
 */
public final class UsageHistory {
    private static final String PREFS = "spotlight_prefs";
    private static final String KEY_BUILT_AT = "tod_usage_base_at";
    private static final long REBUILD_MS = 6 * 3_600_000L;
    private static final long WINDOW_MS = 14 * 86_400_000L;
    private static final long MAX_SESSION_MS = 3 * 3_600_000L; // a lost "paused" event must not count as hours of use
    private static final int SCREEN_NON_INTERACTIVE = 16;      // UsageEvents.Event, API 28+

    private static volatile long sCachedAt = -1;
    private static volatile Map<String, Integer> sCachedBase = new HashMap<>();

    private static Map<String, Integer> sLive; // guarded by the class lock

    private UsageHistory() {}

    public static boolean hasAccess(Context ctx) {
        AppOpsManager ops = ctx.getSystemService(AppOpsManager.class);
        if (ops == null) return false;
        int mode = Build.VERSION.SDK_INT >= 29
                ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName())
                : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    /** Live opens plus the usage-history base, ready for TimeOfDayUsage.top. */
    public static Map<String, Integer> load(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long builtAt = prefs.getLong(KEY_BUILT_AT, 0);
        if (builtAt != sCachedAt) { // the base changes every few hours: parse it once per rebuild
            sCachedBase = TimeOfDayUsage.parse(prefs.getString(TimeOfDayUsage.BASE_PREF_KEY, ""));
            sCachedAt = builtAt;
        }
        return TimeOfDayUsage.combine(TimeOfDayUsage.parse(prefs.getString(TimeOfDayUsage.PREF_KEY, "")), sCachedBase);
    }

    /** Counts one opening. Synchronized with forget, which rewrites the same data. */
    public static synchronized void recordOpen(Context ctx, String pkg) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sLive == null) sLive = TimeOfDayUsage.parse(prefs.getString(TimeOfDayUsage.PREF_KEY, ""));
        TimeOfDayUsage.record(sLive, java.time.LocalDate.now().toEpochDay(), java.time.LocalTime.now().getHour(), pkg);
        prefs.edit().putString(TimeOfDayUsage.PREF_KEY, TimeOfDayUsage.serialize(sLive)).apply();
    }

    /** Drops these apps' time and frequency counts. */
    static synchronized void forget(Context ctx, Set<String> pkgs) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = prefs.edit();
        for (String key : new String[]{TimeOfDayUsage.PREF_KEY, TimeOfDayUsage.BASE_PREF_KEY}) {
            Map<String, Integer> usage = TimeOfDayUsage.parse(prefs.getString(key, ""));
            if (usage.keySet().removeIf(k -> pkgs.contains(TimeOfDayUsage.pkgOf(k)))) {
                ed.putString(key, TimeOfDayUsage.serialize(usage));
            }
        }
        ed.apply();
        sLive = null;    // both re-read on next use
        sCachedAt = -1;
    }

    /** Rebuilds the base from the last 14 days when it is older than 6 hours. Off the main thread. */
    public static void refreshIfDue(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!hasAccess(ctx)) {
            if (prefs.contains(TimeOfDayUsage.BASE_PREF_KEY)) { // access taken away: back to live data only
                prefs.edit().remove(TimeOfDayUsage.BASE_PREF_KEY).remove(KEY_BUILT_AT).apply();
                TimeAppsWidgetProvider.refresh(ctx);
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (now - prefs.getLong(KEY_BUILT_AT, 0) < REBUILD_MS) return;
        Map<String, Integer> base;
        try {
            base = build(ctx, now - WINDOW_MS, now);
        } catch (RuntimeException e) {
            return; // usage service unavailable: keep the old base
        }
        Map<String, Boolean> installed = new HashMap<>(); // the history still lists removed apps
        base.keySet().removeIf(k -> !installed.computeIfAbsent(TimeOfDayUsage.pkgOf(k),
                pkg -> RemovedApps.isInstalled(ctx, pkg)));
        android.util.Log.i("SpotlightUsage", "usage base rebuilt: " + base.size() + " slots, top now "
                + TimeOfDayUsage.top(base, java.time.LocalDate.now().toEpochDay(),
                java.time.LocalTime.now().getHour(), 6, skipSelf(ctx)));
        prefs.edit().putString(TimeOfDayUsage.BASE_PREF_KEY, TimeOfDayUsage.serialize(base))
                .putLong(KEY_BUILT_AT, now).apply();
        TimeAppsWidgetProvider.refresh(ctx);
    }

    private static Set<String> skipSelf(Context ctx) {
        Set<String> s = new HashSet<>();
        s.add(ctx.getPackageName());
        return s;
    }

    private static Map<String, Integer> build(Context ctx, long from, long to) {
        Map<String, Integer> base = new HashMap<>();
        UsageStatsManager usm = ctx.getSystemService(UsageStatsManager.class);
        if (usm == null) return base;
        Set<String> skip = new HashSet<>();
        skip.add(ctx.getPackageName());
        skip.add("com.android.systemui");
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        for (ResolveInfo ri : ctx.getPackageManager().queryIntentActivities(home, 0)) {
            skip.add(ri.activityInfo.packageName); // home screen time isn't an app the user picks
        }
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        UsageEvents events = usm.queryEvents(from, to);
        UsageEvents.Event e = new UsageEvents.Event();
        String fg = null;
        long fgStart = 0;
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            int type = e.getEventType();
            long ts = e.getTimeStamp();
            String pkg = e.getPackageName();
            if (type == UsageEvents.Event.MOVE_TO_FOREGROUND) { // ACTIVITY_RESUMED
                if (fg != null) add(base, fg, fgStart, ts, zone);
                fg = skip.contains(pkg) ? null : pkg;
                fgStart = ts;
            } else if (fg != null && (type == SCREEN_NON_INTERACTIVE
                    || (type == UsageEvents.Event.MOVE_TO_BACKGROUND && fg.equals(pkg)))) { // ACTIVITY_PAUSED
                add(base, fg, fgStart, ts, zone);
                fg = null;
            }
        }
        if (fg != null) add(base, fg, fgStart, to, zone);
        return base;
    }

    /** Every app switch Android still remembers (about 10 days), oldest first; empty without Usage access. */
    static java.util.List<SwitchPredictor.Switch> switches(Context ctx, String home) {
        java.util.List<WellbeingStats.Event> out = new java.util.ArrayList<>();
        UsageStatsManager usm = ctx.getSystemService(UsageStatsManager.class);
        Set<String> launchable = new HashSet<>();
        for (ResolveInfo ri : ctx.getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            launchable.add(ri.activityInfo.packageName);
        }
        launchable.remove(ctx.getPackageName());
        long now = System.currentTimeMillis();
        UsageEvents events = usm == null ? null : usm.queryEvents(now - WINDOW_MS, now);
        UsageEvents.Event e = new UsageEvents.Event();
        while (events != null && events.hasNextEvent()) {
            events.getNextEvent(e);
            int type = e.getEventType();
            if (type == UsageEvents.Event.MOVE_TO_FOREGROUND) type = WellbeingStats.FG;
            else if (type == UsageEvents.Event.MOVE_TO_BACKGROUND) type = WellbeingStats.BG;
            else if (type == SCREEN_NON_INTERACTIVE) type = WellbeingStats.SCREEN_OFF;
            else continue;
            out.add(new WellbeingStats.Event(type, e.getTimeStamp(), e.getPackageName()));
        }
        return SwitchPredictor.switches(out, home, launchable);
    }

    private static void add(Map<String, Integer> base, String pkg, long start, long end, java.time.ZoneId zone) {
        TimeOfDayUsage.addForeground(base, start, Math.min(end, start + MAX_SESSION_MS), pkg, zone);
    }
}
