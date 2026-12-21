package com.ab.pocospotlight.usage;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Replays past app switches in order: at each one it predicts from earlier data only, then compares with the
 * app that was opened. Weights are tuned on the first 70% and every number is measured on the last 30%.
 * The report holds totals only, no app names. A development tool, not part of the app. Input from a phone:
 *   adb shell dumpsys usagestats file 0 daily     (keep ACTIVITY_RESUMED, ACTIVITY_PAUSED, SCREEN_NON_INTERACTIVE)
 *     as lines of: time in ms, tab, event type, tab, package
 *   adb shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER
 *     as lines of: package
 * Arguments: events file, launchable-packages file, home package, time zone.
 */
public final class SwitchReplay {

    private static final double TRAIN_SHARE = 0.7;
    private static final double[][] RATES = {{0.02, 0.005}, {0.05, 0.005}, {0.05, 0.01}, {0.2, 0.01}, {0.2, 0.05}};

    private SwitchReplay() {}

    /** One app coming to the front. The same app twice in a row means it was reopened from home. */
    static final class Switch {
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

    /** What was known just before a switch, and what was opened (chosen = -1: not even a candidate). */
    static final class Case {
        final SwitchPredictor.Candidates c;
        final int chosen;
        final boolean viaHome, reopened;
        final int timeRank; // place of the opened app in today's time-of-day list, 99 = not in it

        Case(SwitchPredictor.Candidates c, int chosen, boolean viaHome, boolean reopened, int timeRank) {
            this.c = c;
            this.chosen = chosen;
            this.viaHome = viaHome;
            this.reopened = reopened;
            this.timeRank = timeRank;
        }
    }

