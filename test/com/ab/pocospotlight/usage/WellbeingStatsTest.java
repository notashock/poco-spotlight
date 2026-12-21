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

    private static WellbeingStats.Day[] week(long... totals) {
        WellbeingStats.Day[] days = new WellbeingStats.Day[totals.length];
        for (int i = 0; i < totals.length; i++) {
            days[i] = new WellbeingStats.Day(0);
            days[i].totalMs = totals[i];
        }
        return days;
    }

    /** Three days: two full ones and today. */
    private static void habits(ZoneId zone, long d0, Set<String> skip) {
        long d1 = d0 + 24 * HOUR, d2 = d1 + 24 * HOUR, d3 = d2 + 24 * HOUR;
        long s = 1000L;
        List<WellbeingStats.Event> ev = new ArrayList<>();
        // The evening before the first day: 22:50 to 23:20, only 20 min of it is night.
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 - 70 * MIN, "video"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d0 - 40 * MIN, null));
        // In use across 5 AM: first use is 5 AM, night use stops there.
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 5 * HOUR - 10 * MIN, "video"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d0 + 5 * HOUR + 10 * MIN, null));
        // Two screens of 40 s each in one app: one 80 s visit, not two quick checks.
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 10 * HOUR, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.BG, d0 + 10 * HOUR + 40 * s, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 10 * HOUR + 40 * s, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d0 + 10 * HOUR + 80 * s, null));
        // Quick checks: 20 s then home, 30 s then another app, 15 s then screen off.
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 12 * HOUR, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.BG, d0 + 12 * HOUR + 20 * s, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 12 * HOUR + 20 * s, "launcher"));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 12 * HOUR + 30 * s, "chat"));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d0 + 12 * HOUR + 60 * s, "mail"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d0 + 12 * HOUR + 75 * s, null));
        // Day 1: video 20 min. Today: video 1 h, and chat still open for 10 s.
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d1 + 7 * HOUR, "video"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d1 + 7 * HOUR + 20 * MIN, null));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d2 + 8 * HOUR, "video"));
        ev.add(new WellbeingStats.Event(WellbeingStats.SCREEN_OFF, d2 + 9 * HOUR, null));
        ev.add(new WellbeingStats.Event(WellbeingStats.FG, d2 + 10 * HOUR, "chat"));
        WellbeingStats.Day[] d = WellbeingStats.compute(ev, new long[]{d0, d1, d2, d3}, d2 + 10 * HOUR + 10 * s, skip, zone);
        check("night use from the evening before the first day", d[0].nightMs, 20 * MIN + 10 * MIN);
        check("evening before is not in the day total", d[0].totalMs, 20 * MIN + 80 * s + 65 * s);
        check("first use when already on at 5 AM", d[0].firstUseMs, 5 * HOUR);
        check("quick checks", d[0].quickChecks, 3);
        check("open visit is not a quick check yet", d[2].quickChecks, 0);
        check("usual first use skips today", WellbeingStats.usual(d, x -> x.firstUseMs), 6 * HOUR);
        check("usual rounds", WellbeingStats.usual(d, x -> x.quickChecks), 2L);
        check("usual without values", WellbeingStats.usual(d, x -> -1L), -1L);
        WellbeingStats.Change c = WellbeingStats.biggestIncrease(d, 2);
        check("biggest increase app", c == null ? null : c.pkg, "video");
        check("biggest increase amount", c == null ? null : c.extraMs, 40 * MIN);
        check("small change is not reported", WellbeingStats.biggestIncrease(d, 0), null);
    }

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
        check("night use before midnight belongs to the next day", b.nightMs, HOUR);
        check("no night use the first night", a.nightMs, 0L);
        check("first use", a.firstUseMs, 9 * HOUR);
        check("first use ignores past-midnight use", b.firstUseMs, 8 * HOUR);
        check("no quick checks in long visits", a.quickChecks, 0);
        check("time per unlock", a.perUnlockMs(), 75 * MIN);
        check("time per unlock without unlocks", b.perUnlockMs(), -1L);
        habits(zone, d0, skip);
        check("empty day peak", new WellbeingStats.Day(0).peakHour(), -1);

        // Average: 4 h and 2 h days count; the unused day and today's unfinished 30 min do not.
        check("average skips empty days and today", WellbeingStats.averageMs(week(4 * HOUR, 0, 2 * HOUR, 30 * MIN)), 3 * HOUR);
        check("full days used", WellbeingStats.fullDaysUsed(week(4 * HOUR, 0, 2 * HOUR, 30 * MIN)), 2);
        check("average with nothing today", WellbeingStats.averageMs(week(4 * HOUR, 2 * HOUR, 0)), 3 * HOUR);
        check("no average from today alone", WellbeingStats.averageMs(week(0, 0, 30 * MIN)), 0L);
        check("no full days from today alone", WellbeingStats.fullDaysUsed(week(0, 0, 30 * MIN)), 0);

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
