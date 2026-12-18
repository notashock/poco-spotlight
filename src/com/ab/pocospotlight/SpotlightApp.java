package com.ab.pocospotlight;

import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;
import com.ab.pocospotlight.health.*;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.provider.ContactsContract;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

public class SpotlightApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        DebugLog.init(this); // first: catches crashes in everything below
        IndexSync.start(this); // before prewarm, which skips work the index already does
        // Pre-warm lightweight indexes in background so widget tap -> search is instant
        SearchIndex.prewarm(this);
        final Context app = this;
        SearchIndex.IO.execute(() -> {
            AppHealth.onProcessStart(app);
            recordAppChanges(app); // catches installs/removals made while this process wasn't running
        });

        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addDataScheme("package");
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                SearchIndex.invalidateApps(context);
                // An update sends removed+added with EXTRA_REPLACING: not a real install or removal.
                if (!intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                    final Context appCtx = context.getApplicationContext();
                    SearchIndex.IO.execute(() -> recordAppChanges(appCtx));
                }
            }
        }, pkgFilter);

        try {
            getContentResolver().registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true,
                    new ContentObserver(null) {
                        @Override
                        public void onChange(boolean selfChange) {
                            SearchIndex.invalidateContacts(SpotlightApp.this);
                        }
                    });
        } catch (SecurityException ignored) {
            // No contacts permission yet: nothing to watch, chat contacts stay empty anyway.
        }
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
                for (String line : AppChanges.diff(AppChanges.decode(saved), now, stamp)) sb.append(line).append('\n');
                if (sb.length() == 0) return;
                DebugLog.appendNow(AppChanges.LOG_FILE, sb.toString());
            }
            p.edit().putString(AppChanges.PREF_SNAPSHOT, AppChanges.encode(now)).apply();
        } catch (Throwable t) {
            DebugLog.e("apps", "app change check failed", t);
        }
    }
}
