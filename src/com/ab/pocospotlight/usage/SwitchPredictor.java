package com.ab.pocospotlight.usage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Predicts the next app from four signals, each 0..1: how recently it was used, how often it follows the
 * app being left, how much it is used around this hour, and how much it is used overall. The score is
 * their weighted sum. Pure Java so it can be tested on the JVM.
 */
public final class SwitchPredictor {

    public static final int RECENCY = 0, TRANSITION = 1, TIME = 2, FREQUENCY = 3, FEATURES = 4;
    public static final int MAX_RECENTS = 15;
    private static final int TIME_CANDIDATES = 20, TRANSITION_CANDIDATES = 5;
    private static final int SMOOTHING = 5;    // one past switch must not look like a certainty
    private static final int FROM_CAP = 60;    // when an app's outgoing total passes this, halve it: old habits fade

    private SwitchPredictor() {}

    // All arrays below: recency, transition, time, frequency.
    private static final double[] BASE = {2.0, 3.0, 0.35, 0.4};
    // What the user wants each place to favour, as multipliers of the base weights. Training never changes these.
    public static final double[] QUICKBALL = {1, 1, 0, 0};
    public static final double[] EMPTY_SEARCH = {1.25, 1.2, 1.5, 1.5};
    public static final double[] WIDGET = {1.25, 1, 2, 1};
    /** Never shown in the widget or Quickball: the phone's built-in Security app. Training and search still see it. */
    public static final Set<String> HIDDEN = Collections.singleton("com.miui.securitycenter");

    /** The shared weights that training updates, tuned with SwitchReplay on real app switches. */
    public static double[] baseWeights() {
        return BASE.clone();
    }

    /** Weights to score with in one place: the current base weights times that place's priorities. */
    public static double[] weightsFor(double[] base, double[] priorities) {
        double[] w = new double[FEATURES];
        for (int i = 0; i < FEATURES; i++) w[i] = base[i] * priorities[i];
        return w;
    }

    /** Apps that could come next, with the features of each. Recent apps come first, newest first. */
    public static final class Candidates {
        public final List<String> apps;
        final double[][] x;
        final int recentCount;

        Candidates(List<String> apps, double[][] x, int recentCount) {
            this.apps = apps;
            this.x = x;
            this.recentCount = recentCount;
        }

        /** Indexes of the n best apps, best first, leaving out index skip (-1 = none). Ties keep recency order. */
        List<Integer> top(double[] w, int n, int skip) {
            double[] s = new double[x.length];
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < x.length; i++) {
                s[i] = score(w, x[i]);
                if (i != skip) order.add(i);
            }
            order.sort((a, b) -> Double.compare(s[b], s[a]));
            return order.size() > n ? new ArrayList<>(order.subList(0, n)) : order;
        }

        /** Every candidate, best first, with a bonus from max (the best) down to 0 in proportion to its score. */
        public Map<String, Integer> bonuses(double[] w, int max) {
            return bonuses(w, max, Collections.emptySet());
        }

        /** The same without the apps in hidden; the best app left gets max. */
        public Map<String, Integer> bonuses(double[] w, int max, Set<String> hidden) {
            Map<String, Integer> out = new java.util.LinkedHashMap<>();
            double best = 0;
            for (int i : top(w, x.length, -1)) {
                if (hidden.contains(apps.get(i))) continue;
                double s = score(w, x[i]);
                best = Math.max(best, s);
                out.put(apps.get(i), best > 0 ? (int) Math.round(max * s / best) : 0);
            }
            return out;
        }

        /** Same answer as top(w, n, skip).contains(i), without sorting. */
        boolean inTop(double[] w, int n, int skip, int i) {
            if (i == skip) return false;
            double mine = score(w, x[i]);
            int better = 0;
            for (int k = 0; k < x.length; k++) {
                if (k == i || k == skip) continue;
                double s = score(w, x[k]);
                if ((s > mine || s == mine && k < i) && ++better >= n) return false;
            }
            return true;
        }

