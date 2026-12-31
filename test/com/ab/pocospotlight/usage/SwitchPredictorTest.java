package com.ab.pocospotlight.usage;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Plain-JVM self-check for SwitchPredictor: features, bubble order, transition counts, and the learner's update. */
public class SwitchPredictorTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final Map<String, Integer> NONE = Collections.emptyMap();
    private static final double[] W =
            SwitchPredictor.weightsFor(SwitchPredictor.baseWeights(), SwitchPredictor.QUICKBALL);

    public static void main(String[] args) {
        List<String> recents = Arrays.asList("a", "b", "c", "d", "e", "f", "g");

        // Nothing learned: Quickball shows exactly today's order, without the app on screen.
        SwitchPredictor.Candidates c = SwitchPredictor.candidates(recents, NONE, "a", NONE, 20000, 9, Collections.singleton("a"));
        check("app on screen left out", c.apps.contains("a"), false);
        check("no data = recency order", c.bubbles(W, 5), Arrays.asList(0, 1, 2, 3, 4));
        check("second app is most recent", c.apps.get(0), "b");
        check("nothing at all", SwitchPredictor.candidates(Collections.emptyList(), NONE, null, NONE, 20000, 9, Collections.emptySet())
                .bubbles(W, 5).size(), 0);

        // A strong transition brings in an app recency would miss; the previous app stays first.
        Map<String, Integer> t = new HashMap<>();
        for (int i = 0; i < 15; i++) SwitchPredictor.recordTransition(t, "a", "g");
        c = SwitchPredictor.candidates(recents, t, "a", NONE, 20000, 9, Collections.singleton("a"));
        check("transition share is smoothed", c.x[c.apps.indexOf("g")][SwitchPredictor.TRANSITION], 0.75);
        check("transition app shown last, rest in recency order", c.bubbles(W, 5), Arrays.asList(0, 1, 2, 3, 5));
        check("from another app it does not count",
                SwitchPredictor.candidates(recents, t, "b", NONE, 20000, 9, Collections.singleton("b")).bubbles(W, 5), Arrays.asList(0, 1, 2, 3, 4));

        // An app outside the recents can still be suggested.
        SwitchPredictor.recordTransition(t, "z", "new");
        check("transition target is a candidate",
                SwitchPredictor.candidates(recents, t, "z", NONE, 20000, 9, Collections.singleton("z")).apps.contains("new"), true);

        // Time of day and overall use, scaled to the biggest.
        Map<String, Integer> usage = new HashMap<>();
        usage.put("9|b", 10);
        usage.put("20|c", 10);
        c = SwitchPredictor.candidates(recents, NONE, "a", usage, 20000, 9, Collections.singleton("a"));
        check("used now", c.x[c.apps.indexOf("b")][SwitchPredictor.TIME], 1.0);
        check("used at another hour", c.x[c.apps.indexOf("c")][SwitchPredictor.TIME], 0.0);
        check("overall use", c.x[c.apps.indexOf("c")][SwitchPredictor.FREQUENCY], 1.0);

        // The widget follows the hour: the hour's top app passes even the last app used, but only at its hour.
        double[] atHome = SwitchPredictor.weightsFor(SwitchPredictor.baseWeights(), SwitchPredictor.WIDGET);
        Map<String, Integer> habits = new HashMap<>();
        for (String app : recents) habits.put("14|" + app, 10); // all used equally over the day
        habits.put("9|g", 10);
        habits.put("20|f", 10);
        check("hour app first at its hour", SwitchPredictor.candidates(recents, NONE, null, habits, 20000, 9, Collections.emptySet())
                .top(atHome, 2, -1), Arrays.asList(6, 0));
        check("another hour, another app", SwitchPredictor.candidates(recents, NONE, null, habits, 20000, 20, Collections.emptySet())
                .top(atHome, 2, -1), Arrays.asList(5, 0));

        // Priorities are relative: after any update of the base weights each place keeps the same multipliers.
        double[] base = SwitchPredictor.baseWeights();
        double[] updated = PairwiseRanker.update(base, base, new double[]{0, 0.9, 0.9, 0}, new double[][]{{0.9, 0, 0, 0.9}}, 0.2, 0.005);
        check("update moved the base", updated[1] != base[1] || updated[2] != base[2], true);
        check("app's base weights untouched", Arrays.toString(SwitchPredictor.baseWeights()), Arrays.toString(base));
        for (double[] place : new double[][]{SwitchPredictor.QUICKBALL, SwitchPredictor.EMPTY_SEARCH, SwitchPredictor.WIDGET}) {
            double[] w = SwitchPredictor.weightsFor(updated, place);
            for (int i = 0; i < w.length; i++) check("same multiplier " + i, Math.abs(w[i] / updated[i] - place[i]) < 1e-9, true);
        }
        check("Quickball ignores time and frequency", W[SwitchPredictor.TIME] + W[SwitchPredictor.FREQUENCY], 0.0);

        for (int i = 0; i < c.apps.size(); i++) {
            check("inTop agrees with top " + i, c.inTop(W, 3, 0, i), c.top(W, 3, 0).contains(i));
        }

        // Transition counts: no self-switches; halving keeps the order and drops nothing big.
        t.clear();
        SwitchPredictor.recordTransition(t, "a", "a");
        SwitchPredictor.recordTransition(t, null, "a");
        check("not a switch", t.size(), 0);
        for (int i = 0; i < 40; i++) SwitchPredictor.recordTransition(t, "a", "b");
        SwitchPredictor.recordTransition(t, "c", "b");
        for (int i = 0; i < 21; i++) SwitchPredictor.recordTransition(t, "a", "c");
        check("halved: b", t.get("a=>b"), 20);
        check("halved: c", t.get("a=>c"), 10);
        check("other apps untouched", t.get("c=>b"), 1);

        // Learner (replay only): skipping #0 for #2 again and again lifts #2 above it.
        double[] top = {1, 0, 0, 1}, second = {0.5, 0, 0, 0.5}, picked = {0.2, 0.6, 0, 0};
        double[] start = {1, 1.5, 0.7, 0.4}, w = start;
        for (int i = 0; i < 300; i++) w = PairwiseRanker.update(w, start, picked, new double[][]{top, second}, 0.2, 0.005);
        check("transition weight up", w[SwitchPredictor.TRANSITION] > start[SwitchPredictor.TRANSITION], true);
        check("picked app promoted", SwitchPredictor.score(w, picked) > SwitchPredictor.score(w, top), true);
        for (int i = 0; i < 2000; i++) w = PairwiseRanker.update(w, start, top, new double[0][], 0.2, 0.005);
        check("pulled back to the start", Math.abs(w[1] - start[1]) < 0.01, true);

        SwitchPredictor.Candidates three = new SwitchPredictor.Candidates(java.util.Arrays.asList("low", "none", "best"),
                new double[][]{{0.5, 0, 0, 0}, {0, 0, 0, 0}, {1, 0, 0, 0}}, 0);
        check("search bonus: best first, in proportion", three.bonuses(new double[]{2, 3, 1, 1}, 40).toString(),
                "{best=40, low=20, none=0}");

        // The Security app is left out of the widget and Quickball, and the next best app takes its place.
        String security = "com.miui.securitycenter";
        List<String> withSecurity = Arrays.asList(security, "chat", "mail");
        SwitchPredictor.Candidates sec = SwitchPredictor.candidates(withSecurity, NONE, null, NONE, 20000, 9, Collections.emptySet());
        double[] widget = SwitchPredictor.weightsFor(SwitchPredictor.baseWeights(), SwitchPredictor.WIDGET);
        check("no Security app in the widget", sec.bonuses(widget, 100, SwitchPredictor.HIDDEN).toString(), "{chat=100, mail=67}");
        check("search still gets it", sec.bonuses(widget, 40).containsKey(security), true);
        check("no Security app in Quickball, most recent other app first", sec.bubbles(W, 5), Arrays.asList(1, 2));
        c = SwitchPredictor.candidates(Arrays.asList("a", "b", security, "c", "d", "e", "f"), NONE, null, NONE, 20000, 9, Collections.emptySet());
        check("Quickball still has five", c.bubbles(W, 5), Arrays.asList(0, 1, 3, 4, 5));
        c = SwitchPredictor.candidates(Collections.singletonList(security), NONE, null, usage, 20000, 9, Collections.emptySet());
        check("only Security is recent: the others fill in", c.bubbles(W, 5), Arrays.asList(1, 2));

        // Widget places, two per row here.
        java.util.function.Function<String, List<String>> l = v -> v.isEmpty() ? new java.util.ArrayList<>() : java.util.Arrays.asList(v.split(" "));
        check("first time: best first", SwitchPredictor.keepPlaces(l.apply(""), l.apply("a b c d"), 2).toString(), "[a, b, c, d]");
        check("same apps, new order: nothing moves", SwitchPredictor.keepPlaces(l.apply("a b c d"), l.apply("b a d c"), 2).toString(), "[a, b, c, d]");
        check("only the replaced app changes", SwitchPredictor.keepPlaces(l.apply("a b c d"), l.apply("x b c d"), 2).toString(), "[x, b, c, d]");
        check("the best always reach the first row", SwitchPredictor.keepPlaces(l.apply("a b c d"), l.apply("d a b c"), 2).toString(), "[a, d, c, b]");
        check("fewer apps: no gaps", SwitchPredictor.keepPlaces(l.apply("a b c d"), l.apply("b c d"), 2).toString(), "[c, b, d]");

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All SwitchPredictor checks passed");
    }
}
