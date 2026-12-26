package com.ab.pocospotlight.usage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * Time spent away from the phone. A break starts when the screen turns off and ends when the phone is
 * used again: unlocked, or an app comes to the front while the screen is on. Waking the screen only to
 * read the clock does not end a break. Pure Java (unit tested); AwayTimeHistory supplies the events.
 */
public final class AwayTime {

    /** Added to the WellbeingStats event types; only this class needs it. */
    static final int SCREEN_ON = 5;
    /** The counted day is 6 AM to midnight, as on Nothing OS, so a night's sleep does not swamp the number. */
    public static final int FIRST_HOUR = 6;

    /** Half hours in a counted day. */
    public static final int SLOTS = 36;

    public static final class Day {
        public final long start, end;
        public long awayMs;
        /** awayMs split over the day's half hours, to compare days at the same time of day. */
        final long[] slotMs = new long[SLOTS];
        /** False when the history starts partway through the day, so its total is too low. */
        public boolean complete;

        Day(long start, long end) {
            this.start = start;
            this.end = end;
        }

        /** Time away as a share of the whole counted day, 0 to 1. */
        public float awayShare() {
            return awayMs / (float) (end - start);
        }

        /** How far through the counted day now is, 0 to 1. The gap up to it is time on the phone. */
        public float nowShare(long now) {
            return Math.max(0f, Math.min(1f, (now - start) / (float) (end - start)));
        }
    }

    /** The date being counted: before 6 AM that is still yesterday, finished. */
    public static LocalDate dateAt(long now, ZoneId zone) {
        ZonedDateTime z = Instant.ofEpochMilli(now).atZone(zone);
        return z.getHour() < FIRST_HOUR ? z.toLocalDate().minusDays(1) : z.toLocalDate();
    }

    public static Day dayOf(LocalDate date, ZoneId zone) {
        return new Day(date.atTime(FIRST_HOUR, 0).atZone(zone).toInstant().toEpochMilli(),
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

    /**
     * Fills in the days, given oldest first. Events are oldest first and should begin before the first
     * day, so that a break already running at its start is known.
     */
    static void fill(Day[] days, List<WellbeingStats.Event> events, long now) {
        long first = events.isEmpty() ? Long.MAX_VALUE : events.get(0).ts;
        for (Day d : days) d.complete = first <= d.start;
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
                    if (awaySince >= 0) add(days, awaySince, e.ts);
                    awaySince = -1;
                    break;
                default:
                    break;
            }
        }
        if (awaySince >= 0) add(days, awaySince, now); // still away
    }

    private static void add(Day[] days, long from, long to) {
        for (Day d : days) {
            long a = Math.max(from, d.start), b = Math.min(to, d.end);
            if (b <= a) continue;
            d.awayMs += b - a;
            long slot = (d.end - d.start) / SLOTS;
            for (int i = (int) Math.min(SLOTS - 1, (a - d.start) / slot); i < SLOTS && d.start + i * slot < b; i++) {
                d.slotMs[i] += Math.min(b, d.start + (i + 1) * slot) - Math.max(a, d.start + i * slot);
            }
        }
    }

    private AwayTime() {}
}
