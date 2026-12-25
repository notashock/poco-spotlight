package com.ab.pocospotlight.ui;

import android.content.pm.ActivityInfo;

public class IconRulesTest {
    public static void main(String[] args) {
        // An app's update drops all its icons, and nobody else's.
        check(IconRules.belongsTo("com.app", "com.app"), "app icon");
        check(IconRules.belongsTo("com.app/.Main", "com.app"), "launcher entry");
        check(IconRules.belongsTo("com.app/other.pkg.Main", "com.app"), "entry with a full class name");
        check(!IconRules.belongsTo("com.app.lite", "com.app"), "longer name is another app");
        check(!IconRules.belongsTo("com.app.lite/.Main", "com.app"), "longer name's entry is another app");
        check(!IconRules.belongsTo("com.app", "com.app.lite"), "shorter name is another app");

        // Rotating must keep the icons, or every rotation would reload them.
        int rotation = ActivityInfo.CONFIG_ORIENTATION | ActivityInfo.CONFIG_SCREEN_SIZE | 0x20000000;
        check(!IconRules.canChangeIcons(rotation), "rotation");
        check(!IconRules.canChangeIcons(ActivityInfo.CONFIG_KEYBOARD_HIDDEN), "keyboard");
        check(IconRules.canChangeIcons(ActivityInfo.CONFIG_UI_MODE), "dark mode");
        check(IconRules.canChangeIcons(ActivityInfo.CONFIG_DENSITY), "display size");
        check(IconRules.canChangeIcons(rotation | ActivityInfo.CONFIG_UI_MODE), "dark mode while rotating");
        check(IconRules.canChangeIcons(0x80000000), "theme resources, the top bit");
        check(IconRules.canChangeIcons(0), "change without a flag");
        System.out.println("IconRulesTest: all checks passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
