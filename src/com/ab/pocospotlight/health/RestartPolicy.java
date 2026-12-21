package com.ab.pocospotlight.health;

/** When the idle job should restart the phone. Pure, so every scenario is testable off-device. */
public final class RestartPolicy {
    public static final int FREE_MEM_MIN_PCT = 10;    // restart below this much free RAM
    public static final int MAX_UPTIME_DAYS = 7;      // restart after a week without one
    public static final long MIN_GAP_MS = 24 * 3_600_000L; // at most one automatic restart a day
    public static final int MIN_BATTERY_PCT = 30;     // restart only with this much charge, or while charging

    public static final String WAIT_GAP = "gap", WAIT_AUDIO = "audio", WAIT_IN_USE = "in use", WAIT_BATTERY = "battery";

    private RestartPolicy() {}

    /** Returns {reason, wait}: reason null = healthy; wait non-null = restart due but held back. */
    static String[] decide(long freeMb, long totalMb, boolean lowMemory, long uptimeMs,
                           long sinceLastMs, boolean audioBusy, boolean screenOn,
                           int batteryPct, boolean charging) {
        long freePct = freeMb * 100 / Math.max(1, totalMb);
        long upDays = uptimeMs / 86_400_000L;
        String reason = lowMemory || freePct < FREE_MEM_MIN_PCT
                ? "phone memory low: " + freeMb + " MB free of " + totalMb + " MB"
                : upDays >= MAX_UPTIME_DAYS ? "phone running for " + upDays + " days" : null;
        if (reason == null) return new String[]{null, null};
        if (sinceLastMs < MIN_GAP_MS) return new String[]{reason, WAIT_GAP};
        if (batteryPct < MIN_BATTERY_PCT && !charging) return new String[]{reason, WAIT_BATTERY};
        if (audioBusy) return new String[]{reason, WAIT_AUDIO};
        if (screenOn) return new String[]{reason, WAIT_IN_USE};
        return new String[]{reason, null};
    }
}
