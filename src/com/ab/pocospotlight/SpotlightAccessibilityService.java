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
import java.util.HashMap;
import java.util.Map;

public class SpotlightAccessibilityService extends AccessibilityService {

    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_SAVED_DEFAULT_IME = "saved_default_ime";
    private static final String KEY_GUARD_SWAPPED = "guard_swapped_active";

    private static volatile SpotlightAccessibilityService sInstance = null;
    private static volatile boolean sTrackRecents = false;
    private static volatile String sCurrentForegroundPkg = null;

    public static String getCurrentForegroundPkg() {
        return sCurrentForegroundPkg;
    }

    static void noteForeground(String pkg) {
        if (pkg != null) sCurrentForegroundPkg = pkg;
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

    // ---------------------------------------------------------------- phone restart (AppHealth)

    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private android.os.PowerManager.WakeLock restartWake;
    private String restartTapped;

    /** Restarts the phone through the power menu (apps can't call reboot). Each step goes to the restart log. */
    static void restartPhone() {
        SpotlightAccessibilityService svc = sInstance;
        if (svc != null) svc.main.post(svc::beginRestart);
    }

    @SuppressWarnings("deprecation") // the only way to wake the screen from the background
    private void beginRestart() {
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        restartWake = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "spotlight:restart");
        restartWake.acquire(20_000L);
        restartTapped = null;
        main.postDelayed(() -> {
            boolean ok = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
            AppHealth.note(ok ? "Power menu opened" : "Power menu did not open");
            if (ok) main.postDelayed(() -> tapRestart(1), 1200L);
            else endRestart();
        }, 700L);
    }

    // First tap selects Restart; HyperOS-style menus then ask for a second tap on the same button.
    private void tapRestart(int attempt) {
        android.view.accessibility.AccessibilityNodeInfo node = findRestartButton();
        if (node == null) {
            if (restartTapped != null) { // menu gone after our tap: the phone is going down
                AppHealth.note("Power menu closed after tapping " + restartTapped);
                endRestart();
            } else if (attempt < 3) {
                main.postDelayed(() -> tapRestart(attempt + 1), 900L);
            } else {
                AppHealth.note("No Restart button in the power menu, gave up");
                performGlobalAction(GLOBAL_ACTION_BACK);
                endRestart();
            }
            return;
        }
        CharSequence label = node.getText() != null ? node.getText() : node.getContentDescription();
        android.view.accessibility.AccessibilityNodeInfo off = findNode(java.util.regex.Pattern.compile("(?i)\\s*(power off|shut ?down)\\s*"));
        if (off != null && restartTapped == null) { // HyperOS: a vertical slider, drag its middle knob onto Reboot
            slideToRestart(off, node, String.valueOf(label));
            return;
        }
        boolean clicked = clickSelfOrParent(node);
        AppHealth.note("Tapped " + label + (clicked ? "" : " (tap failed)"));
        if (restartTapped == null && clicked) {
            restartTapped = String.valueOf(label);
            main.postDelayed(() -> tapRestart(1), 1000L);
        } else {
            endRestart();
        }
    }

