package com.ab.pocospotlight.usage;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class TimeOfDayUsageTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!String.valueOf(actual).equals(String.valueOf(expected))) {
            failures++;
            System.out.println("FAIL " + name + ": got " + actual + ", expected " + expected);
        }
    }

    public static void main(String[] args) {
        final long D = 20_000;
        Map<String, Integer> u = new HashMap<>();
        for (int i = 0; i < 5; i++) TimeOfDayUsage.record(u, D, 8, "news");
        for (int i = 0; i < 3; i++) TimeOfDayUsage.record(u, D, 9, "mail");
        for (int i = 0; i < 9; i++) TimeOfDayUsage.record(u, D, 21, "netflix");
        check("morning order", TimeOfDayUsage.top(u, D, 8, 3, null), "[news, mail, netflix]");
        check("night first", TimeOfDayUsage.top(u, D, 22, 1, null), "[netflix]");
        check("wraps midnight", TimeOfDayUsage.top(u, D, 23, 1, null), "[netflix]");
        check("exclude", TimeOfDayUsage.top(u, D, 8, 1, Collections.singleton("news")), "[mail]");
        List<String> fill = TimeOfDayUsage.top(u, D, 14, 3, null);
        check("fills by all-day use", fill, "[netflix, news, mail]");
        Map<String, Integer> cap = new HashMap<>();
        for (int i = 0; i < 121; i++) TimeOfDayUsage.record(cap, D, 7, "a");
        check("hour decays", cap.get("7|a"), 60);
        check("weekday decays too", cap.get("w" + TimeOfDayUsage.weekday(D) + "|7|a"), 60);
        check("epoch day 0 is a Thursday", TimeOfDayUsage.weekday(0), 5);

        // A daily chat app and a Sunday-only app, both at 10:00.
        long sun = D - Math.floorMod(D - 3, 7L); // epoch day 3 was a Sunday
        check("found a Sunday", TimeOfDayUsage.weekday(sun), 1);
        Map<String, Integer> w = new HashMap<>();
        for (long d = sun - 13; d <= sun; d++) TimeOfDayUsage.record(w, d, 10, "chat");
        for (long d : new long[]{sun - 14, sun - 7}) {
            for (int i = 0; i < 3; i++) TimeOfDayUsage.record(w, d, 10, "church");
        }
        check("weekly app first on its day", TimeOfDayUsage.top(w, sun, 10, 2, null), "[church, chat]");
        check("weekly app gone the next day", TimeOfDayUsage.top(w, sun + 1, 10, 5, null), "[chat]");
        TimeOfDayUsage.record(w, sun + 30, 10, "chat");
        // Usage history: a 70-minute session from 09:30 splits into 30 min at 9 and 40 min at 10.
        java.time.ZoneId utc = java.time.ZoneOffset.UTC;
        long nineThirty = sun * 86_400_000L + 9 * 3_600_000L + 30 * 60_000L;
        Map<String, Integer> base = new HashMap<>();
        TimeOfDayUsage.addForeground(base, nineThirty, nineThirty + 70 * 60_000L, "maps", utc);
        TimeOfDayUsage.addForeground(base, nineThirty, nineThirty + 5_000L, "blip", utc);
        check("hour 9 time", base.get("9|maps"), 6);
        check("hour 10 time", base.get("10|maps"), 8);
        check("weekday slot", base.get("w1|10|maps"), 8);
        check("short visit ignored", base.containsKey("9|blip"), false);
        Map<String, Integer> both = TimeOfDayUsage.combine(w, base);
        check("combined adds", both.get("10|maps"), 8);
        check("long use beats opens", TimeOfDayUsage.top(both, sun, 10, 1, null), "[maps]");
        check("old days pruned", w.containsKey("day|" + (sun - 14) + "|church"), false);
        check("roundtrip", TimeOfDayUsage.parse(TimeOfDayUsage.serialize(u)), u);
        java.util.Map<String, Integer> keys = new java.util.HashMap<>();
        TimeOfDayUsage.record(keys, 20000, 9, "com.x");
        for (String k : keys.keySet()) check("app of " + k, TimeOfDayUsage.pkgOf(k), "com.x");

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All TimeOfDayUsage checks passed");
    }
}
