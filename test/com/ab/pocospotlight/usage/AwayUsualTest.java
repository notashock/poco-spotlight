package com.ab.pocospotlight.usage;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Plain-JVM self-check for AwayUsual: average by time of day, which days count, saving, wording. */
public class AwayUsualTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final long MIN = 60_000L, HOUR = 60 * MIN;
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DATE = LocalDate.of(2026, 12, 20);

    /** A day with one break, given in hours after midnight; the history starts at midnight or, if late, at noon. */
    private static AwayTime.Day day(double from, double to, boolean late) {
        long midnight = DATE.atStartOfDay(ZONE).toInstant().toEpochMilli();
        List<WellbeingStats.Event> e = new ArrayList<>();
        e.add(new WellbeingStats.Event(WellbeingStats.UNLOCK, midnight + (late ? 12 * HOUR : 0), null));
        e.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, midnight + (long) (from * HOUR), null));
        e.add(new WellbeingStats.Event(WellbeingStats.UNLOCK, midnight + (long) (to * HOUR), null));
        AwayTime.Day[] d = {AwayTime.dayOf(DATE, ZONE)};
        AwayTime.fill(d, e, midnight + 24 * HOUR, new SleepTime(-60, 420, 9), ZONE);
        return d[0];
    }

    public static void main(String[] args) {
        AwayTime.Day a = day(7, 11, false), b = day(9.25, 11.25, false);
        long sum = 0;
        for (long ms : b.slotMs) sum += ms;
        check("half hours add up to the total", sum, b.awayMs);
        check("break from 9:15 fills half of the 9:00 half hour", b.slotMs[18], 15 * MIN);
        check("and all of the next", b.slotMs[19], 30 * MIN);

        long today = 1000;
        AwayUsual u = new AwayUsual();
        check("nothing learned yet", u.averageMs(1f), -1L);
        u.add(today - 1, a);
        u.add(today - 2, b);
        u.add(today - 3, day(13, 20, true));
        check("a day with a partial history is left out", u.count(), 2);
        check("whole day: (4h + 2h) / 2", u.averageMs(1f), 3 * HOUR);
        check("by 6 AM", u.averageMs(0f), 0L);
        check("by 10 AM: (3h + 45m) / 2", u.averageMs(10 / 24f) / 1000, (112 * MIN + 30_000) / 1000);
        check("by 7:15, inside a half hour: 15m / 2", Math.round(u.averageMs(7.25f / 24f) / 1000.0), 450L);
        check("a day's total", u.totalMs(today - 1), 4 * HOUR);
        check("an unknown day", u.totalMs(today - 5), -1L);

        AwayUsual back = AwayUsual.parse(u.serialize() + "5,broken\n");
        check("saved and read back", back.serialize(), u.serialize());
        check("a day saved by the 6 AM version is left out", AwayUsual.parse("5" + ",1".repeat(36)).count(), 0);
        check("nothing saved", AwayUsual.parse("").count(), 0);

        u.add(today, a);
        u.add(today - AwayUsual.KEEP_DAYS, a);
        u.add(today - AwayUsual.KEEP_DAYS - 1, a);
        u.trim(today);
        check("today and days over four weeks old are dropped", u.count(), 3);

        check("more", AwayUsual.compare(5 * HOUR, 4 * HOUR + 18 * MIN), "42m more than usual");
        check("less", AwayUsual.compare(HOUR, 2 * HOUR + 5 * MIN), "1h 5m less than usual");
        check("same", AwayUsual.compare(HOUR, HOUR + 59_000), "same as usual");
        check("signed", AwayUsual.signed(HOUR, 2 * HOUR), "\u22121h");

        if (failures > 0) {
            System.out.println(failures + " AwayUsual checks failed");
            System.exit(1);
        }
        System.out.println("AwayUsualTest: all checks passed");
    }
}
