package com.ab.pocospotlight;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;

public class SpotlightAccessibilityService extends AccessibilityService {

    private static volatile SpotlightAccessibilityService sInstance = null;

    public static boolean isEnabled() {
        return sInstance != null;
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
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sInstance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}
}
