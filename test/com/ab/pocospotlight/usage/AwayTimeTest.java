package com.ab.pocospotlight.usage;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Plain-JVM self-check for AwayTime: what ends a break, the whole day without sleep, incomplete days, average, bar and needle. */
public class AwayTimeTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final long MIN = 60_000L, HOUR = 3_600_000L, DAY = 24 * HOUR;
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DATE = LocalDate.of(2026, 9, 11);
    private static final long MIDNIGHT = DATE.atStartOfDay(ZONE).toInstant().toEpochMilli();
    private static final int ON = AwayTime.SCREEN_ON, OFF = WellbeingStats.SCREEN_OFF,
            UNLOCK = WellbeingStats.UNLOCK, FG = WellbeingStats.FG;

    /** Asleep from 11 PM to 7 AM. */
    private static final SleepTime USUAL = new SleepTime(-60, 420, 9);

    private static AwayTime.Day[] days(int n, long now, long... typeThenTime) {
        List<WellbeingStats.Event> l = new ArrayList<>();
        for (int i = 0; i < typeThenTime.length; i += 2) {
            l.add(new WellbeingStats.Event((int) typeThenTime[i], typeThenTime[i + 1], "app"));
        }
        AwayTime.Day[] d = new AwayTime.Day[n];
        for (int i = 0; i < n; i++) d[i] = AwayTime.dayOf(DATE.plusDays(i), ZONE);
        AwayTime.fill(d, l, now, USUAL, ZONE);
        return d;
    }

    private static AwayTime.Day day(long now, long... typeThenTime) {
        return days(1, now, typeThenTime)[0];
    }

    public static void main(String[] args) {
        long t = MIDNIGHT + 9 * HOUR;

        // Off 9:00, a glance at the lock screen 9:20, unlocked 10:00: one break of an hour.
        check("glance does not end a break", day(t + 2 * HOUR, OFF, t, ON, t + 20 * MIN, OFF, t + 21 * MIN,
                ON, t + HOUR - 1000, UNLOCK, t + HOUR).awayMs, HOUR);
        // No lock screen: the first app in front with the screen on ends the break.
        check("app behind a dark screen is not use", day(t + 2 * HOUR, OFF, t, FG, t + 5 * MIN,
                ON, t + 30 * MIN, FG, t + 30 * MIN).awayMs, 30 * MIN);
        check("running break counts up to now", day(t + 45 * MIN, FG, t - HOUR, OFF, t).awayMs, 45 * MIN);
        check("unlock alone", day(t, UNLOCK, t - HOUR).awayMs, 0L);
        check("no events", day(t).awayMs, 0L);
        check("no events: incomplete", day(t).complete, false);

        // Midnight to midnight, with the night (23:00 to 7:00) kept apart and split between its two days.
        AwayTime.Day[] d = days(3, MIDNIGHT + 2 * DAY + 8 * HOUR, FG, MIDNIGHT + 12 * HOUR,
                OFF, MIDNIGHT + 23 * HOUR, UNLOCK, MIDNIGHT + DAY + 7 * HOUR,
                OFF, MIDNIGHT + DAY + 20 * HOUR, UNLOCK, MIDNIGHT + 2 * DAY + 7 * HOUR);
        check("day 0: only the start of the night", d[0].awayMs, 0L);
        check("day 0: sleep", d[0].sleepMs, HOUR);
        check("day 1: put down at 8 PM, asleep from 11 PM", d[1].awayMs, 3 * HOUR);
        check("day 1: sleep", d[1].sleepMs, 7 * HOUR + HOUR);
        check("day 2", d[2].awayMs, 0L);
        check("day 2: sleep", d[2].sleepMs, 7 * HOUR);
        check("total", AwayTime.totalMs(d), 3 * HOUR);
        check("day 0 incomplete", d[0].complete, false);
        check("average skips the incomplete day", AwayTime.averageMs(d), 90 * MIN);
        check("no full day, no average", AwayTime.averageMs(days(1, t)), -1L);
        long parts = 0;
        for (long[] part : d[1].parts) parts += part[1] - part[0];
        check("the strip's parts add up", parts, d[1].awayMs + d[1].sleepMs);

        // At 16:00: asleep until 7:00, away 9:00 to 12:00, so 6 h on the phone.
        long four = MIDNIGHT + 16 * HOUR;
        AwayTime.Day p = day(four, OFF, MIDNIGHT - HOUR, UNLOCK, MIDNIGHT + 7 * HOUR, OFF, MIDNIGHT + 9 * HOUR, UNLOCK, MIDNIGHT + 12 * HOUR);
        check("bar: away", p.awayShare(), 0.125f);
        check("bar: asleep", Math.round(p.sleepShare() * 24), 7);
        check("needle", Math.round(p.nowShare(four) * 24), 16);
        check("needle stops at midnight", p.nowShare(MIDNIGHT + 26 * HOUR), 1f);

        check("a new day starts at midnight", AwayTime.dateAt(MIDNIGHT, ZONE), DATE);
        check("not before", AwayTime.dateAt(MIDNIGHT - 1, ZONE), DATE.minusDays(1));

        if (failures > 0) {
            System.out.println(failures + " AwayTime checks failed");
            System.exit(1);
        }
        System.out.println("AwayTimeTest: all checks passed");
    }
}
