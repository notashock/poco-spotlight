package com.ab.pocospotlight.usage;

import com.ab.pocospotlight.QuickballService;
import com.ab.pocospotlight.SpotlightAccessibilityService;
import com.ab.pocospotlight.AwayCompareWidgetProvider;
import com.ab.pocospotlight.AwayTimeWidgetProvider;
import com.ab.pocospotlight.DayWidgetProvider;
import com.ab.pocospotlight.TimeAppsWidgetProvider;
import com.ab.pocospotlight.health.DebugLog;
import com.ab.pocospotlight.index.SearchIndex;
import com.ab.pocospotlight.search.RecentItems;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps the next-app prediction ready: on each app switch it learns the transition and works out Quickball's
 * bubbles in the background, so a swipe only reads them. The rules are in SwitchPredictor.
 */
public final class SwitchSuggestions {

    public static final String HOME = "com.mi.android.globallauncher";
    private static final String PREFS = "spotlight_prefs";
    private static final String KEY_TRANSITIONS = "app_transitions";
    private static final String KEY_TRAINED = "app_transitions_trained";
    private static final String KEY_SCORES = "prediction_scores";
    private static final String KEY_CURVE = "learning_curve";
    private static final long CURVE_MS = 24 * 3_600_000L; // measured again when older
    private static final int BUBBLES = 5;
    // Below the 50 points between apps and device actions, and below one earlier pick (78): own choices still win.
    private static final int MAX_SEARCH_BONUS = 40;

