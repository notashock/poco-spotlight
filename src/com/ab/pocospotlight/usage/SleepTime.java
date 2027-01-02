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
 * or a wake-up far from the usual one is replaced by the usual one. A night that a health app has recorded
 * (HealthSleep) needs no estimate. Pure Java (unit tested).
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
    /** Up for longer than this between two recorded stretches of sleep, they are a night and a nap. */
    private static final long SAME_NIGHT = HOUR;

    /** Minutes after midnight of the day the night ends on; a bedtime before midnight is negative. */
    public final int bed, wake;
    /** How many nights this rests on; below MIN_NIGHTS the hours are only assumed. */
    public final int nights;
    /** Sleep recorded by a health app as {from, to}, oldest first and without overlaps; often empty. */
    private final List<long[]> recorded;

    SleepTime(int bed, int wake, int nights) {
        this(bed, wake, nights, new ArrayList<>());
    }

    SleepTime(int bed, int wake, int nights, List<long[]> recorded) {
        this.bed = bed;
        this.wake = wake;
        this.nights = nights;
        this.recorded = merge(recorded);
    }

    public boolean learned() {
        return nights >= MIN_NIGHTS;
    }

    /** The middle bedtime and wake-up of the nights that end on the days from first to last. Breaks are {from, to}. */
    static SleepTime learn(List<long[]> breaks, LocalDate first, LocalDate last, ZoneId zone) {
        return learn(breaks, new ArrayList<>(), first, last, zone);
    }

    /** The same, but a night that was recorded counts as recorded. */
    static SleepTime learn(List<long[]> breaks, List<long[]> recorded, LocalDate first, LocalDate last, ZoneId zone) {
        List<long[]> known = merge(recorded);
        List<Integer> beds = new ArrayList<>(), wakes = new ArrayList<>();
        for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) {
            long midnight = midnight(d, zone);
            long[] night = recordedNight(known, midnight);
            if (night == null) night = night(breaks, midnight);
            if (night == null) continue;
            beds.add((int) ((night[0] - midnight) / MIN));
            wakes.add((int) ((night[1] - midnight) / MIN));
        }
        int n = beds.size();
        return n < MIN_NIGHTS ? new SleepTime(DEFAULT_BED, DEFAULT_WAKE, n, known)
                : new SleepTime(middle(beds), middle(wakes), n, known);
    }

    /** The recorded night that ends on this day, from falling asleep to getting up; null if there is none. */
    private static long[] recordedNight(List<long[]> recorded, long midnight) {
        long[] best = null;
        long from = 0, to = 0, slept = 0, most = SHORTEST_NIGHT - 1;
        for (long[] r : recorded) {
            long a = Math.max(r[0], midnight + SEARCH_FROM), b = Math.min(r[1], midnight + SEARCH_TO);
            if (b <= a) continue;
            if (slept == 0 || a - to > SAME_NIGHT) {
                from = a;
                slept = 0;
            }
            to = b;
            slept += b - a;
            if (slept > most) {
                most = slept;
                best = new long[]{from, to};
            }
        }
        return best == null || best[1] - best[0] > LONGEST_NIGHT ? null : best;
    }

    /** How many of the last n nights, last night included, a health app has recorded. */
    public int recordedNights(LocalDate today, int n, ZoneId zone) {
        int count = 0;
        for (int i = 0; i < n; i++) if (recordedNight(recorded, midnight(today.minusDays(i), zone)) != null) count++;
        return count;
    }

    /** Sorted and without overlaps: two apps may have recorded the same night. */
    static List<long[]> merge(List<long[]> spans) {
        List<long[]> sorted = new ArrayList<>(spans), out = new ArrayList<>();
        sorted.sort((a, b) -> Long.compare(a[0], b[0]));
        for (long[] s : sorted) {
            if (s[1] <= s[0]) continue;
            long[] last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && s[0] <= last[1]) last[1] = Math.max(last[1], s[1]);
            else out.add(s.clone());
        }
        return out;
    }

    /** What is left of a recorded sleep without the times it says the user was awake. */
    static List<long[]> without(long from, long to, List<long[]> awake) {
        List<long[]> out = new ArrayList<>();
        long at = from;
        for (long[] w : merge(awake)) {
            if (w[0] >= to) break;
            if (w[0] > at) out.add(new long[]{at, w[0]});
            at = Math.max(at, w[1]);
        }
        if (at < to) out.add(new long[]{at, to});
        return out;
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

    /**
     * The parts of a break that were sleep, oldest first: what a health app recorded, naps included, and the estimate
     * for each night it did not record. Recorded sleep outside a break is ignored, because the phone was in use then.
     */
    List<long[]> asleep(long from, long to, ZoneId zone) {
        List<long[]> out = new ArrayList<>();
        LocalDate last = date(to, zone).plusDays(1);
        for (LocalDate d = date(from, zone); !d.isAfter(last); d = d.plusDays(1)) {
            long midnight = midnight(d, zone), bedAt = midnight + bed * MIN, wakeAt = midnight + wake * MIN;
            if (overlap(new long[]{from, to}, bedAt, wakeAt) < MIN_SLEEP || recordedNight(recorded, midnight) != null) continue;
            long start = from < bedAt - TOLERANCE ? bedAt : from;
            long end = to;
            // Late up is fine after a late night: then it is the length that has to be usual.
            if (to > wakeAt + TOLERANCE) end = Math.min(to, Math.max(wakeAt, start + wakeAt - bedAt));
            out.add(new long[]{start, end});
        }
        for (long[] r : recorded) out.add(new long[]{Math.max(r[0], from), Math.min(r[1], to)});
        return merge(out);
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
