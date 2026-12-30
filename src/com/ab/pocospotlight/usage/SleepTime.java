package com.ab.pocospotlight.usage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * When the user usually sleeps, learned from the long breaks of the last nights, and which part of a break was
 * probably sleep. The phone cannot see sleep itself: it only knows when it was put down and picked up, so a bedtime
 * or a wake-up far from the usual one is replaced by the usual one. Pure Java (unit tested).
 */
public final class SleepTime {

    /** Used until this many nights are known. */
    static final int MIN_NIGHTS = 3;
    private static final int DEFAULT_BED = -60, DEFAULT_WAKE = 7 * 60; // 11 PM to 7 AM
    private static final long MIN = 60_000L, HOUR = 60 * MIN;
    /** A night is searched from 8 PM to 2 PM, and its sleep is the break with the most time between 9 PM and 11 AM. */
    private static final long SEARCH_FROM = -4 * HOUR, SEARCH_TO = 14 * HOUR, CORE_FROM = -3 * HOUR, CORE_TO = 11 * HOUR;
    private static final long SHORTEST_NIGHT = 3 * HOUR, LONGEST_NIGHT = 14 * HOUR;
    /** Looking at the phone this briefly between midnight and 5 AM does not end the night. */
    private static final long WAKEFUL = 15 * MIN, WAKEFUL_UNTIL = 5 * HOUR;
    /** A break needs this much of the usual sleeping hours to count as sleep. */
    private static final long MIN_SLEEP = HOUR;
    /** Put down or picked up this far outside the usual hours, the phone was lying around while the user was awake. */
    private static final long TOLERANCE = 2 * HOUR;

    /** Minutes after midnight of the day the night ends on; a bedtime before midnight is negative. */
    public final int bed, wake;
    /** How many nights this rests on; below MIN_NIGHTS the hours are only assumed. */
    public final int nights;

    SleepTime(int bed, int wake, int nights) {
        this.bed = bed;
        this.wake = wake;
        this.nights = nights;
    }

    public boolean learned() {
        return nights >= MIN_NIGHTS;
    }

    /** The middle bedtime and wake-up of the nights that end on the days from first to last. Breaks are {from, to}. */
    static SleepTime learn(List<long[]> breaks, LocalDate first, LocalDate last, ZoneId zone) {
        List<Integer> beds = new ArrayList<>(), wakes = new ArrayList<>();
        for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) {
            long midnight = midnight(d, zone);
            long[] night = night(breaks, midnight);
            if (night == null) continue;
            beds.add((int) ((night[0] - midnight) / MIN));
            wakes.add((int) ((night[1] - midnight) / MIN));
        }
        int n = beds.size();
        return n < MIN_NIGHTS ? new SleepTime(DEFAULT_BED, DEFAULT_WAKE, n) : new SleepTime(middle(beds), middle(wakes), n);
    }

    private static long[] night(List<long[]> breaks, long midnight) {
        int best = -1;
        long most = 0;
        for (int i = 0; i < breaks.size(); i++) {
            long core = overlap(breaks.get(i), midnight + CORE_FROM, midnight + CORE_TO);
            if (core > most) {
                most = core;
                best = i;
            }
        }
        if (best < 0) return null;
        int a = best, b = best;
        while (a > 0 && wakeful(breaks.get(a - 1), breaks.get(a), midnight)) a--;
        while (b < breaks.size() - 1 && wakeful(breaks.get(b), breaks.get(b + 1), midnight)) b++;
        long from = Math.max(breaks.get(a)[0], midnight + SEARCH_FROM), to = Math.min(breaks.get(b)[1], midnight + SEARCH_TO);
        return to - from < SHORTEST_NIGHT || to - from > LONGEST_NIGHT ? null : new long[]{from, to};
    }

    /** Whether the time on the phone between two breaks was only a short waking in the night. */
    private static boolean wakeful(long[] before, long[] after, long midnight) {
        return before[1] >= midnight && before[1] < midnight + WAKEFUL_UNTIL && after[0] - before[1] <= WAKEFUL;
    }

    private static int middle(List<Integer> values) {
        int[] v = new int[values.size()];
        for (int i = 0; i < v.length; i++) v[i] = values.get(i);
        Arrays.sort(v);
        return (v[(v.length - 1) / 2] + v[v.length / 2]) / 2;
    }

    /** The parts of a break that were probably sleep, oldest first; more than one if it lasted several nights. */
    List<long[]> asleep(long from, long to, ZoneId zone) {
        List<long[]> out = new ArrayList<>();
        LocalDate last = date(to, zone).plusDays(1);
        for (LocalDate d = date(from, zone); !d.isAfter(last); d = d.plusDays(1)) {
            long midnight = midnight(d, zone), bedAt = midnight + bed * MIN, wakeAt = midnight + wake * MIN;
            if (overlap(new long[]{from, to}, bedAt, wakeAt) < MIN_SLEEP) continue;
            long start = from < bedAt - TOLERANCE ? bedAt : from;
            long end = to;
            // Late up is fine after a late night: then it is the length that has to be usual.
            if (to > wakeAt + TOLERANCE) end = Math.min(to, Math.max(wakeAt, start + wakeAt - bedAt));
            out.add(new long[]{start, end});
        }
        return out;
    }

    /** The next usual bedtime after now. */
    public long nextBed(long now, ZoneId zone) {
        LocalDate d = date(now, zone);
        long at = midnight(d, zone) + bed * MIN;
        while (at <= now) {
            d = d.plusDays(1);
            at = midnight(d, zone) + bed * MIN;
        }
        return at;
    }

    private static long overlap(long[] b, long from, long to) {
        return Math.min(b[1], to) - Math.max(b[0], from);
    }

    private static LocalDate date(long ts, ZoneId zone) {
        return Instant.ofEpochMilli(ts).atZone(zone).toLocalDate();
    }

    private static long midnight(LocalDate d, ZoneId zone) {
        return d.atStartOfDay(zone).toInstant().toEpochMilli();
    }
}
