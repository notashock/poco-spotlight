package com.ab.pocospotlight;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SpotlightAccessibilityService extends AccessibilityService {

    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_PAYZAPP_GUARD = "payzapp_pixelboard_guard";
    private static final String KEY_SAVED_DEFAULT_IME = "saved_default_ime";
    private static final String KEY_SAVED_ENABLED_IMES = "saved_enabled_imes";
    private static final String KEY_GUARD_SWAPPED = "guard_swapped_active";

    private static final String PAYZAPP_PKG = "com.hdfcbank.payzapp";
    private static final String PIXELBOARD_PKG_PREFIX = "com.akshaykadam.pixelboard/";
    private static final String FALLBACK_GBOARD_IME =
            "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME";

    private static volatile SpotlightAccessibilityService sInstance = null;
    private static volatile boolean sGuardEnabled = false;
    private static volatile boolean sTrackRecents = false;
    private static volatile String sCurrentForegroundPkg = null;
    private boolean isPayZappActive = false;

    public static String getCurrentForegroundPkg() {
        return sCurrentForegroundPkg;
    }
    private String lastTrackedPkg = null;
    private final Map<String, String[]> appMetaCache = new HashMap<>();

    public static void setQuickballTracking(boolean enabled) {
        sTrackRecents = enabled;
    }

    public static boolean isEnabled() {
        return sInstance != null;
    }

    public static Context getOverlayContext(Context fallback) {
        SpotlightAccessibilityService svc = sInstance;
        return svc != null ? svc : fallback;
    }

    public static int getOverlayWindowType() {
        return (sInstance != null)
                ? android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                : android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }

    public static boolean isPayZappGuardEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_PAYZAPP_GUARD, false);
    }

    public static boolean togglePayZappGuard(Context ctx) {
        boolean next = !isPayZappGuardEnabled(ctx);
        ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PAYZAPP_GUARD, next)
                .apply();
        sGuardEnabled = next;
        SpotlightAccessibilityService svc = sInstance;
        if (!next && svc != null) {
            svc.restorePixelboardIfNeeded();
        }
        return next;
    }

    public static boolean hasWriteSecureSettings(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean takeScreenshot() {
        SpotlightAccessibilityService svc = sInstance;
        if (svc != null && Build.VERSION.SDK_INT >= 28) {
            return svc.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT);
        }
        return false;
    }

    public static boolean toggleSplitScreen() {
        SpotlightAccessibilityService svc = sInstance;
        if (svc != null) {
            return svc.performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN);
        }
        return false;
    }

    public static boolean lockScreen() {
        SpotlightAccessibilityService svc = sInstance;
        if (svc != null && Build.VERSION.SDK_INT >= 28) {
            return svc.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
        }
        return false;
    }

    public static boolean openNotifications() {
        SpotlightAccessibilityService svc = sInstance;
        return svc != null && svc.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
    }

    public static boolean openQuickSettings() {
        SpotlightAccessibilityService svc = sInstance;
        return svc != null && svc.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        sGuardEnabled = isPayZappGuardEnabled(this);
        sTrackRecents = QuickballService.isEnabled(this);
        restorePixelboardIfNeeded();
        if (QuickballService.isEnabled(this)) {
            stopService(new Intent(this, QuickballService.class));
            QuickballService.syncIfEnabled(this);
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        restorePixelboardIfNeeded();
        sInstance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if ((!sGuardEnabled && !sTrackRecents) || event == null) return;
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();

        // Ignore transient IME/system/overlay windows so switching keyboards doesn't flicker state
        if ("com.google.android.inputmethod.latin".equals(pkg)
                || "com.akshaykadam.pixelboard".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "android".equals(pkg)
                || getPackageName().equals(pkg)) {
            return;
        }
        // Dialogs/popups/toasts from other packages (Play services, permission prompts) also fire
        // WINDOW_STATE_CHANGED; only a real Activity window means the user switched apps.
        boolean isAppSwitch = isActivityWindow(pkg, event.getClassName());

        if (sGuardEnabled) {
            if (PAYZAPP_PKG.equals(pkg)) {
                // Any PayZapp window counts: its screens may not report an Activity class.
                if (!isPayZappActive) {
                    isPayZappActive = true;
                    disablePixelboardTemporarily();
                }
            } else if (isPayZappActive && isAppSwitch) {
                // Only a real switch to another app restores; a popup over PayZapp must not.
                isPayZappActive = false;
                restorePixelboardIfNeeded();
            }
        }
        if (!isAppSwitch) return;

        if (!"com.mi.android.globallauncher".equals(pkg)) {
            sCurrentForegroundPkg = pkg;
        }
        if (sTrackRecents && !"com.mi.android.globallauncher".equals(pkg) && !pkg.equals(lastTrackedPkg)) {
            lastTrackedPkg = pkg;
            recordForegroundAppSwitch(pkg);
        }
    }

    private void disablePixelboardTemporarily() {
        if (!hasWriteSecureSettings(this)) return;
        try {
            ContentResolver cr = getContentResolver();
            String currentDefault = Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD);
            String currentEnabled = Settings.Secure.getString(cr, Settings.Secure.ENABLED_INPUT_METHODS);
            if (currentEnabled == null) currentEnabled = "";

            boolean hasPixelboardDefault = currentDefault != null && currentDefault.startsWith(PIXELBOARD_PKG_PREFIX);
            boolean hasPixelboardEnabled = currentEnabled.contains(PIXELBOARD_PKG_PREFIX);
            if (!hasPixelboardDefault && !hasPixelboardEnabled) return;

            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(KEY_SAVED_DEFAULT_IME, currentDefault != null ? currentDefault : "")
                    .putString(KEY_SAVED_ENABLED_IMES, currentEnabled)
                    .putBoolean(KEY_GUARD_SWAPPED, true)
                    .apply();

            StringBuilder filtered = new StringBuilder();
            String fallbackIme = null;
            for (String entry : currentEnabled.split(":")) {
                if (entry.isEmpty() || entry.startsWith(PIXELBOARD_PKG_PREFIX)) continue;
                if (filtered.length() > 0) filtered.append(':');
                filtered.append(entry);
                if (fallbackIme == null && entry.contains("inputmethod.latin")) {
                    int semi = entry.indexOf(';');
                    fallbackIme = (semi > 0) ? entry.substring(0, semi) : entry;
                }
            }
            if (fallbackIme == null) fallbackIme = FALLBACK_GBOARD_IME;
            if (filtered.length() == 0) filtered.append(fallbackIme);

            Settings.Secure.putString(cr, Settings.Secure.DEFAULT_INPUT_METHOD, fallbackIme);
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, filtered.toString());
        } catch (Exception ignored) {
        }
    }

    private void restorePixelboardIfNeeded() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_GUARD_SWAPPED, false)) return;
        isPayZappActive = false;
        if (!hasWriteSecureSettings(this)) return;
        try {
            ContentResolver cr = getContentResolver();
            String savedEnabled = prefs.getString(KEY_SAVED_ENABLED_IMES, "");
            String savedDefault = prefs.getString(KEY_SAVED_DEFAULT_IME, "");
            if (!savedEnabled.isEmpty()) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, savedEnabled);
            }
            if (!savedDefault.isEmpty()) {
                Settings.Secure.putString(cr, Settings.Secure.DEFAULT_INPUT_METHOD, savedDefault);
            }
            prefs.edit().putBoolean(KEY_GUARD_SWAPPED, false).apply();
        } catch (Exception ignored) {
        }
    }

    private final Map<String, Boolean> activityWindowCache = new HashMap<>();

    private boolean isActivityWindow(String pkg, CharSequence cls) {
        if (cls == null) return false;
        String key = pkg + "/" + cls;
        Boolean isActivity = activityWindowCache.get(key);
        if (isActivity == null) {
            try {
                getPackageManager().getActivityInfo(new android.content.ComponentName(pkg, cls.toString()), 0);
                isActivity = true;
            } catch (PackageManager.NameNotFoundException e) {
                isActivity = false;
            }
            activityWindowCache.put(key, isActivity);
        }
        return isActivity;
    }

    private void recordForegroundAppSwitch(String pkg) {
        String[] meta = appMetaCache.get(pkg);
        if (meta == null) {
            try {
                PackageManager pm = getPackageManager();
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch == null) return;
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                String label = pm.getApplicationLabel(ai).toString().replace('\t', ' ').replace('\n', ' ');
                if (label.isEmpty()) return;
                meta = new String[]{label, launch.toUri(Intent.URI_INTENT_SCHEME)};
                appMetaCache.put(pkg, meta);
            } catch (Exception e) {
                return;
            }
        }

        String newRow = meta[0] + "\tApplication\tApp\t" + pkg + "\t\t\t" + meta[1];
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String raw = prefs.getString("recent_items", "");
        List<String> lines = new ArrayList<>();
        lines.add(newRow);
        if (raw != null && !raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                if (line.isEmpty()) continue;
                String[] parts = line.split("\t", -1);
                if (parts.length >= 7) {
                    boolean sameApp = pkg.equals(parts[3])
                            && ("App".equals(parts[2]) || "Suggested".equals(parts[2]));
                    if (sameApp) continue;
                }
                lines.add(line);
                if (lines.size() >= 15) break;
            }
        }
        prefs.edit().putString("recent_items", String.join("\n", lines)).apply();
    }

    @Override
    public void onInterrupt() {}
}