    /** Usage events to switches. Packages that are neither home nor launchable (dialogs, system UI) are ignored. */
    static List<Switch> switches(List<WellbeingStats.Event> events, String home, Set<String> launchable) {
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

    static List<Case> cases(List<Switch> switches, ZoneId zone) {
        List<Case> out = new ArrayList<>();
        List<String> recents = new ArrayList<>();
        Map<String, Integer> transitions = new HashMap<>(), live = new HashMap<>(), base = new HashMap<>();
        Switch prev = null;
        for (Switch s : switches) {
            ZonedDateTime t = Instant.ofEpochMilli(s.start).atZone(zone);
            long day = t.toLocalDate().toEpochDay();
            if (prev != null) {
                Map<String, Integer> usage = TimeOfDayUsage.combine(live, base);
                String onScreen = s.viaHome ? null : prev.pkg;
                SwitchPredictor.Candidates c = SwitchPredictor.candidates(recents, transitions, prev.pkg, usage,
                        day, t.getHour(), onScreen);
                int timeRank = TimeOfDayUsage.top(usage, day, t.getHour(), 20, null).indexOf(s.pkg);
                out.add(new Case(c, c.apps.indexOf(s.pkg), s.viaHome, prev.pkg.equals(s.pkg), timeRank < 0 ? 99 : timeRank));
                SwitchPredictor.recordTransition(transitions, prev.pkg, s.pkg);
            }
            recents.remove(s.pkg);
            recents.add(0, s.pkg);
            TimeOfDayUsage.record(live, day, t.getHour(), s.pkg);
            TimeOfDayUsage.addForeground(base, s.start, Math.min(s.end, s.start + WellbeingStats.MAX_SESSION_MS), s.pkg, zone);
            prev = s;
        }
        return out;
    }

    /** Where a prediction is shown: which switches count there, today's rule, and the predicted rule. */
    enum Place {
        QUICKBALL(5, SwitchPredictor.QUICKBALL), SEARCH_3(3, SwitchPredictor.EMPTY_SEARCH), SEARCH_6(6, SwitchPredictor.EMPTY_SEARCH),
        WIDGET_5(5, SwitchPredictor.WIDGET), WIDGET_10(10, SwitchPredictor.WIDGET);

        final int slots;
        final double[] priorities;

        Place(int slots, double[] priorities) {
            this.slots = slots;
            this.priorities = priorities;
        }

        boolean counts(Case c) {
            if (this == WIDGET_5 || this == WIDGET_10) return c.viaHome;
            return !c.reopened;
        }

        boolean hitToday(Case c) {
            if (this == QUICKBALL) return c.chosen >= 0 && c.chosen < Math.min(slots, c.c.recentCount);
            return c.timeRank < slots;
        }

        /** base: the shared weights; this place's priorities are applied on top. */
        boolean hit(Case c, double[] base) {
            if (c.chosen < 0) return false;
            double[] w = SwitchPredictor.weightsFor(base, priorities);
            if (this == QUICKBALL && c.c.recentCount > 0) return c.chosen == 0 || c.c.inTop(w, slots - 1, 0, c.chosen);
            return c.c.inTop(w, slots, -1, c.chosen);
        }
    }

    static int hits(List<Case> cases, Place place, double[] w) {
        int n = 0;
        for (Case c : cases) if (place.counts(c) && (w == null ? place.hitToday(c) : place.hit(c, w))) n++;
        return n;
    }

    private static final Place[] TUNED_FOR = {Place.QUICKBALL, Place.SEARCH_3, Place.WIDGET_5, Place.WIDGET_10};

    static int counted(List<Case> cases, Place place) {
        int n = 0;
        for (Case c : cases) if (place.counts(c)) n++;
        return n;
    }

    /** Base weights with the best average hit rate over the places, each with its priorities; the app's own win ties. */
    static double[] tune(List<Case> cases) {
        double[] best = SwitchPredictor.baseWeights();
        double bestRate = averageRate(cases, best);
        for (double r : new double[]{0.5, 1, 2}) {
            for (double tr : new double[]{0.75, 1.5, 3}) {
                for (double ti : new double[]{0, 0.35, 0.7, 1.4}) {
                    for (double f : new double[]{0, 0.2, 0.4, 0.8}) {
                        double[] w = {r, tr, ti, f};
                        double rate = averageRate(cases, w);
                        if (rate > bestRate) {
                            bestRate = rate;
                            best = w;
                        }
                    }
                }
            }
        }
        return best;
    }

    private static double averageRate(List<Case> cases, double[] base) {
        double sum = 0;
        for (Place p : TUNED_FOR) sum += hits(cases, p, base) / (double) Math.max(1, counted(cases, p));
        return sum;
    }

    static final class Learned {
        double[] base;
        final int[] hits = new int[Place.values().length];
        double rate; // sum over the tuned places
    }

    /**
     * Runs the learner over the cases, judging each one in every place before learning from it. It scores with
     * the base weights alone, so a place's priorities never leak into what is learned.
     */
    static Learned learn(List<Case> cases, double[] start, double rate, double decay, int countFrom) {
        Learned l = new Learned();
        l.base = start;
        for (int i = 0; i < cases.size(); i++) {
            Case c = cases.get(i);
            if (i >= countFrom) {
                for (Place p : Place.values()) if (p.counts(c) && p.hit(c, l.base)) l.hits[p.ordinal()]++;
            }
            if (c.chosen < 0 || c.reopened) continue;
            // The most recent app has a fixed bubble, so it says nothing about the weights.
            List<Integer> shown = c.chosen == 0 ? new ArrayList<>() : c.c.top(l.base, 4, 0);
            shown.remove((Integer) c.chosen);
            double[][] others = new double[shown.size()][];
            for (int k = 0; k < others.length; k++) others[k] = c.c.x[shown.get(k)];
            l.base = PairwiseRanker.update(l.base, start, c.c.x[c.chosen], others, rate, decay);
        }
        List<Case> judged = cases.subList(countFrom, cases.size());
        for (Place p : TUNED_FOR) l.rate += l.hits[p.ordinal()] / (double) Math.max(1, counted(judged, p));
        return l;
    }

    public static String report(List<WellbeingStats.Event> events, String home, Set<String> launchable, ZoneId zone) {
        List<Switch> switches = switches(events, home, launchable);
        if (switches.size() < 20) return "Not enough app switches: " + switches.size() + "\n";
        List<Case> all = cases(switches, zone);
        int split = (int) (all.size() * TRAIN_SHARE);
        List<Case> train = all.subList(0, split), test = all.subList(split, all.size());
        double days = (switches.get(switches.size() - 1).start - switches.get(0).start) / 86_400_000.0;
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "%d switches over %.1f days; tuned on the first %d, measured on the last %d\n",
                switches.size(), days, train.size(), test.size()));
        double[] app = SwitchPredictor.baseWeights(), tuned = tune(train);
        Learned best = null;
        double[] bestRate = null;
        for (double[] r : RATES) {
            Learned l = learn(train, app, r[0], r[1], 0);
            if (best == null || l.rate > best.rate) {
                best = l;
                bestRate = r;
            }
        }
        Learned learned = learn(all, app, bestRate[0], bestRate[1], split);
        sb.append("Base weights: app ").append(text(app)).append(", retuned ").append(text(tuned))
                .append(", learned ").append(text(learned.base)).append(" at rate ").append(bestRate[0]).append('/').append(bestRate[1]).append('\n');
        for (Place p : Place.values()) {
            int n = counted(test, p);
            sb.append(p).append(" (").append(n).append(" measured)\n");
            if (n == 0) continue;
            line(sb, "today", hits(test, p, null), n, null);
            line(sb, "app's weights", hits(test, p, app), n, SwitchPredictor.weightsFor(app, p.priorities));
            line(sb, "retuned", hits(test, p, tuned), n, SwitchPredictor.weightsFor(tuned, p.priorities));
            line(sb, "learning", learned.hits[p.ordinal()], n, SwitchPredictor.weightsFor(learned.base, p.priorities));
        }
        return sb.toString();
    }

    public static void main(String[] args) throws java.io.IOException {
        List<WellbeingStats.Event> events = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get(args[0]))) {
            String[] p = line.split("\t");
            int type = p[1].equals("ACTIVITY_RESUMED") ? WellbeingStats.FG
                    : p[1].equals("ACTIVITY_PAUSED") ? WellbeingStats.BG : WellbeingStats.SCREEN_OFF;
            events.add(new WellbeingStats.Event(type, Long.parseLong(p[0]), p[2]));
        }
        Set<String> launchable = new HashSet<>(Files.readAllLines(Paths.get(args[1])));
        launchable.remove("com.ab.pocospotlight");
        System.out.print(report(events, args[2], launchable, ZoneId.of(args[3])));
    }

    private static void line(StringBuilder sb, String name, int hits, int n, double[] w) {
        sb.append(String.format(Locale.US, "  %-20s %5.1f%%", name, 100.0 * hits / n));
        if (w != null) sb.append("  ").append(text(w));
        sb.append('\n');
    }

    private static String text(double[] w) {
        return String.format(Locale.US, "[%.2f %.2f %.2f %.2f]", w[0], w[1], w[2], w[3]);
    }
}
