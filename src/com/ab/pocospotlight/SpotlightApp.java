package com.ab.pocospotlight;

import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;
import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.search.AppEntry;
import com.ab.pocospotlight.ui.IconCache;
import com.ab.pocospotlight.ui.IconRules;
import com.ab.pocospotlight.water.WaterAlarm;
import com.ab.pocospotlight.water.WaterGate;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public class SpotlightApp extends Application {
    private Configuration lastConfig;

    @Override
    public void onCreate() {
        super.onCreate();
        DebugLog.init(this); // first: catches crashes in everything below
        lastConfig = new Configuration(getResources().getConfiguration());
        IndexSync.start(this); // before prewarm, which skips work the index already does
        // Pre-warm lightweight indexes in background so widget tap -> search is instant
        SearchIndex.prewarm(this);
        final Context app = this;
        SearchIndex.IO.execute(() -> {
            AppHealth.onProcessStart(app);
            WidgetTimer.sync(app);
            UpdateService.sync(app);
            recordAppChanges(app); // catches installs/removals made while this process wasn't running
        });

        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pkgFilter.addDataScheme("package");
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                final String pkg = intent.getData() == null ? null : intent.getData().getSchemeSpecificPart();
                if (Intent.ACTION_PACKAGE_CHANGED.equals(intent.getAction())) {
                    if (pkg != null) SearchIndex.IO.execute(() -> checkLauncherEntries(app, pkg));
                    return;
                }
                if (pkg != null) IconCache.forget(pkg);
                SearchIndex.invalidateApps(context);
                SpotlightAccessibilityService.packagesChanged();
                // Not on the "removed" of an update: the app is missing for a moment and would lose its place.
                if (pkg != null && Intent.ACTION_PACKAGE_REPLACED.equals(intent.getAction())) {
                    SearchIndex.IO.execute(() -> TimeAppsWidgetProvider.iconsChanged(app, pkg));
                }
                // An update sends removed+added with EXTRA_REPLACING: not a real install or removal.
                // The "replaced" that follows is checked, because an update can change the app's name.
                if (Intent.ACTION_PACKAGE_REPLACED.equals(intent.getAction())
                        || !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                    final Context appCtx = context.getApplicationContext();
                    SearchIndex.IO.execute(() -> recordAppChanges(appCtx));
                }
            }
        }, pkgFilter);

        // Unlocking ends a break and may show the home screen, so the widgets are brought up to date right then.
        // The water reminder is checked too; at the time a drink is due it has an alarm (water/WaterAlarm).
        WaterAlarm.onChange(() -> ClockWidgetProvider.refresh(app)); // it shows the time of the next one
        WaterGate.onSave(() -> SearchIndex.IO.execute(() -> DayWidgetProvider.refresh(app))); // it shows the water drunk
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                WaterGate.check();
                SearchIndex.IO.execute(() -> WidgetTimer.refreshWidgets(app));
            }
        }, new IntentFilter(Intent.ACTION_USER_PRESENT));

        watchContacts(this);
    }

    /** A new icon theme or dark mode arrives here, and so does every rotation. */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        int diff = lastConfig.diff(newConfig);
        lastConfig.setTo(newConfig);
        if (!IconRules.canChangeIcons(diff)) return;
        IconCache.forgetAll();
        SearchIndex.IO.execute(() -> TimeAppsWidgetProvider.iconsChanged(this, null));
    }

    /**
     * Background thread. Apps change their icon without an update by swapping their launcher entry. The same
     * signal comes for any other part of an app being switched on or off, which is common and ignored here.
     */
    private static void checkLauncherEntries(Context ctx, String pkg) {
        try {
            Set<String> now = new HashSet<>();
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg);
            for (ResolveInfo ri : ctx.getPackageManager().queryIntentActivities(launcher, 0)) {
                now.add(ri.activityInfo.name);
            }
            List<AppEntry> indexed = SearchIndex.snap().apps;
            if (indexed == null || pkg.equals(ctx.getPackageName())) return; // not built yet: will be read fresh
            Set<String> before = new HashSet<>();
            for (AppEntry a : indexed) {
                if (a.packageName.equals(pkg) && a.launchIntent != null) before.add(a.launchIntent.getComponent().getClassName());
            }
            if (now.equals(before)) return;
            IconCache.forget(pkg);
            SearchIndex.invalidateApps(ctx); // the old entry no longer opens
            new Handler(Looper.getMainLooper()).post(SpotlightAccessibilityService::packagesChanged);
            TimeAppsWidgetProvider.iconsChanged(ctx, pkg);
            recordAppChanges(ctx); // the new entry can have another name, or there may be none left
        } catch (Throwable t) {
            DebugLog.e("apps", "launcher entry check failed", t);
        }
    }

    private static boolean sWatchingContacts;

    /** Main thread. Starts following contact changes once permission is there; true when this call started it. */
    static boolean watchContacts(Context context) {
        if (sWatchingContacts || context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) return false;
        final Context app = context.getApplicationContext();
        app.getContentResolver().registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true,
                new ContentObserver(null) {
                    @Override
                    public void onChange(boolean selfChange) {
                        SearchIndex.invalidateContacts(app);
                    }
                });
        sWatchingContacts = true;
        return true;
    }

    /** Diffs launchable apps against the saved snapshot and appends Installed/Removed lines to the history. */
    public static synchronized void recordAppChanges(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> found = pm.queryIntentActivities(launcher, 0);
            Map<String, String> now = new TreeMap<>();
            for (ResolveInfo ri : found) {
                String pkg = ri.activityInfo.packageName;
                if (!now.containsKey(pkg)) now.put(pkg, String.valueOf(ri.loadLabel(pm)));
            }
            if (now.isEmpty()) return; // a failed query must not log every app as removed
            SharedPreferences p = ctx.getSharedPreferences("spotlight_prefs", MODE_PRIVATE);
            String saved = p.getString(AppChanges.PREF_SNAPSHOT, null);
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
            if (saved == null) {
                DebugLog.appendNow(AppChanges.LOG_FILE, stamp + "\tTracking started\t" + now.size() + " apps\t\n");
            } else {
                StringBuilder sb = new StringBuilder();
                Map<String, String> before = AppChanges.decode(saved);
                for (String line : AppChanges.diff(before, now, stamp)) sb.append(line).append('\n');
                Map<String, String> renamed = AppChanges.renamedTitles(before, now);
                if (sb.length() == 0 && renamed.isEmpty()) return;
                if (sb.length() > 0) DebugLog.appendNow(AppChanges.LOG_FILE, sb.toString());
                RemovedApps.forget(ctx, AppChanges.removedTitles(before, now), renamed);
            }
            p.edit().putString(AppChanges.PREF_SNAPSHOT, AppChanges.encode(now)).apply();
        } catch (Throwable t) {
            DebugLog.e("apps", "app change check failed", t);
        }
    }
}
