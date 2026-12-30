package com.ab.pocospotlight.usage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Time spent away from the phone. A break starts when the screen turns off and ends when the phone is
 * used again: unlocked, or an app comes to the front while the screen is on. Waking the screen only to
 * read the clock does not end a break. The whole day counts, midnight to midnight, and the part of it that was
 * probably sleep (SleepTime) is kept apart. Pure Java (unit tested); AwayTimeHistory supplies the events.
 */
public final class AwayTime {

    /** Added to the WellbeingStats event types; only this class needs it. */
    static final int SCREEN_ON = 5;
    /** Half hours in a day. */
    public static final int SLOTS = 48;

    public static final class Day {
        public final long start, end;
        /** Away while awake; sleepMs comes on top. */
        public long awayMs;
        public long sleepMs;
        /** The breaks of this day, oldest first: {from, to, 1 if asleep}. */
        public final List<long[]> parts = new ArrayList<>();
        /** awayMs split over the day's half hours, to compare days at the same time of day. */
        final long[] slotMs = new long[SLOTS];
        /** False when the history starts partway through the day, so its total is too low. */
        public boolean complete;

        Day(long start, long end) {
            this.start = start;
            this.end = end;
        }

        /** Time away as a share of the whole day, 0 to 1. */
        public float awayShare() {
            return awayMs / (float) (end - start);
        }

        /** Time asleep as a share of the whole day, 0 to 1. */
        public float sleepShare() {
            return sleepMs / (float) (end - start);
        }

        /** How far through the day now is, 0 to 1. What away and asleep leave of it is time on the phone. */
        public float nowShare(long now) {
            return Math.max(0f, Math.min(1f, (now - start) / (float) (end - start)));
        }
    }

    public static LocalDate dateAt(long now, ZoneId zone) {
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
    }

    public static Day dayOf(LocalDate date, ZoneId zone) {
        return new Day(date.atStartOfDay(zone).toInstant().toEpochMilli(),
                date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli());
    }

    public static long totalMs(Day[] days) {
        long sum = 0;
        for (Day d : days) sum += d.awayMs;
        return sum;
    }

    /** Mean of the days with a full history, today so far included; -1 when there are none. */
    public static long averageMs(Day[] days) {
        long sum = 0;
        int n = 0;
        for (Day d : days) {
            if (!d.complete) continue;
            sum += d.awayMs;
            n++;
        }
        return n == 0 ? -1 : sum / n;
    }

    /** Every break as {from, to}, oldest first; one that is still running ends now. Events are oldest first. */
    static List<long[]> breaks(List<WellbeingStats.Event> events, long now) {
        List<long[]> out = new ArrayList<>();
        long awaySince = -1;
        boolean screenOn = true;
        for (WellbeingStats.Event e : events) {
            switch (e.type) {
                case WellbeingStats.SCREEN_OFF:
                    screenOn = false;
                    if (awaySince < 0) awaySince = e.ts;
                    break;
                case SCREEN_ON:
                    screenOn = true;
                    break;
                case WellbeingStats.FG:
                    if (!screenOn) break; // an app started itself behind the dark screen
                    // fall through
                case WellbeingStats.UNLOCK:
                    if (awaySince >= 0) out.add(new long[]{awaySince, e.ts});
                    awaySince = -1;
                    break;
                default:
                    break;
            }
        }
        if (awaySince >= 0) out.add(new long[]{awaySince, now}); // still away
        return out;
    }

    /**
     * Fills in the days, given oldest first. Events are oldest first and should begin before the first
     * day, so that a break already running at its start is known.
     */
    static void fill(Day[] days, List<WellbeingStats.Event> events, long now, SleepTime usual, ZoneId zone) {
        long first = events.isEmpty() ? Long.MAX_VALUE : events.get(0).ts;
        for (Day d : days) d.complete = first <= d.start;
        for (long[] b : breaks(events, now)) {
            long at = b[0];
            for (long[] s : usual.asleep(b[0], b[1], zone)) {
                add(days, at, s[0], false);
                add(days, s[0], s[1], true);
                at = s[1];
            }
            add(days, at, b[1], false);
        }
    }

    private static void add(Day[] days, long from, long to, boolean asleep) {
        for (Day d : days) {
            long a = Math.max(from, d.start), b = Math.min(to, d.end);
            if (b <= a) continue;
            d.parts.add(new long[]{a, b, asleep ? 1 : 0});
            if (asleep) {
                d.sleepMs += b - a;
                continue;
            }
            d.awayMs += b - a;
            long slot = (d.end - d.start) / SLOTS;
            for (int i = (int) Math.min(SLOTS - 1, (a - d.start) / slot); i < SLOTS && d.start + i * slot < b; i++) {
                d.slotMs[i] += Math.min(b, d.start + (i + 1) * slot) - Math.max(a, d.start + i * slot);
            }
        }
    }

    private AwayTime() {}
}