    private void slideToRestart(android.view.accessibility.AccessibilityNodeInfo off,
                                android.view.accessibility.AccessibilityNodeInfo reboot, String label) {
        android.graphics.Rect a = new android.graphics.Rect();
        android.graphics.Rect b = new android.graphics.Rect();
        off.getBoundsInScreen(a);
        reboot.getBoundsInScreen(b);
        // The knob rests halfway between the two labels; dragging it to the Reboot label confirms.
        float x = b.exactCenterX();
        float fromY = (a.exactCenterY() + b.exactCenterY()) / 2f;
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(x, fromY);
        path.lineTo(x, b.exactCenterY());
        android.accessibilityservice.GestureDescription g = new android.accessibilityservice.GestureDescription.Builder()
                .addStroke(new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 700))
                .build();
        restartTapped = label;
        boolean sent = dispatchGesture(g, null, null);
        AppHealth.note("Slid the power menu knob to " + label + (sent ? "" : " (gesture refused)"));
        main.postDelayed(() -> {
            if (findRestartButton() != null) { // still showing: the slide didn't take
                AppHealth.note("Power menu still open after the slide, gave up");
                performGlobalAction(GLOBAL_ACTION_BACK);
            }
            endRestart();
        }, 3000L);
    }

    private android.view.accessibility.AccessibilityNodeInfo findRestartButton() {
        return findNode(java.util.regex.Pattern.compile("(?i)\\s*(restart|reboot)\\s*"));
    }

    private android.view.accessibility.AccessibilityNodeInfo findNode(java.util.regex.Pattern want) {
        for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
            android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
            if (root == null || root.getPackageName() == null || getPackageName().contentEquals(root.getPackageName())) continue;
            java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(root);
            while (!q.isEmpty()) {
                android.view.accessibility.AccessibilityNodeInfo n = q.poll();
                CharSequence t = n.getText() != null ? n.getText() : n.getContentDescription();
                if (t != null && want.matcher(t).matches() && n.isVisibleToUser()) return n;
                for (int i = 0; i < n.getChildCount(); i++) {
                    android.view.accessibility.AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) q.add(c);
                }
            }
        }
        return null;
    }

    private static boolean clickSelfOrParent(android.view.accessibility.AccessibilityNodeInfo n) {
        for (int up = 0; n != null && up < 4; up++, n = n.getParent()) {
            if (n.isClickable()) return n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
        }
        return false;
    }

    private void endRestart() {
        if (restartWake != null && restartWake.isHeld()) restartWake.release();
        restartWake = null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        sTrackRecents = QuickballService.isEnabled(this);
        restorePixelboardIfNeeded(); // the removed PayZapp guard may have left the keyboard swapped
        if (QuickballService.isEnabled(this)) {
            stopService(new Intent(this, QuickballService.class));
            QuickballService.syncIfEnabled(this);
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sInstance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return; // always on: time-of-day tracking needs every app switch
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

        if (!isAppSwitch) {
            // Returning to an app that is already open often reports its root view, not an Activity.
            if ("android.widget.FrameLayout".contentEquals(event.getClassName() == null ? "" : event.getClassName())
                    && isLaunchable(pkg)) {
                sCurrentForegroundPkg = pkg;
            }
            return;
        }

        sCurrentForegroundPkg = pkg; // the launcher too: on home, every recent app is a valid switch target
        if (!"com.mi.android.globallauncher".equals(pkg)) {
            if (!pkg.equals(lastTimeOfDayPkg)) {
                lastTimeOfDayPkg = pkg;
                recordTimeOfDay(pkg);
            }
        } else {
            lastTimeOfDayPkg = null; // home in between: reopening the same app counts again
        }
        if (sTrackRecents && !"com.mi.android.globallauncher".equals(pkg) && !pkg.equals(lastTrackedPkg)) {
            lastTrackedPkg = pkg;
            recordForegroundAppSwitch(pkg);
        }
    }

    private void restorePixelboardIfNeeded() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_GUARD_SWAPPED, false)) return;
        if (!hasWriteSecureSettings(this)) return;
        android.util.Log.i("SpotlightGuard", "restore");
        try {
            String savedDefault = prefs.getString(KEY_SAVED_DEFAULT_IME, "");
            if (!savedDefault.isEmpty()) {
                Settings.Secure.putString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD, savedDefault);
            }
            prefs.edit().putBoolean(KEY_GUARD_SWAPPED, false).apply();
        } catch (Exception e) {
            android.util.Log.w("SpotlightGuard", "restore failed", e);
        }
    }

    private final Map<String, Boolean> activityWindowCache = new HashMap<>();

    private final Map<String, Boolean> launchableCache = new HashMap<>();

    private boolean isLaunchable(String pkg) {
        Boolean b = launchableCache.get(pkg);
        if (b == null) {
            b = getPackageManager().getLaunchIntentForPackage(pkg) != null;
            launchableCache.put(pkg, b);
        }
        return b;
    }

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

    private String lastTimeOfDayPkg = null;
    private java.util.Map<String, Integer> timeOfDayUsage = null;

    private void recordTimeOfDay(String pkg) {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (timeOfDayUsage == null) {
            timeOfDayUsage = TimeOfDayUsage.parse(prefs.getString(TimeOfDayUsage.PREF_KEY, ""));
        }
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        TimeOfDayUsage.record(timeOfDayUsage, java.time.LocalDate.now().toEpochDay(), hour, pkg);
        prefs.edit().putString(TimeOfDayUsage.PREF_KEY, TimeOfDayUsage.serialize(timeOfDayUsage)).apply();
        TimeAppsWidgetProvider.refresh(this);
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

        SearchMemory.recordRecent(this, RecentItems.app(meta[0], pkg, meta[1]));
    }

    @Override
    public void onInterrupt() {}
}
