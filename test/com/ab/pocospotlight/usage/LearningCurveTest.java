package com.ab.pocospotlight.usage;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Plain-JVM self-check for LearningCurve: it rises when there is a habit to learn, stays flat when there is none. */
public class LearningCurveTest {
    private static int failures = 0;
    private static final ZoneId UTC = ZoneId.of("UTC");

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    /** n openings of 40 apps, 5 minutes apart, half from home. habit: each app is mostly followed by one fixed other app. */
    private static List<SwitchPredictor.Switch> made(int n, boolean habit) {
        Random r = new Random(7);
        List<SwitchPredictor.Switch> out = new ArrayList<>();
        int app = 0;
        for (int i = 0; i < n; i++) {
            app = habit && r.nextInt(10) < 8 ? (app * 7 + 3) % 40 : r.nextInt(40);
            SwitchPredictor.Switch s = new SwitchPredictor.Switch("app" + app, 1_700_000_000_000L + i * 300_000L, r.nextBoolean());
            s.end = s.start + 60_000;
            out.add(s);
        }
        return out;
    }

    public static void main(String[] args) {
        LearningCurve habit = LearningCurve.measure(made(1001, true), UTC, 5);
        check("openings with something before them", habit.openings, 1000);
        check("points", habit.model.length, LearningCurve.POINTS);
        check("last point covers all", habit.openingsAt(LearningCurve.POINTS - 1), 1000);
        check("first point covers a tenth", habit.openingsAt(0), 100);
        float gain = LearningCurve.settled(habit.model) - habit.model[0];
        check("a habit is learned: rises by 15 points or more, got " + gain, gain >= 15, true);
        float lead = LearningCurve.settled(habit.model) - LearningCurve.settled(habit.recentsOnly);
        check("and beats recent apps alone, got " + lead, lead >= 15, true);

        LearningCurve random = LearningCurve.measure(made(1001, false), UTC, 5);
        lead = LearningCurve.settled(random.model) - LearningCurve.settled(random.recentsOnly);
        check("random openings: nothing to learn, got " + lead, Math.abs(lead) < 8, true);

        // No peeking: what happens later must not change an earlier point.
        List<SwitchPredictor.Switch> changed = made(1001, true);
        for (int i = 501; i < changed.size(); i++) {
            SwitchPredictor.Switch s = changed.get(i);
            changed.set(i, new SwitchPredictor.Switch("other" + i % 9, s.start, s.viaHome));
            changed.get(i).end = s.end;
        }
        check("earlier points ignore later openings", Arrays.toString(Arrays.copyOf(LearningCurve.measure(changed, UTC, 5).model, 5)),
                Arrays.toString(Arrays.copyOf(habit.model, 5)));

        LearningCurve few = LearningCurve.measure(made(LearningCurve.MIN_OPENINGS, true), UTC, 9);
        check("too few: no curve", few.openings + " " + few.model.length, "0 0");
        check("nothing at all", LearningCurve.measure(new ArrayList<>(), UTC, 9).openings, 0);
        check("too few is remembered with its time", LearningCurve.parse(few.serialize()).madeAtMs, 9L);

        LearningCurve back = LearningCurve.parse(habit.serialize());
        check("saved and loaded", back.serialize(), habit.serialize());
        check("no app names saved", habit.serialize().contains("app"), false);
        check("none saved", LearningCurve.parse(null) == null, true);
        check("damaged", LearningCurve.parse("12;x") == null && LearningCurve.parse("1000;5;1,2;3,4") == null, true);

        check("settled skips gaps", LearningCurve.settled(new float[]{10, 10, 40, -1}), 40f);
        check("settled with nothing", LearningCurve.settled(new float[]{10, -1}), -1f);

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All LearningCurve checks passed");
    }
}
