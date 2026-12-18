package com.ab.pocospotlight.health;

/** When the idle job should restart the phone. Pure, so every scenario is testable off-device. */
public final class RestartPolicy {
    public static final int FREE_MEM_MIN_PCT = 10;    // restart below this much free RAM
    public static final int MAX_UPTIME_DAYS = 7;      // restart after a week without one
    public static final long MIN_GAP_MS = 24 * 3_600_000L; // at most one automatic restart a day

    public static final String WAIT_GAP = "gap", WAIT_AUDIO = "audio";

    private RestartPolicy() {}

    /** Returns {reason, wait}: reason null = healthy; wait non-null = restart due but held back. */
    static String[] decide(long freeMb, long totalMb, boolean lowMemory, long uptimeMs,
                           long sinceLastMs, boolean audioBusy) {
        long freePct = freeMb * 100 / Math.max(1, totalMb);
        long upDays = uptimeMs / 86_400_000L;
        String reason = lowMemory || freePct < FREE_MEM_MIN_PCT
                ? "phone memory low: " + freeMb + " MB free of " + totalMb + " MB"
                : upDays >= MAX_UPTIME_DAYS ? "phone running for " + upDays + " days" : null;
        if (reason == null) return new String[]{null, null};
        if (sinceLastMs < MIN_GAP_MS) return new String[]{reason, WAIT_GAP};
        if (audioBusy) return new String[]{reason, WAIT_AUDIO};
        return new String[]{reason, null};
    }
}
