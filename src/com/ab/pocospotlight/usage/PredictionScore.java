package com.ab.pocospotlight.usage;

import java.util.List;
import java.util.Map;

/**
 * How often the app that was opened was among the predicted ones, counted per day and per place.
 * It only measures: nothing here changes a prediction or a weight. Holds counts, never app names.
 * Pure Java so it can be tested on the JVM.
 */
public final class PredictionScore {

    /** Days that count, today included. Older ones are dropped. */
    public static final int KEEP_DAYS = 14;

    /**
     * Where a prediction is shown and how many apps fit there. The percentages are from the replay of real app
     * switches in docs/switch-prediction-plan.md: the rule used before the predictor, and the predictor.
     */
    public enum Place {
        QUICKBALL("Quickball, top 5", 5, false, 57.1, 62.7),
        SEARCH("Search, top 3", 3, false, 28.2, 52.5),
        WIDGET_ROW("Widget, top 5", 5, true, 39.8, 55.2),
        WIDGET("Widget, top 10", 10, true, 61.2, 70.5);

        public final String label;
        public final double before, tested;
        final int slots;
        final boolean fromHomeOnly; // the widget can only be used from the home screen

        Place(String label, int slots, boolean fromHomeOnly, double before, double tested) {
            this.label = label;
            this.slots = slots;
            this.fromHomeOnly = fromHomeOnly;
            this.before = before;
            this.tested = tested;
        }
    }

    private PredictionScore() {}

    /**
     * One app opened. bubbles, search, widget: what was predicted just before, best first. The same rules as the
     * replay: reopening the same app from home counts for the widget only.
     */
    public static void record(Map<String, Integer> counts, long epochDay, String opened, boolean fromHome,
                              boolean reopened, List<String> bubbles, List<String> search, List<String> widget) {
        for (Place p : Place.values()) {
            if (p.fromHomeOnly ? !fromHome : reopened) continue;
            List<String> shown = p == Place.QUICKBALL ? bubbles : p == Place.SEARCH ? search : widget;
            int at = shown.indexOf(opened);
            counts.merge(key(epochDay, p, "n"), 1, Integer::sum);
            if (at >= 0 && at < p.slots) counts.merge(key(epochDay, p, "hit"), 1, Integer::sum);
        }
        counts.keySet().removeIf(k -> !isRecent(k, epochDay));
    }

    /** {hits, openings measured} in one place over the last KEEP_DAYS days. */
    public static int[] total(Map<String, Integer> counts, long today, Place p) {
        int[] out = new int[2];
        for (long d = today - KEEP_DAYS + 1; d <= today; d++) {
            out[0] += counts.getOrDefault(key(d, p, "hit"), 0);
            out[1] += counts.getOrDefault(key(d, p, "n"), 0);
        }
        return out;
    }

    private static String key(long epochDay, Place p, String what) {
        return epochDay + "|" + p.name() + "|" + what;
    }

    private static boolean isRecent(String key, long today) {
        try {
            return Long.parseLong(key.substring(0, key.indexOf('|'))) > today - KEEP_DAYS;
        } catch (RuntimeException e) {
            return false; // damaged entry
        }
    }
}
