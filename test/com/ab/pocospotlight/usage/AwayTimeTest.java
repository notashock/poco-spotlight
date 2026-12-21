package com.ab.pocospotlight.usage;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Plain-JVM self-check for AwayTime: what ends a break, the 6 AM to midnight day, incomplete days, average, bar and needle. */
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

    private static AwayTime.Day[] days(int n, long now, long... typeThenTime) {
        List<WellbeingStats.Event> l = new ArrayList<>();
        for (int i = 0; i < typeThenTime.length; i += 2) {
            l.add(new WellbeingStats.Event((int) typeThenTime[i], typeThenTime[i + 1], "app"));
        }
        AwayTime.Day[] d = new AwayTime.Day[n];
        for (int i = 0; i < n; i++) d[i] = AwayTime.dayOf(DATE.plusDays(i), ZONE);
        AwayTime.fill(d, l, now);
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

        // Only 6 AM to midnight counts: asleep 23:00 to 7:00 gives an hour to each day.
        AwayTime.Day[] d = days(3, MIDNIGHT + 2 * DAY + 8 * HOUR, FG, MIDNIGHT + 12 * HOUR,
                OFF, MIDNIGHT + 23 * HOUR, UNLOCK, MIDNIGHT + DAY + 7 * HOUR,
                OFF, MIDNIGHT + DAY + 20 * HOUR, UNLOCK, MIDNIGHT + 2 * DAY + 7 * HOUR);
        check("day 0", d[0].awayMs, HOUR);
        check("day 1", d[1].awayMs, HOUR + 4 * HOUR);
        check("day 2", d[2].awayMs, HOUR);
        check("total", AwayTime.totalMs(d), 7 * HOUR);
        check("day 0 incomplete", d[0].complete, false);
        check("average skips the incomplete day", AwayTime.averageMs(d), 3 * HOUR);
        check("no full day, no average", AwayTime.averageMs(days(1, t)), -1L);

        // The photo of Nothing's widget at 16:06 with 9h 38m away: bar 53.5% full, needle at 56.1%.
        long photo = MIDNIGHT + 16 * HOUR + 6 * MIN;
        AwayTime.Day p = day(photo, OFF, MIDNIGHT, UNLOCK, MIDNIGHT + 15 * HOUR + 38 * MIN);
        check("photo: away", p.awayMs, 9 * HOUR + 38 * MIN);
        check("photo: bar", Math.round(1000 * p.awayShare()), 535);
        check("photo: needle", Math.round(1000 * p.nowShare(photo)), 561);
        check("needle stops at midnight", p.nowShare(MIDNIGHT + 26 * HOUR), 1f);

        // From midnight to 6 AM the finished day stays up.
        check("5:59 is still yesterday", AwayTime.dateAt(MIDNIGHT + 6 * HOUR - 1, ZONE), DATE.minusDays(1));
        check("6:00 starts today", AwayTime.dateAt(MIDNIGHT + 6 * HOUR, ZONE), DATE);

        if (failures > 0) {
            System.out.println(failures + " AwayTime checks failed");
            System.exit(1);
        }
        System.out.println("AwayTimeTest: all checks passed");
    }
}
