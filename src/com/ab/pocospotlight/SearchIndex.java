package com.ab.pocospotlight;

import static com.ab.pocospotlight.SearchMatcher.*;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.util.LruCache;
import android.view.View;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * What search searches over: launchable apps, apps with in-app search, media apps, contacts,
 * settings shortcuts and device actions, built once per process off the main thread, plus the
 * per-query result cache over them. Rebuilt when packages or contacts change.
 */
final class SearchIndex {

    static final ExecutorService IO = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "spotlight-io");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private static final AtomicReference<IndexSnapshot> SNAP = new AtomicReference<>(IndexSnapshot.EMPTY);
    private static volatile boolean packagesDirty;
    private static volatile int lastLauncherCount = -1;
    private static final LruCache<String, List<SearchItem>> results = new LruCache<>(24);

    /** The current index. Read it once per query; it never changes under the reader. */
    static IndexSnapshot snap() { return SNAP.get(); }

    /** Swaps in a changed snapshot. Lock-free: retried if another writer swapped first. */
    static void update(UnaryOperator<IndexSnapshot> change) {
        while (true) {
            IndexSnapshot cur = SNAP.get();
            IndexSnapshot next = change.apply(cur);
            if (next == cur || SNAP.compareAndSet(cur, next)) return;
        }
    }

    static List<SearchItem> cachedResults(String qLower) { return results.get(qLower); }

    static void cacheResults(String qLower, List<SearchItem> items) { results.put(qLower, items); }

    /** Learned ranking, recents or an index changed: cached result lists are stale. */
    static void dropResults() { results.evictAll(); }

    /** App start: load everything in the background so the first open is instant. */
    static void prewarm(Context appCtx) {
        final Context ctx = appCtx.getApplicationContext();
        IO.execute(() -> {
            if (SearchMemory.ensureLoaded(ctx)) dropResults();
            ensureActions();
            // With the local index on, IndexSync loads the saved index and refreshes it; building here too would double the work.
            if (!IndexSync.isActive()) buildMissing(ctx);
        });
    }

    /** Screen opening: fills what's missing; onBuilt runs on the main thread if anything had to be built. */
    static void ensureBuilt(Context ctx, Runnable onBuilt) {
        if (SearchMemory.ensureLoaded(ctx)) dropResults();
        ensureActions();
        IndexSnapshot s = snap();
        if (s.settings == null || s.apps == null || s.searchable == null || s.contacts == null) {
            final Context app = ctx.getApplicationContext();
            IO.execute(() -> {
                buildMissing(app);
                new Handler(Looper.getMainLooper()).post(onBuilt);
            });
        }
    }

    private static void ensureActions() {
        if (snap().actions == null) {
            List<ActionEntry> a = buildActionIndexStatic();
            update(s -> s.actions == null ? s.withActions(a) : s);
        }
    }

    /** A package was installed, removed or changed. */
    static void invalidateApps(Context ctx) {
        packagesDirty = true;
        dropResults();
        IndexSync.appsChanged(ctx);
    }

    /** Contacts or the call log changed. */
    static void invalidateContacts(Context ctx) {
        if (IndexSync.isActive()) {
            IndexSync.contactsChanged(ctx);
        } else {
            update(s -> s.withContacts(null)); // rebuilt on the next open
        }
        dropResults();
    }

    /** Rebuilds the app lists if packages changed (or the launcher count moved); onChanged runs on the main thread. */
    static void refreshAppsIfChanged(Context ctx, Runnable onChanged) {
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            PackageManager pm = app.getPackageManager();
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            int count = pm.queryIntentActivities(mainIntent, 0).size();
            if (packagesDirty || snap().apps == null || (lastLauncherCount >= 0 && count != lastLauncherCount)) {
                packagesDirty = false;
                lastLauncherCount = count;
                rebuildApps(app);
                IndexSync.saveApps(app);
                new Handler(Looper.getMainLooper()).post(onChanged);
            } else if (lastLauncherCount < 0) {
                lastLauncherCount = count;
            }
        });
    }

    /** Fresh app lists from PackageManager into the snapshot. Safe from any background thread. */
    static void rebuildApps(Context ctx) {
        List<AppEntry> a = buildAppIndexStatic(ctx);
        List<AppEntry> se = buildSearchableAppsStatic(ctx);
        update(s -> s.withApps(a, se));
        dropResults();
    }

    static List<SettingEntry> buildSettings(Context ctx) {
        return buildSettingShortcutsStatic(ctx.getPackageManager());
    }

    // One lock so the app prewarm and the screen never build the same index twice in parallel.
    static synchronized void buildMissing(Context ctx) {
        IndexSnapshot s = snap();
        if (s.settings == null) {
            List<SettingEntry> st = buildSettingShortcutsStatic(ctx.getPackageManager());
            update(x -> x.settings == null ? x.withSettings(st) : x);
        }
        if (s.apps == null || s.searchable == null) {
            List<AppEntry> a = buildAppIndexStatic(ctx);
            List<AppEntry> se = buildSearchableAppsStatic(ctx);
            update(x -> x.apps == null || x.searchable == null ? x.withApps(a, se) : x);
        }
        if (s.contacts == null) {
            List<ContactBook.Entry> c = ContactDirectory.load(ctx);
            update(x -> x.contacts == null ? x.withContacts(c) : x);
        }
    }

    private static List<AppEntry> buildSearchableAppsStatic(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        String selfPkg = ctx.getPackageName();
        Set<String> seenPkgs = new HashSet<>();
        List<AppEntry> list = new ArrayList<>();

        // Search links checked on a real phone to open the app's results for the query. Dropped because
        // the app ignores the query or can't open the link: Apple Music, Myntra, BigBasket, Zomato,
        // Instamart, Netflix, Prime Video.
        String[][] urlTargets = new String[][]{
                {"com.google.android.youtube", "https://www.youtube.com/results?search_query=%s"},
                {"com.google.android.apps.youtube.music", "https://music.youtube.com/search?q=%s"},
                {"com.android.vending", "market://search?q=%s"},
                {"in.amazon.mShop.android.shopping", "https://www.amazon.in/s?k=%s"},
                {"com.amazon.mShop.android.shopping", "https://www.amazon.com/s?k=%s"},
                {"com.flipkart.android", "https://www.flipkart.com/search?q=%s"},
                {"com.meesho.supply", "https://www.meesho.com/search?q=%s"},
                {"com.ril.ajio", "https://www.ajio.com/search/?text=%s"},
                {"com.fsn.nds", "https://www.nykaa.com/search/result/?q=%s"},
                {"com.grofers.customerapp", "https://blinkit.com/s/?q=%s"},
                {"com.zeptoconsumerapp", "https://www.zeptonow.com/search?query=%s"},
                {"com.jpl.jiomart", "https://www.jiomart.com/search/%s"},
                {"in.swiggy.android", "https://www.swiggy.com/search?query=%s"},
                {"com.tatacliq", "https://www.tatacliq.com/search/?searchCategory=all&text=%s"},
                {"com.reddit.frontpage", "https://www.reddit.com/search/?q=%s"},
                {"com.linkedin.android", "https://www.linkedin.com/search/results/all/?keywords=%s"}
        };
        for (String[] target : urlTargets) {
            String pkg = target[0];
            String urlTemplate = target[1];
            if (seenPkgs.contains(pkg)) continue;
            if (pm.getLaunchIntentForPackage(pkg) == null) continue;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                String label = pm.getApplicationLabel(ai).toString();
                if (!label.isEmpty()) {
                    seenPkgs.add(pkg);
                    list.add(new AppEntry(label, pkg, null, false, urlTemplate));
                }
            } catch (Exception ignored) {
            }
        }

        Intent searchIntent = new Intent(Intent.ACTION_SEARCH);
        List<ResolveInfo> infos = pm.queryIntentActivities(searchIntent, 0);
        for (ResolveInfo info : infos) {
            if (info.activityInfo == null) continue;
            String pkg = info.activityInfo.packageName;
            if (selfPkg.equals(pkg)
                    || "com.google.android.googlequicksearchbox".equals(pkg)
                    || pkg.contains("ctsshim")
                    || "com.google.android.gms".equals(pkg)
                    || "com.android.updater".equals(pkg)
                    || "com.xiaomi.account".equals(pkg)
                    || "com.miui.cloudservice".equals(pkg)) continue;
            // Settings/help screens also register for SEARCH; aiming at one exact activity avoids a chooser.
            String cls = info.activityInfo.name;
            if (cls.contains("Preference") || cls.contains("Settings") || cls.contains("Help")) continue;
            if (!seenPkgs.add(pkg)) continue;
            String label = info.loadLabel(pm).toString();
            if (label.isEmpty()) continue;
            Intent i = new Intent(Intent.ACTION_SEARCH);
            i.setClassName(pkg, cls);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            list.add(new AppEntry(label, pkg, i, false));
        }

        list.sort((a, b) -> Integer.compare(searchablePriority(a.packageName), searchablePriority(b.packageName)));
        return list;
    }

    static int searchablePriority(String pkg) {
        if (pkg.contains("youtube.music") || pkg.contains("apple.android.music") || pkg.contains("spotify")) return 0;
        if (pkg.contains("amazon") || pkg.contains("flipkart") || pkg.contains("meesho")
                || pkg.contains("myntra") || pkg.contains("bigbasket") || pkg.contains("grofers")
                || pkg.contains("zepto") || pkg.contains("ajio") || pkg.contains("fsn.nds")
                || pkg.contains("jiomart") || pkg.contains("swiggy") || pkg.contains("zomato")
                || pkg.contains("tatacliq") || pkg.contains("youtube")) return 1;
        if (pkg.equals("com.android.vending") || pkg.contains("netflix") || pkg.contains("avod")) return 2;
        if (pkg.contains("reddit") || pkg.contains("linkedin") || pkg.contains("docs")) return 3;
        return 10;
    }

    private static List<AppEntry> buildAppIndexStatic(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(mainIntent, 0);
        String selfPkg = ctx.getPackageName();
        Set<String> seenComponents = new HashSet<>();
        List<AppEntry> list = new ArrayList<>(infos.size());
        for (ResolveInfo info : infos) {
            String pkg = info.activityInfo.packageName;
            String cls = info.activityInfo.name;
            // One entry per launcher icon, not per package: Phone and Contacts share com.android.contacts.
            if (selfPkg.equals(pkg) || !seenComponents.add(pkg + "/" + cls)) continue;
            Intent launch = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(pkg, cls);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            int flags = info.activityInfo.applicationInfo.flags;
            boolean canUninstall = (flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            list.add(new AppEntry(info.loadLabel(pm).toString(), pkg, launch, canUninstall));
        }
        Collections.sort(list, Comparator.comparing(a -> a.titleLower));
        return list;
    }

    private static List<ActionEntry> buildActionIndexStatic() {
        List<ActionEntry> list = new ArrayList<>(13);
        list.add(new ActionEntry("Volume Up", "Increase media volume", ActionEntry.ACT_VOL_UP));
        list.add(new ActionEntry("Volume Down", "Decrease media volume", ActionEntry.ACT_VOL_DOWN));
        list.add(new ActionEntry("Mute Volume", "Mute media audio", ActionEntry.ACT_MUTE));
        list.add(new ActionEntry("Unmute Volume", "Restore media audio", ActionEntry.ACT_UNMUTE));
        list.add(new ActionEntry("Flashlight On", "Turn on camera torch", ActionEntry.ACT_TORCH_ON));
        list.add(new ActionEntry("Flashlight Off", "Turn off camera torch", ActionEntry.ACT_TORCH_OFF));
        list.add(new ActionEntry("Take Screenshot", "Capture current screen", ActionEntry.ACT_SCREENSHOT));
        list.add(new ActionEntry("Lock Screen", "Turn off screen & lock", ActionEntry.ACT_LOCK));
        list.add(new ActionEntry("Notifications", "Pull down notification shade", ActionEntry.ACT_NOTIFS));
        list.add(new ActionEntry("Quick Settings", "Open control center tiles", ActionEntry.ACT_QUICK_SETTINGS));
        list.add(new ActionEntry("Optimizer Logs", "View idle self-cleaner & LLM logs", ActionEntry.ACT_OPTIMIZER_LOGS));
        list.add(new ActionEntry("Quickball", "Floating edge button for 1-tap Spotlight (toggle)", ActionEntry.ACT_QUICKBALL));
        list.add(new ActionEntry("Digital Wellbeing", "Screen time, unlocks and app opens", ActionEntry.ACT_WELLBEING));
        list.add(new ActionEntry("Spotlight App Info", "Index stats, health, restarts, app history and logs", ActionEntry.ACT_APP_INFO));
        list.add(new ActionEntry("Local Search Index", "Instant file search from an on-device index (toggle)", ActionEntry.ACT_LOCAL_INDEX));
        list.add(new ActionEntry("Export Debug Log", "Save a diagnostics file to Downloads", ActionEntry.ACT_EXPORT_LOG));
        return list;
    }

    private static List<SettingEntry> buildSettingShortcutsStatic(PackageManager pm) {
        List<SettingEntry> list = new ArrayList<>(56);

        // Connectivity & Network
        addVerifiedSetting(pm, list, "Wi-Fi", "Wireless network & saved networks", Settings.ACTION_WIFI_SETTINGS);
        addVerifiedSetting(pm, list, "Bluetooth", "Paired devices & audio", Settings.ACTION_BLUETOOTH_SETTINGS);
        addVerifiedSetting(pm, list, "Airplane Mode", "Wireless & network radios", Settings.ACTION_AIRPLANE_MODE_SETTINGS);
        addVerifiedSetting(pm, list, "Mobile Network & SIM", "SIM cards, 5G, roaming", Settings.ACTION_NETWORK_OPERATOR_SETTINGS);
        addVerifiedSetting(pm, list, "APN & Access Points", "Carrier APN settings", Settings.ACTION_APN_SETTINGS);
        addVerifiedSetting(pm, list, "Data Usage", "Mobile & Wi-Fi data stats", "android.settings.DATA_USAGE_SETTINGS");
        addVerifiedSetting(pm, list, "Data Saver", "Restrict background data", "android.settings.DATA_SAVER_SETTINGS");
        addVerifiedSetting(pm, list, "VPN", "VPN profiles & private connections", Settings.ACTION_VPN_SETTINGS);
        addVerifiedSetting(pm, list, "Hotspot & Tethering", "Portable hotspot & USB tethering", "android.settings.TETHER_SETTINGS");
        addVerifiedSetting(pm, list, "NFC & Contactless", "NFC payments & Android Beam", Settings.ACTION_NFC_SETTINGS);
        addVerifiedSetting(pm, list, "Cast & Wireless Display", "Screen mirroring", Settings.ACTION_CAST_SETTINGS);
        addVerifiedSetting(pm, list, "Wireless & Private DNS", "Network & internet", Settings.ACTION_WIRELESS_SETTINGS);

        // Display & Appearance
        addVerifiedSetting(pm, list, "Display & Brightness", "Refresh rate 120hz 60hz reading mode font screen", Settings.ACTION_DISPLAY_SETTINGS);
        addVerifiedSetting(pm, list, "Dark Mode", "Dark theme night mode schedule", "android.settings.DARK_THEME_SETTINGS");
        addVerifiedSetting(pm, list, "Adaptive Brightness", "Auto brightness screen level", "android.settings.ADAPTIVE_BRIGHTNESS_SETTINGS");
        addVerifiedSetting(pm, list, "Auto-Rotate Screen", "Screen orientation rotation portrait landscape", "android.settings.AUTO_ROTATE_SETTINGS");
        addVerifiedSetting(pm, list, "Always-On Display", "AOD daydream ambient screen saver", Settings.ACTION_DREAM_SETTINGS);
        addVerifiedSetting(pm, list, "Home Screen & Launcher", "Default launcher poco home layout", Settings.ACTION_HOME_SETTINGS);

        // Sound, Notifications & DND
        addVerifiedSetting(pm, list, "Sound & Vibration", "Volume ringtone haptics media alarm", Settings.ACTION_SOUND_SETTINGS);
        addVerifiedSetting(pm, list, "Do Not Disturb", "DND zen mode silence rules", "android.settings.ZEN_MODE_SETTINGS");
        addVerifiedSetting(pm, list, "App Notifications", "Notification badges alerts channels", Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS);
        addVerifiedSetting(pm, list, "Notification Access", "Notification listeners", Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);

        // Battery & Storage
        addVerifiedSetting(pm, list, "Battery", "Power usage charging stats", Intent.ACTION_POWER_USAGE_SUMMARY);
        addVerifiedSetting(pm, list, "Battery Saver", "Power saving ultra mode", Settings.ACTION_BATTERY_SAVER_SETTINGS);
        addVerifiedSetting(pm, list, "Battery Optimization", "Unrestricted background apps", Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        addVerifiedSetting(pm, list, "Storage", "Internal storage space cleaner files", Settings.ACTION_INTERNAL_STORAGE_SETTINGS);

        // Apps & Permissions
        addVerifiedSetting(pm, list, "Apps", "Installed applications permissions", Settings.ACTION_APPLICATION_SETTINGS);
        addVerifiedSetting(pm, list, "Manage All Apps", "App info clear cache uninstall storage", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS);
        addVerifiedSetting(pm, list, "Default Apps", "Default browser dialer assistant launcher", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS);
        addVerifiedSetting(pm, list, "Cloned Apps / Dual Apps", "Dual app instances parallel", "android.settings.MANAGE_CLONED_APPS_SETTINGS");
        addVerifiedSetting(pm, list, "Display Over Other Apps", "Overlay floating window permission", Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
        addVerifiedSetting(pm, list, "Install Unknown Apps", "Sideload APK permissions", Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
        addVerifiedSetting(pm, list, "All Files Access", "Storage manager permissions", Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
        addVerifiedSetting(pm, list, "Usage Access", "Apps with usage data access", Settings.ACTION_USAGE_ACCESS_SETTINGS);
        addVerifiedSetting(pm, list, "Modify System Settings", "Write system settings access", Settings.ACTION_MANAGE_WRITE_SETTINGS);

        // Security, Biometrics & Privacy
        addVerifiedSetting(pm, list, "Security & Privacy", "Lock screen encryption biometrics", Settings.ACTION_SECURITY_SETTINGS);
        addVerifiedSetting(pm, list, "Privacy", "Permissions privacy dashboard", Settings.ACTION_PRIVACY_SETTINGS);
        addVerifiedSetting(pm, list, "Lock Screen", "Screen lock PIN password pattern sleep", "android.settings.LOCK_SCREEN_SETTINGS");
        addVerifiedSetting(pm, list, "Fingerprint", "Fingerprint unlock enrolled fingers", "android.settings.FINGERPRINT_SETTINGS");
        addVerifiedSetting(pm, list, "Face Unlock", "Face recognition settings", "android.settings.FACE_SETTINGS");
        addVerifiedSetting(pm, list, "Location & GPS", "App location access GPS", Settings.ACTION_LOCATION_SOURCE_SETTINGS);

        // System, Accessibility & Accounts
        addVerifiedSetting(pm, list, "Accessibility", "TalkBack display size captions downloaded apps", Settings.ACTION_ACCESSIBILITY_SETTINGS);
        addVerifiedSetting(pm, list, "Color & Motion", "Color correction remove animations", "android.settings.ACCESSIBILITY_COLOR_MOTION_SETTINGS");
        addVerifiedSetting(pm, list, "Color Inversion", "Invert display colors", "android.settings.COLOR_INVERSION_SETTINGS");
        addVerifiedSetting(pm, list, "One-Handed Mode", "One-handed gesture settings", "android.settings.action.ONE_HANDED_SETTINGS");
        addVerifiedSetting(pm, list, "Languages & Input", "Keyboard gboard spell checker", Settings.ACTION_INPUT_METHOD_SETTINGS);
        addVerifiedSetting(pm, list, "Locale & Languages", "App system languages", Settings.ACTION_LOCALE_SETTINGS);
        addVerifiedSetting(pm, list, "Date & Time", "Time zone 24-hour format", Settings.ACTION_DATE_SETTINGS);
        addVerifiedSetting(pm, list, "Accounts & Sync", "Google Xiaomi auto-sync", Settings.ACTION_SYNC_SETTINGS);
        addVerifiedSetting(pm, list, "Add Account", "Sign in to a new account", "android.settings.ADD_ACCOUNT_SETTINGS");
        addVerifiedSetting(pm, list, "Backup & Reset", "Factory reset backup", Settings.ACTION_PRIVACY_SETTINGS);
        addVerifiedSetting(pm, list, "Printing", "Print services", Settings.ACTION_PRINT_SETTINGS);
        addVerifiedSetting(pm, list, "Device Name", "Rename your phone", "android.settings.DEVICE_NAME_EDIT");
        addVerifiedSetting(pm, list, "About Phone", "HyperOS MIUI version specs IMEI system update", Settings.ACTION_DEVICE_INFO_SETTINGS);
        addVerifiedSetting(pm, list, "Developer Options", "USB debugging adb oem unlock animation scales", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        addVerifiedSetting(pm, list, "System Settings", "All device settings", Settings.ACTION_SETTINGS);
        addVerifiedSetting(pm, list, "Clock & Alarms", "Alarms, timer & stopwatch", AlarmClock.ACTION_SHOW_ALARMS);

        return list;
    }

    private static void addVerifiedSetting(PackageManager pm, List<SettingEntry> list, String title, String subtitle, String action) {
        Intent test = new Intent(action);
        if (pm.resolveActivity(test, 0) != null) {
            list.add(new SettingEntry(title, subtitle, action));
        }
    }

    private SearchIndex() {}
}
