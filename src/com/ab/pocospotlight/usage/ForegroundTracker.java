package com.ab.pocospotlight.usage;

/**
 * Turns window-state events into "which app is on screen" and which app switches count: for the
 * time-of-day apps and for the recents list. The accessibility service feeds it events and applies
 * the result; PackageManager answers sit behind Lookup, so the rules run in plain JVM tests.
 */
public final class ForegroundTracker {

    /** What the phone knows about a package; the service answers from PackageManager. */
    public interface Lookup {
        /** cls is one of pkg's Activities (not a dialog, popup or toast). */
        boolean isActivity(String pkg, String cls);
        /** pkg has a launcher icon. */
        boolean isLaunchable(String pkg);
    }

    /** What one event changed. Each field is null when that part did not change. */
    public static final class Result {
        static final Result NONE = new Result(null, null, null, null, null);
        public final String foreground;   // the app now on screen
        public final String timeOfDayApp; // count one open of this app at this hour
        public final String recentApp;    // add this app to the recents list
        public final String switchedFrom; // the app used before this one, when a different app came to the front
        public final String lastApp;      // the app now or last in front: unlike foreground, never home

        Result(String foreground, String timeOfDayApp, String recentApp, String switchedFrom, String lastApp) {
            this.foreground = foreground;
            this.timeOfDayApp = timeOfDayApp;
            this.recentApp = recentApp;
            this.switchedFrom = switchedFrom;
            this.lastApp = lastApp;
        }
    }

    private final String ownPkg;
    private final String launcherPkg;
    private final Lookup lookup;
    private String lastTimeOfDayPkg;
    private String lastRecentPkg;
    private String lastApp;

    public ForegroundTracker(String ownPkg, String launcherPkg, Lookup lookup) {
        this.ownPkg = ownPkg;
        this.launcherPkg = launcherPkg;
        this.lookup = lookup;
    }

    /** One TYPE_WINDOW_STATE_CHANGED event. trackRecents: Quickball is on and wants the recents list. */
    public Result onWindow(String pkg, String cls, boolean trackRecents) {
        if (pkg == null || isTransient(pkg)) return Result.NONE;
        // Dialogs/popups/toasts from other packages (Play services, permission prompts) also fire
        // this event; only a real Activity window means the user switched apps.
        if (cls == null || !lookup.isActivity(pkg, cls)) {
            // Returning to an app that is already open often reports its root view, not an Activity.
            if ("android.widget.FrameLayout".equals(cls) && lookup.isLaunchable(pkg)) {
                String from = noteApp(pkg);
                return new Result(pkg, null, noteRecent(pkg, trackRecents), from, lastApp);
            }
            return Result.NONE;
        }
        boolean home = pkg.equals(launcherPkg);
        String timeOfDay = null;
        if (home) {
            lastTimeOfDayPkg = null; // home in between: reopening the same app counts again
        } else if (!pkg.equals(lastTimeOfDayPkg)) {
            lastTimeOfDayPkg = pkg;
            timeOfDay = pkg;
        }
        String recent = noteRecent(pkg, trackRecents);
        // The launcher counts as foreground too: on home, every recent app is a valid switch target.
        String from = !home && lookup.isLaunchable(pkg) ? noteApp(pkg) : null;
        return new Result(pkg, timeOfDay, recent, from, lastApp);
    }

    private String noteRecent(String pkg, boolean trackRecents) {
        if (!trackRecents || pkg.equals(launcherPkg) || pkg.equals(lastRecentPkg)) return null;
        lastRecentPkg = pkg;
        return pkg;
    }

    /** Remembers pkg as the last app; returns the one before it when it changed. Home in between does not matter. */
    private String noteApp(String pkg) {
        if (pkg.equals(launcherPkg) || pkg.equals(lastApp)) return null;
        String from = lastApp;
        lastApp = pkg;
        return from;
    }

    /** Keyboards, system UI and this app's own windows: switching to them is not an app switch. */
    private boolean isTransient(String pkg) {
        return "com.google.android.inputmethod.latin".equals(pkg)
                || "com.akshaykadam.pixelboard".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "android".equals(pkg)
                || pkg.equals(ownPkg);
    }
}
