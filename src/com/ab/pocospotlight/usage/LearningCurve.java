package com.ab.pocospotlight.usage;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How prediction gets better with experience: past app openings are replayed in order by a model that starts
 * knowing nothing, and each one is predicted from the openings before it only. The base weights are fixed, so
 * what improves is what it has counted: which app follows which, and when apps are used. It only measures.
 * Holds percentages, never app names. Pure Java so it can be tested on the JVM.
 */
public final class LearningCurve {

    public static final int POINTS = 10;          // must fit in PredictionScore.KEEP_DAYS, see measure
    public static final int MIN_OPENINGS = 300;   // fewer make each point mostly luck

    /** Openings replayed; 0 when there were fewer than MIN_OPENINGS, and then the arrays are empty. */
    public final int openings;
    public final long madeAtMs;
    /** Hit rate in % for each equal share of the openings, oldest first; -1 = nothing to measure there. */
    public final float[] model;
    /** The same openings with the most recent apps as the prediction: what you get without learning. */
    public final float[] recentsOnly;

    LearningCurve(int openings, long madeAtMs, float[] model, float[] recentsOnly) {
        this.openings = openings;
        this.madeAtMs = madeAtMs;
        this.model = model;
        this.recentsOnly = recentsOnly;
    }

    /** One opening in a replay, with the candidates as they were just before it. */
    interface Step {
        void at(SwitchPredictor.Candidates c, SwitchPredictor.Switch opened, boolean reopened,
                Map<String, Integer> usage, long epochDay, int hour);
    }

    /** Calls step for every opening but the first, always before learning from that opening. */
    static void replay(List<SwitchPredictor.Switch> switches, ZoneId zone, Step step) {
        List<String> recents = new ArrayList<>();
        Map<String, Integer> transitions = new HashMap<>(), live = new HashMap<>(), base = new HashMap<>();
        SwitchPredictor.Switch prev = null;
        for (SwitchPredictor.Switch s : switches) {
            ZonedDateTime t = Instant.ofEpochMilli(s.start).atZone(zone);
            long day = t.toLocalDate().toEpochDay();
            if (prev != null) {
                Map<String, Integer> usage = TimeOfDayUsage.combine(live, base);
                Set<String> onScreen = s.viaHome ? Collections.emptySet() : Collections.singleton(prev.pkg);
                step.at(SwitchPredictor.candidates(recents, transitions, prev.pkg, usage, day, t.getHour(), onScreen),
                        s, prev.pkg.equals(s.pkg), usage, day, t.getHour());
                SwitchPredictor.recordTransition(transitions, prev.pkg, s.pkg);
            }
            recents.remove(s.pkg);
            recents.add(0, s.pkg);
            TimeOfDayUsage.record(live, day, t.getHour(), s.pkg);
            TimeOfDayUsage.addForeground(base, s.start, Math.min(s.end, s.start + WellbeingStats.MAX_SESSION_MS), s.pkg, zone);
            prev = s;
        }
    }

    /** switches: oldest first. Takes seconds for a week of use, so keep it off the main thread. */
    public static LearningCurve measure(List<SwitchPredictor.Switch> switches, ZoneId zone, long nowMs) {
        int n = switches.size() - 1; // the first has nothing before it
        if (n < MIN_OPENINGS) return new LearningCurve(0, nowMs, new float[0], new float[0]);
        double[] base = SwitchPredictor.baseWeights();
        double[] ball = SwitchPredictor.weightsFor(base, SwitchPredictor.QUICKBALL);
        double[] search = SwitchPredictor.weightsFor(base, SwitchPredictor.EMPTY_SEARCH);
        double[] widget = SwitchPredictor.weightsFor(base, SwitchPredictor.WIDGET);
        // Counted by PredictionScore, so the rules are those of the live numbers; the point takes the place of the day.
        Map<String, Integer> learned = new HashMap<>(), plain = new HashMap<>();
        int[] done = {0};
        replay(switches, zone, (c, s, reopened, usage, day, hour) -> {
            int point = (int) ((long) done[0]++ * POINTS / n);
            PredictionScore.record(learned, point, s.pkg, s.viaHome, reopened, names(c, c.bubbles(ball, 5)),
                    names(c, c.top(search, c.apps.size(), -1)), visible(names(c, c.top(widget, c.apps.size(), -1))));
            List<String> recent = c.apps.subList(0, c.recentCount);
            PredictionScore.record(plain, point, s.pkg, s.viaHome, reopened, visible(recent), recent, visible(recent));
        });
        float[] model = new float[POINTS], recentsOnly = new float[POINTS];
        for (int i = 0; i < POINTS; i++) {
            model[i] = PredictionScore.average(learned, i);
            recentsOnly[i] = PredictionScore.average(plain, i);
        }
        return new LearningCurve(n, nowMs, model, recentsOnly);
    }

    private static List<String> names(SwitchPredictor.Candidates c, List<Integer> order) {
        List<String> out = new ArrayList<>(order.size());
        for (int i : order) out.add(c.apps.get(i));
        return out;
    }

    /** Without the apps that Quickball and the widget never show. */
    private static List<String> visible(List<String> apps) {
        List<String> out = new ArrayList<>(apps);
        out.removeAll(SwitchPredictor.HIDDEN);
        return out;
    }

    /** Openings the model had learned from by the end of point i. */
    public int openingsAt(int i) {
        return (int) ((long) openings * (i + 1) / POINTS);
    }

    /** Mean of the later half, where the model has settled; -1 when nothing was measured there. */
    public static float settled(float[] points) {
        float sum = 0;
        int n = 0;
        for (int i = points.length / 2; i < points.length; i++) {
            if (points[i] < 0) continue;
            sum += points[i];
            n++;
        }
        return n == 0 ? -1 : sum / n;
    }

    public String serialize() {
        return openings + ";" + madeAtMs + ";" + join(model) + ";" + join(recentsOnly);
    }

    /** null when there is none, or it is damaged. */
    public static LearningCurve parse(String raw) {
        if (raw == null) return null;
        String[] p = raw.split(";", -1);
        try {
            LearningCurve c = new LearningCurve(Integer.parseInt(p[0]), Long.parseLong(p[1]), floats(p[2]), floats(p[3]));
            int want = c.openings == 0 ? 0 : POINTS;
            return c.model.length == want && c.recentsOnly.length == want ? c : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String join(float[] a) {
        StringBuilder sb = new StringBuilder();
        for (float v : a) sb.append(sb.length() > 0 ? "," : "").append(Math.round(v * 10) / 10f);
        return sb.toString();
    }

    private static float[] floats(String s) {
        if (s.isEmpty()) return new float[0];
        String[] p = s.split(",");
        float[] out = new float[p.length];
        for (int i = 0; i < p.length; i++) out[i] = Float.parseFloat(p[i]);
        return out;
    }
}
