package com.ab.pocospotlight.usage;

import com.ab.pocospotlight.usage.PredictionScore.Place;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Plain-JVM self-check for PredictionScore: what counts where, the slot limits, and old days dropping out. */
public class PredictionScoreTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static String total(Map<String, Integer> m, long day, Place p) {
        return Arrays.toString(PredictionScore.total(m, day, p));
    }

    public static void main(String[] args) {
        List<String> bubbles = Arrays.asList("a", "b", "c", "d", "e");
        List<String> search = Arrays.asList("b", "c", "a", "d", "e");
        List<String> widget = Arrays.asList("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k");
        Map<String, Integer> m = new HashMap<>();

        // From another app: the widget is not on screen, so it is not judged.
        PredictionScore.record(m, 100, "d", false, false, bubbles, search, widget);
        check("bubble hit", total(m, 100, Place.QUICKBALL), "[1, 1]");
        check("fourth in search is not shown", total(m, 100, Place.SEARCH), "[0, 1]");
        check("widget not judged away from home", total(m, 100, Place.WIDGET), "[0, 0]");

        // From home: second widget row, then beyond the last slot, then not predicted at all.
        PredictionScore.record(m, 100, "f", true, false, bubbles, search, widget);
        check("not in the first row", total(m, 100, Place.WIDGET_ROW), "[0, 1]");
        check("in the second row", total(m, 100, Place.WIDGET), "[1, 1]");
        PredictionScore.record(m, 100, "k", true, false, bubbles, search, widget);
        PredictionScore.record(m, 100, "z", true, false, bubbles, search, widget);
        check("eleventh and unknown miss", total(m, 100, Place.WIDGET), "[1, 3]");

        // The same app again from home: only the widget would have been used for that.
        PredictionScore.record(m, 100, "a", true, true, bubbles, search, widget);
        check("reopened: widget counts", total(m, 100, Place.WIDGET), "[2, 4]");
        check("reopened: Quickball does not", total(m, 100, Place.QUICKBALL), "[1, 4]");

        // One day over all places: 1/4, 0/4, 1/4 and 2/4 give (25 + 0 + 25 + 50) / 4.
        check("average of the places", PredictionScore.average(m, 100), 25f);
        check("openings that day", PredictionScore.openings(m, 100), 4);
        check("no openings, no average", PredictionScore.average(m, 101), -1f);
        Map<String, Integer> away = new HashMap<>();
        PredictionScore.record(away, 100, "d", false, false, bubbles, search, widget);
        check("widget never on screen: no average", PredictionScore.average(away, 100), -1f);

        // Survives saving; old days drop out and damaged entries do no harm.
        m = TimeOfDayUsage.parse(TimeOfDayUsage.serialize(m));
        check("saved and loaded", total(m, 100, Place.WIDGET), "[2, 4]");
        check("last day that counts", total(m, 100 + PredictionScore.KEEP_DAYS - 1, Place.WIDGET), "[2, 4]");
        check("one day later it is gone", total(m, 100 + PredictionScore.KEEP_DAYS, Place.WIDGET), "[0, 0]");
        m.put("junk", 5);
        PredictionScore.record(m, 100 + PredictionScore.KEEP_DAYS, "a", false, false, bubbles, search, widget);
        check("old and damaged entries removed", m.size(), 4); // Quickball and search, measured and hit

        PredictionScore.record(m, 200, "a", true, false, Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        check("nothing predicted is a miss", total(m, 200, Place.QUICKBALL), "[0, 1]");

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All PredictionScore checks passed");
    }
}
