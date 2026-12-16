package com.ab.pocospotlight;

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
        Map<String, Integer> u = new HashMap<>();
        for (int i = 0; i < 5; i++) TimeOfDayUsage.record(u, 8, "news");
        for (int i = 0; i < 3; i++) TimeOfDayUsage.record(u, 9, "mail");
        for (int i = 0; i < 9; i++) TimeOfDayUsage.record(u, 21, "netflix");
        check("morning order", TimeOfDayUsage.top(u, 8, 3, null), "[news, mail, netflix]");
        check("night first", TimeOfDayUsage.top(u, 22, 1, null), "[netflix]");
        check("wraps midnight", TimeOfDayUsage.top(u, 23, 1, null), "[netflix]");
        check("exclude", TimeOfDayUsage.top(u, 8, 1, Collections.singleton("news")), "[mail]");
        List<String> fill = TimeOfDayUsage.top(u, 14, 3, null);
        check("fills by all-day use", fill, "[netflix, news, mail]");
        Map<String, Integer> cap = new HashMap<>();
        for (int i = 0; i < 121; i++) TimeOfDayUsage.record(cap, 7, "a");
        check("hour decays", cap.get("7|a"), 60);
        check("roundtrip", TimeOfDayUsage.parse(TimeOfDayUsage.serialize(u)), u);
        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All TimeOfDayUsage checks passed");
    }
}
