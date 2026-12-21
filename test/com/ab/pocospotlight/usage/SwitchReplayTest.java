package com.ab.pocospotlight.usage;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Plain-JVM self-check for SwitchReplay: which events are app switches, and that it never peeks ahead. */
public class SwitchReplayTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final Set<String> APPS = new HashSet<>(Arrays.asList("a", "b", "c"));
    private static long now = 1_700_000_000_000L;

    private static void add(List<WellbeingStats.Event> ev, int type, String pkg) {
        ev.add(new WellbeingStats.Event(type, now += 1000, pkg));
    }

    public static void main(String[] args) {
        List<WellbeingStats.Event> ev = new ArrayList<>();
        add(ev, WellbeingStats.FG, "a");
        add(ev, WellbeingStats.BG, "a");
        add(ev, WellbeingStats.FG, "a");      // another screen of a
        add(ev, WellbeingStats.FG, "dialog"); // not launchable
        add(ev, WellbeingStats.FG, "home");
        add(ev, WellbeingStats.FG, "b");      // via home
        add(ev, WellbeingStats.FG, "c");      // direct
        add(ev, WellbeingStats.FG, "home");
        add(ev, WellbeingStats.FG, "c");      // reopened from home
        List<SwitchPredictor.Switch> s = SwitchPredictor.switches(ev, "home", APPS);
        StringBuilder sb = new StringBuilder();
        for (SwitchPredictor.Switch x : s) sb.append(x.viaHome ? "h" : "").append(x.pkg).append(' ');
        check("switches", sb.toString(), "a hb c hc ");
        check("a ended when home appeared", s.get(0).end - s.get(0).start, 4000L);

        check("training counts app changes, not reopening", SwitchPredictor.train(s).toString().length() > 0
                && SwitchPredictor.train(s).get("a=>b") == 1 && SwitchPredictor.train(s).get("b=>c") == 1
                && SwitchPredictor.train(s).size() == 2, true);

        java.util.Map<String, Integer> pairs = SwitchPredictor.train(s);
        check("nothing missing: unchanged", SwitchPredictor.dropMissing(pairs, p -> true), false);
        check("uninstalled app dropped", SwitchPredictor.dropMissing(pairs, p -> !p.equals("c")) && pairs.size() == 1
                && pairs.containsKey("a=>b"), true);

        List<SwitchReplay.Case> cases = SwitchReplay.cases(s, ZoneId.of("UTC"));
        check("first sight of an app is a miss, not a peek ahead", cases.get(0).chosen, -1);
        check("reopened app is known", cases.get(2).chosen, 0);
        check("Quickball skips reopened apps", SwitchReplay.Place.QUICKBALL.counts(cases.get(2)), false);
        check("the widget counts them", SwitchReplay.Place.WIDGET_5.counts(cases.get(2)), true);

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All SwitchReplay checks passed");
    }
}
