package com.ab.pocospotlight.usage;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Plain-JVM self-check for ForegroundTracker: which windows change the foreground app and which switches count. */
public class ForegroundTrackerTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final String HOME = "com.mi.android.globallauncher";
    private static final String OWN = "com.ab.pocospotlight";
    private static final Set<String> ACTIVITIES = new HashSet<>(Arrays.asList(
            "com.whatsapp/com.whatsapp.HomeActivity",
            "com.instagram.android/com.instagram.mainactivity.MainActivity",
            HOME + "/com.miui.home.launcher.Launcher"));
    private static final Set<String> LAUNCHABLE = new HashSet<>(Arrays.asList("com.whatsapp", "com.instagram.android"));

    private static ForegroundTracker tracker() {
        return new ForegroundTracker(OWN, HOME, new ForegroundTracker.Lookup() {
            @Override public boolean isActivity(String pkg, String cls) { return ACTIVITIES.contains(pkg + "/" + cls); }
            @Override public boolean isLaunchable(String pkg) { return LAUNCHABLE.contains(pkg); }
        });
    }

    private static ForegroundTracker.Result open(ForegroundTracker t, String pkg, String cls) {
        return t.onWindow(pkg, cls, true);
    }

    public static void main(String[] args) {
        ForegroundTracker t = tracker();
        ForegroundTracker.Result r = open(t, "com.whatsapp", "com.whatsapp.HomeActivity");
        check("activity -> foreground", r.foreground, "com.whatsapp");
        check("first open counts for time of day", r.timeOfDayApp, "com.whatsapp");
        check("first open goes to recents", r.recentApp, "com.whatsapp");

        r = open(t, "com.whatsapp", "com.whatsapp.HomeActivity");
        check("same app again: still foreground", r.foreground, "com.whatsapp");
        check("same app again: not counted twice", r.timeOfDayApp, null);
        check("same app again: no new recent", r.recentApp, null);

        // Keyboards, system UI and our own search window never change the foreground app.
        for (String pkg : new String[]{"com.google.android.inputmethod.latin", "com.android.systemui", "android", OWN}) {
            check("transient " + pkg, open(t, pkg, "X").foreground, null);
        }

        // A dialog from another package is not an app switch.
        check("dialog ignored", open(t, "com.google.android.gms", "android.app.Dialog").foreground, null);

        // Returning to an open app reports only its root view: foreground updates, nothing is counted.
        r = open(t, "com.instagram.android", "android.widget.FrameLayout");
        check("root view of open app -> foreground", r.foreground, "com.instagram.android");
        check("root view not counted", r.timeOfDayApp, null);
        check("back to an open app is the newest recent", r.recentApp, "com.instagram.android");
        check("root view of non-launchable ignored",
                open(t, "com.android.phone", "android.widget.FrameLayout").foreground, null);

        // Home counts as foreground (every recent is a switch target) but is never counted itself,
        // and going home lets the same app count again; recents still dedupe consecutive repeats only.
        r = open(t, HOME, "com.miui.home.launcher.Launcher");
        check("home is foreground", r.foreground, HOME);
        check("home not counted", r.timeOfDayApp, null);
        check("home not a recent", r.recentApp, null);
        r = open(t, "com.whatsapp", "com.whatsapp.HomeActivity");
        check("reopen after home counts again", r.timeOfDayApp, "com.whatsapp");
        check("another app was opened since: newest again", r.recentApp, "com.whatsapp");
        open(t, HOME, "com.miui.home.launcher.Launcher");
        check("reopen after home: same last recent, not re-added",
                open(t, "com.whatsapp", "com.whatsapp.HomeActivity").recentApp, null);

        // Quickball off: switches still count for time of day, recents untouched.
        ForegroundTracker off = tracker();
        r = off.onWindow("com.whatsapp", "com.whatsapp.HomeActivity", false);
        check("no recents when off", r.recentApp, null);
        check("time of day when off", r.timeOfDayApp, "com.whatsapp");

        // Switches for prediction: home, keyboards and our own window in between don't break the pair.
        ForegroundTracker p = tracker();
        check("first app: nothing before it", open(p, "com.whatsapp", "com.whatsapp.HomeActivity").switchedFrom, null);
        check("same app: no switch", open(p, "com.whatsapp", "com.whatsapp.HomeActivity").switchedFrom, null);
        r = open(p, HOME, "com.miui.home.launcher.Launcher");
        check("home: no switch", r.switchedFrom, null);
        check("home: last app kept", r.lastApp, "com.whatsapp");
        open(p, OWN, "X");
        r = open(p, "com.instagram.android", "com.instagram.mainactivity.MainActivity");
        check("switch through home", r.switchedFrom, "com.whatsapp");
        check("back to an open app counts", open(p, "com.whatsapp", "android.widget.FrameLayout").switchedFrom, "com.instagram.android");
        check("dialog: no switch", open(p, "com.google.android.gms", "android.app.Dialog").switchedFrom, null);

        check("null package", t.onWindow(null, null, true).foreground, null);

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All ForegroundTracker checks passed");
    }
}
