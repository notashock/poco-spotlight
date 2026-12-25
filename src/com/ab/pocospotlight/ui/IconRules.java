package com.ab.pocospotlight.ui;

import android.content.pm.ActivityInfo;

/** Which changes on the phone make a kept app icon out of date. */
public final class IconRules {

    /** Rotation, keyboard, language, text size, SIM: none of these can change an icon. */
    private static final int NOT_ICONS = ActivityInfo.CONFIG_ORIENTATION | ActivityInfo.CONFIG_SCREEN_SIZE
            | ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE | ActivityInfo.CONFIG_SCREEN_LAYOUT
            | ActivityInfo.CONFIG_KEYBOARD | ActivityInfo.CONFIG_KEYBOARD_HIDDEN | ActivityInfo.CONFIG_NAVIGATION
            | ActivityInfo.CONFIG_TOUCHSCREEN | ActivityInfo.CONFIG_LOCALE | ActivityInfo.CONFIG_LAYOUT_DIRECTION
            | ActivityInfo.CONFIG_FONT_SCALE | ActivityInfo.CONFIG_FONT_WEIGHT_ADJUSTMENT
            | ActivityInfo.CONFIG_MCC | ActivityInfo.CONFIG_MNC | ActivityInfo.CONFIG_COLOR_MODE
            | 0x20000000; // CONFIG_WINDOW_CONFIGURATION, hidden in the SDK: comes with every rotation

    /** Keys are "package" or "package/activity". */
    static boolean belongsTo(String key, String pkg) {
        return key.equals(pkg) || key.startsWith(pkg + "/");
    }

    /**
     * Whether a configuration change can come with new icons. diff is Configuration.diff of old and new; 0 means
     * something changed that Android has no flag for, which is how a phone maker's own theme change can look.
     */
    public static boolean canChangeIcons(int diff) {
        return diff == 0 || (diff & ~NOT_ICONS) != 0;
    }

    private IconRules() {}
}