        /** Quickball's bubbles: the most recent app is always first, then the best others in recency order. HIDDEN apps are left out. */
        List<Integer> bubbles(double[] w, int n) {
            int first = 0;
            while (first < recentCount && HIDDEN.contains(apps.get(first))) first++;
            boolean hasRecent = first < recentCount;
            List<Integer> out = top(w, x.length, hasRecent ? first : -1);
            out.removeIf(i -> HIDDEN.contains(apps.get(i)));
            int room = hasRecent ? n - 1 : n;
            if (out.size() > room) out.subList(room, out.size()).clear();
            if (!hasRecent) return out;
            Collections.sort(out);
            out.add(0, first);
            return out;
        }
    }

    static double score(double[] w, double[] x) {
        double s = 0;
        for (int i = 0; i < FEATURES; i++) s += w[i] * x[i];
        return s;
    }

    /**
     * recents: newest first. from: the app being left, may be null. skip: apps to leave out, such as the one on screen.
     * usage: TimeOfDayUsage map (live opens plus usage history).
     */
    public static Candidates candidates(List<String> recents, Map<String, Integer> transitions, String from,
                                        Map<String, Integer> usage, long epochDay, int hour, Set<String> skip) {
        Set<String> names = new LinkedHashSet<>();
        for (String r : recents) {
            if (names.size() >= MAX_RECENTS) break;
            if (!skip.contains(r)) names.add(r);
        }
        int recentCount = names.size();

        Map<String, Integer> next = new HashMap<>();
        int total = 0;
        String prefix = from + "=>";
        for (Map.Entry<String, Integer> e : transitions.entrySet()) {
            if (from == null || !e.getKey().startsWith(prefix)) continue;
            next.put(e.getKey().substring(prefix.length()), e.getValue());
            total += e.getValue();
        }
        List<Map.Entry<String, Integer>> byCount = new ArrayList<>(next.entrySet());
        byCount.sort((a, b) -> b.getValue() != a.getValue().intValue()
                ? Integer.compare(b.getValue(), a.getValue()) : a.getKey().compareTo(b.getKey()));
        for (int i = 0; i < Math.min(TRANSITION_CANDIDATES, byCount.size()); i++) {
            if (!skip.contains(byCount.get(i).getKey())) names.add(byCount.get(i).getKey());
        }
        Map<String, Integer> now = TimeOfDayUsage.scored(usage, epochDay, hour, TIME_CANDIDATES, skip);
        names.addAll(now.keySet());

        Map<String, Integer> allDay = TimeOfDayUsage.allDay(usage);
        int maxNow = 1, maxAll = 1;
        for (int v : now.values()) maxNow = Math.max(maxNow, v);
        for (int v : allDay.values()) maxAll = Math.max(maxAll, v);

        List<String> apps = new ArrayList<>(names);
        double[][] x = new double[apps.size()][];
        for (int i = 0; i < x.length; i++) {
            String app = apps.get(i);
            x[i] = new double[]{
                    i < recentCount ? 1.0 / (1 + i) : 0,
                    next.getOrDefault(app, 0) / (double) (total + SMOOTHING),
                    now.getOrDefault(app, 0) / (double) maxNow,
                    Math.log1p(allDay.getOrDefault(app, 0)) / Math.log1p(maxAll)};
        }
        return new Candidates(apps, x, recentCount);
    }

    /** One app coming to the front. The same app twice in a row means it was reopened from home. */
    public static final class Switch {
        final String pkg;
        final long start;
        long end;
        final boolean viaHome;

        Switch(String pkg, long start, boolean viaHome) {
            this.pkg = pkg;
            this.start = start;
            this.viaHome = viaHome;
        }
    }

    /** Usage events to switches. Packages that are neither home nor launchable (dialogs, system UI) are ignored. */
    public static List<Switch> switches(List<WellbeingStats.Event> events, String home, Set<String> launchable) {
        List<Switch> out = new ArrayList<>();
        Switch cur = null;
        boolean viaHome = false;
        for (WellbeingStats.Event e : events) {
            if (e.type == WellbeingStats.SCREEN_OFF || e.type == WellbeingStats.BG && cur != null && cur.pkg.equals(e.pkg)) {
                if (cur != null && cur.end == 0) cur.end = e.ts;
            } else if (e.type == WellbeingStats.FG && e.pkg.equals(home)) {
                if (cur != null && cur.end == 0) cur.end = e.ts;
                viaHome = true;
            } else if (e.type == WellbeingStats.FG && launchable.contains(e.pkg)) {
                if (cur != null && !viaHome && cur.pkg.equals(e.pkg)) {
                    cur.end = 0; // another screen of the same app
                    continue;
                }
                if (cur != null && cur.end == 0) cur.end = e.ts;
                cur = new Switch(e.pkg, e.ts, viaHome);
                out.add(cur);
                viaHome = false;
            }
        }
        if (cur != null && cur.end == 0) cur.end = cur.start;
        return out;
    }

    /** Transition counts learned from past switches, oldest first. */
    public static Map<String, Integer> train(List<Switch> switches) {
        Map<String, Integer> out = new HashMap<>();
        String prev = null;
        for (Switch s : switches) {
            recordTransition(out, prev, s.pkg);
            prev = s.pkg;
        }
        return out;
    }

    /**
     * Widget order for the best apps, best first, in rows of perRow: the first row holds the best ones, and an app
     * that stays in its row keeps its place, so icons don't jump around. before: the order shown until now.
     */
    public static List<String> keepPlaces(List<String> before, List<String> best, int perRow) {
        List<String> out = new ArrayList<>();
        for (int start = 0; start < best.size(); start += perRow) {
            List<String> row = best.subList(start, Math.min(start + perRow, best.size()));
            String[] placed = new String[row.size()];
            List<String> rest = new ArrayList<>();
            for (String app : row) {
                int old = before.indexOf(app) - start;
                if (old >= 0 && old < placed.length) placed[old] = app;
                else rest.add(app);
            }
            for (int i = 0, r = 0; i < placed.length; i++) out.add(placed[i] != null ? placed[i] : rest.get(r++));
        }
        return out;
    }

    /** Drops every pair with an app that is not installed; true when something was dropped. */
    public static boolean dropMissing(Map<String, Integer> transitions, java.util.function.Predicate<String> installed) {
        return transitions.keySet().removeIf(pair -> {
            for (String pkg : pair.split("=>")) if (!installed.test(pkg)) return true;
            return false;
        });
    }

    /** Counts one switch between two different apps. */
    public static void recordTransition(Map<String, Integer> transitions, String from, String to) {
        if (from == null || to == null || from.equals(to)) return;
        String prefix = from + "=>";
        transitions.merge(prefix + to, 1, Integer::sum);
        int total = 0;
        for (Map.Entry<String, Integer> e : transitions.entrySet()) {
            if (e.getKey().startsWith(prefix)) total += e.getValue();
        }
        if (total <= FROM_CAP) return;
        transitions.replaceAll((k, v) -> k.startsWith(prefix) ? v / 2 : v);
        transitions.values().removeIf(v -> v == 0);
    }
}
