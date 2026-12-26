package com.ab.pocospotlight.usage;

import java.util.Map;
import java.util.TreeMap;

/**
 * The usual away time, learned from finished days. Android forgets its events after about ten days, so each
 * finished day is kept here as 36 half hours. That also lets today, at 4 PM, be compared with the average
 * at 4 PM instead of with whole days. Pure Java (unit tested); AwayTimeHistory stores it.
 */
public final class AwayUsual {

    /** Old days drop out, so the average follows a changed routine. */
    static final int KEEP_DAYS = 28;

    /** Day number (LocalDate.toEpochDay) to seconds away in each half hour. */
    private final TreeMap<Long, int[]> days = new TreeMap<>();

    /** Adds a finished day with a full history; others would pull the average down. */
    void add(long epochDay, AwayTime.Day d) {
        if (!d.complete) return;
        int[] secs = new int[AwayTime.SLOTS];
        for (int i = 0; i < secs.length; i++) secs[i] = (int) (d.slotMs[i] / 1000);
        days.put(epochDay, secs);
    }

    /** Drops days that are too old for today, and any that are not before it. */
    void trim(long today) {
        days.headMap(today - KEEP_DAYS).clear();
        days.tailMap(today).clear();
    }

    public int count() {
        return days.size();
    }

    /** Mean time away by this point of the counted day (0 to 1; 1 is the whole day); -1 without any day. */
    public long averageMs(float share) {
        if (days.isEmpty()) return -1;
        float at = Math.max(0f, Math.min(1f, share)) * AwayTime.SLOTS;
        double sum = 0;
        for (int[] d : days.values()) {
            for (int i = 0; i < d.length && i < at; i++) sum += d[i] * Math.min(1.0, at - i);
        }
        return Math.round(sum * 1000 / days.size());
    }

    /** That day's total, or -1 when it is not known. */
    public long totalMs(long epochDay) {
        int[] d = days.get(epochDay);
        if (d == null) return -1;
        long sum = 0;
        for (int s : d) sum += s;
        return sum * 1000;
    }

    /** One line per day: the day number, then its 36 numbers. */
    String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Long, int[]> e : days.entrySet()) {
            sb.append(e.getKey());
            for (int s : e.getValue()) sb.append(',').append(s);
            sb.append('\n');
        }
        return sb.toString();
    }

    static AwayUsual parse(String saved) {
        AwayUsual u = new AwayUsual();
        for (String line : saved.split("\n")) {
            String[] f = line.split(",");
            if (f.length != AwayTime.SLOTS + 1) continue;
            try {
                int[] secs = new int[AwayTime.SLOTS];
                for (int i = 0; i < secs.length; i++) secs[i] = Integer.parseInt(f[i + 1]);
                u.days.put(Long.parseLong(f[0]), secs);
            } catch (NumberFormatException ignored) { // a damaged line costs one day
            }
        }
        return u;
    }

    /** "42m more than usual"; differences under a minute are "same as usual". */
    public static String compare(long awayMs, long usualMs) {
        long diff = awayMs - usualMs;
        if (Math.abs(diff) < 60_000) return "same as usual";
        return WellbeingStats.formatDuration(Math.abs(diff)) + (diff > 0 ? " more than usual" : " less than usual");
    }

    /** "+42m", "−1h 5m" or "±0m". */
    public static String signed(long awayMs, long usualMs) {
        long diff = awayMs - usualMs;
        if (Math.abs(diff) < 60_000) return "±0m";
        return (diff > 0 ? "+" : "−") + WellbeingStats.formatDuration(Math.abs(diff));
    }
}