    // One thread: switches are learned in the order they happened.
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spotlight-switches");
        t.setDaemon(true);
        return t;
    });

    private static final class Snapshot {
        final String foreground;
        final String lastApp;
        final List<String[]> bubbles;
        final Map<String, Integer> searchBonus;
        final Map<String, Integer> widgetApps; // best first, each with its score as a share of the best (100)
        final long hour = epochHour();

        Snapshot(String foreground, String lastApp, List<String[]> bubbles, Map<String, Integer> searchBonus,
                 Map<String, Integer> widgetApps) {
            this.foreground = foreground;
            this.lastApp = lastApp;
            this.bubbles = bubbles;
            this.searchBonus = searchBonus;
            this.widgetApps = widgetApps;
        }
    }

    private static volatile Snapshot snapshot;
    private static volatile Snapshot home; // the last one made on the home screen, where the widget is
    private static volatile long lastMs = -1;        // how long the latest prediction took
    private static String requested;                 // main thread only
    private static Map<String, Integer> transitions; // worker thread only

    private SwitchSuggestions() {}

    /** Rows of {title, badge, package, intent} for the app on screen, or null when none are ready for it. */
    public static List<String[]> bubbles(String foreground) {
        Snapshot s = snapshot;
        return s != null && s.foreground.equals(foreground) && !s.bubbles.isEmpty() ? s.bubbles : null;
    }

    /** For search: likely next apps, best first, each with its rank bonus. Empty when nothing is ready. */
    public static Map<String, Integer> searchBonus(Context context, String foreground) {
        Snapshot s = snapshot;
        if (s == null || !s.foreground.equals(foreground)) return java.util.Collections.emptyMap();
        if (s.hour != epochHour()) { // same app for a long time: refresh the time of day for the next look
            Context ctx = context.getApplicationContext();
            WORKER.execute(() -> rebuild(ctx, s));
        }
        return s.searchBonus;
    }

    /** For the home screen widget: likely next apps, best first. Empty when nothing is ready. */
    public static List<String> widgetApps(Context context) {
        Snapshot h = home;
        if (h == null || !SpotlightAccessibilityService.isEnabled()) return java.util.Collections.emptyList();
        if (h == snapshot && h.hour != epochHour()) { // left on home for a long time
            Context ctx = context.getApplicationContext();
            WORKER.execute(() -> rebuild(ctx, h));
        }
        return new ArrayList<>(h.widgetApps.keySet());
    }

    /** What the App info screen shows about the model. Counts and settings only. */
    public static final class Metrics {
        public Map<String, Integer> scores; // for PredictionScore.total
        public int pairs;                   // app pairs learned
        public boolean trained;             // the first training from the usage history is done
        public long lastMs = -1;            // time the latest prediction took, -1 = none yet
        public Map<String, Integer> next;   // the latest home screen prediction, best first; empty = none
        public LearningCurve curve;         // null = not measured yet
        public boolean curveDue;            // refreshCurve would measure it (again)
    }

    /** Any thread. Reads saved data only, so it never waits for or delays a prediction. */
    public static Metrics metrics(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Metrics m = new Metrics();
        m.scores = TimeOfDayUsage.parse(prefs.getString(KEY_SCORES, ""));
        m.pairs = TimeOfDayUsage.parse(prefs.getString(KEY_TRANSITIONS, "")).size();
        m.trained = prefs.getBoolean(KEY_TRAINED, false);
        m.lastMs = lastMs;
        m.curve = LearningCurve.parse(prefs.getString(KEY_CURVE, null));
        m.curveDue = UsageHistory.hasAccess(ctx)
                && (m.curve == null || Math.abs(System.currentTimeMillis() - m.curve.madeAtMs) > CURVE_MS);
        Snapshot h = home;
        m.next = h != null && SpotlightAccessibilityService.isEnabled() ? h.widgetApps : java.util.Collections.emptyMap();
        return m;
    }

    private static boolean measuringCurve; // guarded by the class lock, like curveDone
    private static Runnable curveDone;

    /**
     * Measures the learning curve again from Android's usage history. Only App info asks for it, when the saved
     * one is old: it takes seconds, on its own low-priority thread, so predictions never wait for it.
     * done runs on that thread once a new curve is saved; a later caller's replaces it.
     */
    public static synchronized void refreshCurve(Context context, Runnable done) {
        curveDone = done;
        if (measuringCurve) return;
        measuringCurve = true;
        Context ctx = context.getApplicationContext();
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            boolean saved = false;
            try {
                long t0 = System.nanoTime();
                LearningCurve c = LearningCurve.measure(UsageHistory.switches(ctx, HOME),
                        java.time.ZoneId.systemDefault(), System.currentTimeMillis());
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CURVE, c.serialize()).apply();
                saved = true;
                android.util.Log.i("SpotlightUsage", "learning curve from " + c.openings + " openings in "
                        + (System.nanoTime() - t0) / 1_000_000 + " ms");
            } catch (Throwable t) {
                DebugLog.e("usage", "learning curve failed", t);
            }
            Runnable then;
            synchronized (SwitchSuggestions.class) {
                measuringCurve = false;
                then = curveDone;
                curveDone = null;
            }
            if (saved && then != null) then.run();
        }, "spotlight-curve").start();
    }

    /** For the debug export: one line per place. */
    public static String metricsText(Context ctx) {
        Metrics m = metrics(ctx);
        StringBuilder sb = new StringBuilder("pairs ").append(m.pairs).append(", trained ").append(m.trained)
                .append(", last prediction ").append(m.lastMs).append(" ms\n");
        long today = java.time.LocalDate.now().toEpochDay();
        for (PredictionScore.Place p : PredictionScore.Place.values()) {
            int[] t = PredictionScore.total(m.scores, today, p);
            sb.append(p.label).append(": ").append(t[0]).append(" of ").append(t[1]).append('\n');
        }
        if (m.curve != null) sb.append("learning curve (openings; made at; model %; recents only %): ").append(m.curve.serialize()).append('\n');
        return sb.toString();
    }

    /** Changes when the local clock's hour does, also where the time zone is not a whole number of hours (India). */
    private static long epochHour() {
        long now = System.currentTimeMillis();
        return Math.floorDiv(now + java.util.TimeZone.getDefault().getOffset(now), 3_600_000L);
    }

    /** Worker thread. Same place, fresh data; skipped when a newer switch already replaced it. */
    private static void rebuild(Context ctx, Snapshot old) {
        if (snapshot != old) return;
        try {
            publish(ctx, predict(ctx, old.foreground, old.lastApp));
        } catch (Throwable t) {
            snapshot = null;
            DebugLog.e("usage", "switch prediction failed", t);
        }
    }

    private static void publish(Context ctx, Snapshot s) {
        snapshot = s;
        SearchIndex.dropResults(); // cached typed results carry the old bonuses
        if (HOME.equals(s.foreground)) {
            home = s;
            TimeAppsWidgetProvider.refresh(ctx);
            SearchIndex.IO.execute(() -> { // they read events: keep that off this thread
                AwayTimeWidgetProvider.refresh(ctx);
                AwayCompareWidgetProvider.refresh(ctx);
                DayWidgetProvider.refresh(ctx);
            });
        }
    }

    /** From the accessibility service, on the main thread. foreground may be home; lastApp and switchedFrom may be null. */
    public static void onForeground(Context context, String foreground, String lastApp, String switchedFrom) {
        if (switchedFrom == null && foreground.equals(requested)) return; // another screen of the same app
        requested = foreground;
        Context ctx = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                long t0 = System.nanoTime();
                Snapshot before = snapshot;
                learn(ctx, switchedFrom, lastApp);
                publish(ctx, predict(ctx, foreground, lastApp));
                lastMs = (System.nanoTime() - t0) / 1_000_000;
                android.util.Log.i("SpotlightUsage", "bubbles ready in " + lastMs + " ms");
                score(ctx, before, foreground, lastApp, switchedFrom); // last: the new prediction is already out
            } catch (Throwable t) {
                snapshot = null; // Quickball falls back to plain recents
                DebugLog.e("usage", "switch prediction failed", t);
            }
        });
    }

    /** Worker thread. Checks what was predicted before this switch against the app that was opened. */
    private static void score(Context ctx, Snapshot before, String foreground, String lastApp, String switchedFrom) {
        if (before == null || !foreground.equals(lastApp)) return; // nothing predicted, or not an app (home)
        boolean fromHome = HOME.equals(before.foreground), reopened = switchedFrom == null;
        if (reopened && !fromHome) return;
        List<String> bubbles = new ArrayList<>();
        for (String[] row : before.bubbles) bubbles.add(row[2]);
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Map<String, Integer> scores = TimeOfDayUsage.parse(prefs.getString(KEY_SCORES, ""));
        PredictionScore.record(scores, java.time.LocalDate.now().toEpochDay(), foreground, fromHome, reopened,
                bubbles, new ArrayList<>(before.searchBonus.keySet()), new ArrayList<>(before.widgetApps.keySet()));
        prefs.edit().putString(KEY_SCORES, TimeOfDayUsage.serialize(scores)).apply();
    }

    /** Forgets switches to or from apps that were uninstalled, and takes them out of the ready bubbles. */
    public static void dropUninstalled(Context context) {
        Context ctx = context.getApplicationContext();
        WORKER.execute(() -> {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            load(prefs);
            Map<String, Boolean> installed = new java.util.HashMap<>();
            if (SwitchPredictor.dropMissing(transitions,
                    pkg -> installed.computeIfAbsent(pkg, p -> RemovedApps.isInstalled(ctx, p)))) {
                prefs.edit().putString(KEY_TRANSITIONS, TimeOfDayUsage.serialize(transitions)).apply();
            }
            Snapshot s = snapshot;
            if (s != null) rebuild(ctx, s);
        });
    }

    private static void load(SharedPreferences prefs) {
        if (transitions == null) transitions = TimeOfDayUsage.parse(prefs.getString(KEY_TRANSITIONS, ""));
    }

    private static void learn(Context ctx, String from, String to) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        load(prefs);
        if (!prefs.getBoolean(KEY_TRAINED, false) && UsageHistory.hasAccess(ctx)) {
            // First training. The history already holds every live switch so far, so it replaces them.
            List<SwitchPredictor.Switch> past = UsageHistory.switches(ctx, HOME);
            if (!past.isEmpty()) {
                transitions = SwitchPredictor.train(past);
                prefs.edit().putString(KEY_TRANSITIONS, TimeOfDayUsage.serialize(transitions))
                        .putBoolean(KEY_TRAINED, true).apply();
                android.util.Log.i("SpotlightUsage", "trained on " + past.size() + " app openings, "
                        + transitions.size() + " pairs");
                return;
            }
        }
        if (from == null) return;
        SwitchPredictor.recordTransition(transitions, from, to);
        prefs.edit().putString(KEY_TRANSITIONS, TimeOfDayUsage.serialize(transitions)).apply();
    }

    private static Snapshot predict(Context ctx, String foreground, String lastApp) {
        List<RecentItems.Entry> rows = new ArrayList<>();
        List<String> recents = new ArrayList<>();
        for (RecentItems.Entry r : RecentItems.decode(
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RecentItems.PREF_KEY, ""))) {
            if (!r.isApp() || r.intentUri.isEmpty() || r.appPackage.isEmpty()) continue;
            rows.add(r);
            recents.add(r.appPackage);
        }
        if (!QuickballService.isEnabled(ctx)) { // then app switches are not added to recents: an old list, not recency
            recents.clear();
            if (lastApp != null) recents.add(lastApp);
        }
        String from = lastApp != null || recents.isEmpty() ? lastApp : recents.get(0); // just started: nothing seen yet
        Map<String, Integer> usage = UsageHistory.load(ctx);
        long day = java.time.LocalDate.now().toEpochDay();
        int hour = java.time.LocalTime.now().getHour();
        double[] weights = SwitchPredictor.weightsFor(SwitchPredictor.baseWeights(), SwitchPredictor.QUICKBALL);
        Set<String> skip = new HashSet<>();
        skip.add(ctx.getPackageName());
        skip.add(foreground);
        while (true) {
            SwitchPredictor.Candidates c = SwitchPredictor.candidates(recents, transitions, from, usage, day, hour, skip);
            List<String[]> out = new ArrayList<>();
            boolean complete = true;
            for (int i : c.bubbles(weights, BUBBLES)) {
                String pkg = c.apps.get(i);
                String[] row = row(ctx, pkg, rows);
                if (row != null) out.add(row);
                else complete = !skip.add(pkg); // uninstalled: pick again without it
            }
            if (complete) {
                return new Snapshot(foreground, lastApp, out, c.bonuses(SwitchPredictor.weightsFor(
                        SwitchPredictor.baseWeights(), SwitchPredictor.EMPTY_SEARCH), MAX_SEARCH_BONUS),
                        c.bonuses(SwitchPredictor.weightsFor(
                                SwitchPredictor.baseWeights(), SwitchPredictor.WIDGET), 100, SwitchPredictor.HIDDEN));
            }
        }
    }

    /** {title, badge, package, intent}, as saved in the recents when it is there; null when the app can't be opened. */
    private static String[] row(Context ctx, String pkg, List<RecentItems.Entry> rows) {
        PackageManager pm = ctx.getPackageManager();
        Intent launch = pm.getLaunchIntentForPackage(pkg);
        if (launch == null) return null;
        for (RecentItems.Entry r : rows) {
            if (r.appPackage.equals(pkg)) return new String[]{r.title, r.badge, pkg, r.intentUri};
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            String label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            return new String[]{label, "App", pkg, launch.toUri(Intent.URI_INTENT_SCHEME)};
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }
}
