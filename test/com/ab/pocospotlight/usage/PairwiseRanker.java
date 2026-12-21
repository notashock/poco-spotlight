package com.ab.pocospotlight.usage;

/**
 * Online pairwise learning-to-rank: after each pick, moves the weights a little so the picked app would
 * have scored higher than the ones shown instead of it, and pulls them slightly back to where they started.
 * An experiment used by SwitchReplay only: on real data it did not beat fixed weights, so the app does not ship it.
 */
public final class PairwiseRanker {

    static final double MAX_WEIGHT = 3;

    private PairwiseRanker() {}

    /** New weights after `chosen` was picked over `others`. With no others only the pull back applies. */
    public static double[] update(double[] w, double[] start, double[] chosen, double[][] others,
                                  double rate, double decay) {
        double[] step = new double[w.length];
        for (double[] o : others) {
            double diff = Math.max(-12, Math.min(12, SwitchPredictor.score(w, chosen) - SwitchPredictor.score(w, o)));
            double miss = 1 - 1 / (1 + Math.exp(-diff));
            for (int i = 0; i < w.length; i++) step[i] += miss * (chosen[i] - o[i]) / others.length;
        }
        double[] out = new double[w.length];
        for (int i = 0; i < w.length; i++) {
            double v = w[i] + rate * step[i];
            out[i] = Math.max(0, Math.min(MAX_WEIGHT, v + decay * (start[i] - v)));
        }
        return out;
    }
}
