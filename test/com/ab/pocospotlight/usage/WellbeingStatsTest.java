package com.ab.pocospotlight.usage;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Plain-JVM self-check for WellbeingStats: sessions, opens, unlocks, midnight split, hourly spread. */
public class WellbeingStatsTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    public static final long MIN = 60_000L, HOUR = 3_600_000L;

    public static void main(String[] args) {
        ZoneId zone = ZoneId.of("Asia/Kolkata");
        long d0 = LocalDate.of(2026, 12, 17).atStartOfDay(zone).toInstant().toEpochMilli();
        long d1 = d0 + 24 * HOUR, d2 = d1 + 24 * HOUR;
        long[] starts = {d0, d1, d2};
        Set<String> skip = new HashSet<>(Arrays.asList("launcher"));
        List<WellbeingStats.Event> ev = new ArrayList<>();
        // Day 0, 9:00 unlock, open chat 10 min with an in-app screen change (not a new open).
        ev.add(new WellbeingStats.Event(WellbeingStats.UNLOCK, d0 + 9 * HOUR, null));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 9 * HOUR, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.BG, d0 + 9 * HOUR + 4 * MIN, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 9 * HOUR + 4 * MIN, "chat"));
        // Home screen, then video from 9:50 to 10:20 (crosses an hour).
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 9 * HOUR + 10 * MIN, "launcher"));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 9 * HOUR + 50 * MIN, "video"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d0 + 10 * HOUR + 20 * MIN, null));
        // Chat again after screen off: a new open.
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 11 * HOUR, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.BG, d0 + 11 * HOUR + 5 * MIN, "chat"));
        // Video 23:30 to 00:30 next day: split at midnight.
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 23 * HOUR + 30 * MIN, "video"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d1 + 30 * MIN, null));
        // Day 1: a lost pause; capped at 3 h, still open at "now".
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d1 + 8 * HOUR, "reader"));

        WellbeingStats.Day[] days = WellbeingStats.compute(ev, starts, d1 + 20 * HOUR, skip, zone);
        WellbeingStats.Day a = days[0], b = days[1];
        check("day0 total", a.totalMs, 10 * MIN + 30 * MIN + 5 * MIN + 30 * MIN);
        check("day0 opens", a.opens, 4);
        check("chat opens", a.apps.get("chat").opens, 2);
        check("chat time", a.apps.get("chat").ms, 15 * MIN);
        check("launcher not counted", a.apps.containsKey("launcher"), false);
        check("unlocks", a.unlocks, 1);
        check("hour 9", a.hourly[9], 10 * MIN + 10 * MIN);
        check("hour 10", a.hourly[10], 20 * MIN);
        check("hour 23", a.hourly[23], 30 * MIN);
        check("longest day0", a.longestMs, 30 * MIN);
        check("top by time", a.byTime().get(0).pkg, "video");
        check("opens tie goes to more time", a.byOpens().get(0).pkg, "video");
        check("peak hour", a.peakHour(), 23);
        check("day1 midnight carry + capped session", b.totalMs, 30 * MIN + 3 * HOUR);
        check("day1 opens", b.opens, 1);
        check("empty day peak", new WellbeingStats.Day(0).peakHour(), -1);

        check("fmt 0", WellbeingStats.formatDuration(0), "0m");
        check("fmt <1", WellbeingStats.formatDuration(30_000), "<1m");
        check("fmt min", WellbeingStats.formatDuration(42 * MIN), "42m");
        check("fmt hour", WellbeingStats.formatDuration(2 * HOUR), "2h");
        check("fmt both", WellbeingStats.formatDuration(3 * HOUR + 5 * MIN), "3h 5m");

        if (failures > 0) {
            System.out.println(failures + " WellbeingStats checks failed");
            System.exit(1);
        }
        System.out.println("WellbeingStatsTest: all checks passed");
    }
}
