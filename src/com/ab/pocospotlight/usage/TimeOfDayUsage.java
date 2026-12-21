package com.ab.pocospotlight.usage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which apps the user opens at each hour of the day and on which weekdays. Keys:
 * "hour|pkg" opens at that hour on any day; "wD|hour|pkg" opens at that hour on weekday D (1 = Sunday, as
 * Calendar); "day|N|pkg" = 1 if the app was opened on epoch day N (kept 21 days, to tell daily from weekly apps).
 * Pure Java so it can be tested on the JVM.
 */
public final class TimeOfDayUsage {

    public static final String PREF_KEY = "tod_usage";
    /** Same key format, rebuilt from Android's usage history: values are foreground time in 5-minute units. */
    public static final String BASE_PREF_KEY = "tod_usage_base";
    private static final long UNIT_MS = 5 * 60_000L;
    private static final long MIN_VISIT_MS = 10_000L; // shorter is a glance or a bounce, not a use
    private static final int HOUR_CAP = 120; // when an hour's total passes this, halve it: old habits fade
    private static final int KEEP_DAYS = 21;
    private static final int DAILY_MIN_DAYS = 10;   // of the last 14
    private static final int WEEKLY_MIN_DAYS = 2;   // same weekday, of the last 3 weeks
    private static final int DAILY_BONUS = 3;

    private TimeOfDayUsage() {}

    /** Calendar-style weekday (1 = Sunday .. 7 = Saturday) of an epoch day (day 0 was a Thursday). */
    public static int weekday(long epochDay) {
        return (int) Math.floorMod(epochDay + 4, 7L) + 1;
    }

    public static void record(Map<String, Integer> usage, long epochDay, int hour, String pkg) {
        addCapped(usage, hour + "|", pkg);
        addCapped(usage, "w" + weekday(epochDay) + "|" + hour + "|", pkg);
        usage.put("day|" + epochDay + "|" + pkg, 1);
        usage.keySet().removeIf(k -> k.startsWith("day|") && dayOf(k) <= epochDay - KEEP_DAYS);
    }

    /** The app of any key: every key ends in "|package". */
    static String pkgOf(String key) {
        return key.substring(key.lastIndexOf('|') + 1);
    }

    private static long dayOf(String dayKey) {
        int bar = dayKey.indexOf('|', 4);
        try {
            return Long.parseLong(dayKey.substring(4, bar));
        } catch (RuntimeException e) {
            return Long.MIN_VALUE; // malformed: pruned
        }
    }

    private static void addCapped(Map<String, Integer> usage, String prefix, String pkg) {
        usage.merge(prefix + pkg, 1, Integer::sum);
        int total = 0;
        for (Map.Entry<String, Integer> e : usage.entrySet()) {
            if (e.getKey().startsWith(prefix)) total += e.getValue();
        }
        if (total <= HOUR_CAP) return;
        Iterator<Map.Entry<String, Integer>> it = usage.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Integer> e = it.next();
            if (!e.getKey().startsWith(prefix)) continue;
            int half = e.getValue() / 2;
            if (half == 0) it.remove();
            else e.setValue(half);
        }
    }

    /**
     * Top apps for this day and hour. Any-day use near the hour counts 4/2/1 for 0/1/2 hours away (wrapping
     * at midnight); use on this same weekday counts three times more (x4 same hour, x2 one hour away).
     * Daily apps get a small bonus. A weekly app (used on a few fixed weekdays) is left out on its other
     * days. Apps never used near this hour fill the remaining slots by all-day use.
     * With no weekday history yet this is the plain hour ranking.
     */
    /**
     * Adds one foreground stretch of an app to a usage-history map, split at hour boundaries in the given
     * zone. Each hour slot gets ceil(time / 5 min) units, so a long session outweighs a quick open.
     */
    public static void addForeground(Map<String, Integer> base, long startMs, long endMs, String pkg, java.time.ZoneId zone) {
        if (endMs - startMs < MIN_VISIT_MS) return;
        long s = startMs;
        while (s < endMs) {
            java.time.ZonedDateTime t = java.time.Instant.ofEpochMilli(s).atZone(zone);
            long hourEnd = t.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli();
            long e = Math.min(endMs, hourEnd);
            int units = (int) ((e - s + UNIT_MS - 1) / UNIT_MS);
            long day = t.toLocalDate().toEpochDay();
            base.merge(t.getHour() + "|" + pkg, units, Integer::sum);
            base.merge("w" + weekday(day) + "|" + t.getHour() + "|" + pkg, units, Integer::sum);
            base.put("day|" + day + "|" + pkg, 1);
            s = e;
        }
    }

    /** Live opens (accessibility service) on top of the usage-history base; "day|" marks are a union. */
    public static Map<String, Integer> combine(Map<String, Integer> live, Map<String, Integer> base) {
        Map<String, Integer> out = new HashMap<>(base);
        for (Map.Entry<String, Integer> e : live.entrySet()) {
            if (e.getKey().startsWith("day|")) out.put(e.getKey(), 1);
            else out.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        return out;
    }

    public static List<String> top(Map<String, Integer> usage, long epochDay, int hour, int n, Set<String> exclude) {
        return new ArrayList<>(scored(usage, epochDay, hour, n, exclude).keySet());
    }

    /** The same ranking as top(), with each app's score (0 = filled in from all-day use). */
    public static java.util.LinkedHashMap<String, Integer> scored(Map<String, Integer> usage, long epochDay, int hour, int n,
                                                           Set<String> exclude) {
        int today = weekday(epochDay);
        Map<String, Integer> near = new HashMap<>();
        Map<String, Integer> allDay = new HashMap<>();
        Map<String, Integer> daysUsed14 = new HashMap<>();
        Map<String, int[]> daysPerWeekday = new HashMap<>(); // app -> days used on each weekday, all kept weeks
        String wPrefix = "w" + today + "|";
        for (Map.Entry<String, Integer> e : usage.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("day|")) {
                long d = dayOf(k);
                String pkg = k.substring(k.indexOf('|', 4) + 1);
                if (d > epochDay - 14) daysUsed14.merge(pkg, 1, Integer::sum);
                daysPerWeekday.computeIfAbsent(pkg, x -> new int[8])[weekday(d)]++;
                continue;
            }
            if (k.startsWith("w")) {
                if (!k.startsWith(wPrefix)) continue;
                int bar = k.indexOf('|', wPrefix.length());
                int h;
                try {
                    h = Integer.parseInt(k.substring(wPrefix.length(), bar));
                } catch (RuntimeException ex) {
                    continue;
                }
                String pkg = k.substring(bar + 1);
                if (exclude != null && exclude.contains(pkg)) continue;
                int d = Math.abs(h - hour);
                d = Math.min(d, 24 - d);
                int w = d == 0 ? 12 : d == 1 ? 6 : 0;
                if (w > 0) near.merge(pkg, e.getValue() * w, Integer::sum);
                continue;
            }
            int bar = k.indexOf('|');
            if (bar <= 0) continue;
            int h;
            try {
                h = Integer.parseInt(k.substring(0, bar));
            } catch (NumberFormatException ex) {
                continue;
            }
            String pkg = k.substring(bar + 1);
            if (exclude != null && exclude.contains(pkg)) continue;
            int d = Math.abs(h - hour);
            d = Math.min(d, 24 - d);
            int w = d == 0 ? 4 : d == 1 ? 2 : d == 2 ? 1 : 0;
            if (w > 0) near.merge(pkg, e.getValue() * w, Integer::sum);
            allDay.merge(pkg, e.getValue(), Integer::sum);
        }
        // Weekly: seen on this weekday before, or on only a few fixed weekdays, never close to every day.
        Set<String> offDay = new java.util.HashSet<>();
        for (String pkg : allDay.keySet()) {
            int days = daysUsed14.getOrDefault(pkg, 0);
            if (days >= DAILY_MIN_DAYS) {
                near.merge(pkg, DAILY_BONUS, Integer::sum);
            } else {
                int[] perWeekday = daysPerWeekday.get(pkg);
                if (perWeekday != null && perWeekday[today] == 0 && isWeekly(perWeekday)) offDay.add(pkg); // its day isn't today
            }
        }
        near.keySet().removeAll(offDay);
        java.util.LinkedHashMap<String, Integer> out = new java.util.LinkedHashMap<>();
        for (String pkg : sorted(near)) {
            if (out.size() >= n) break;
            out.put(pkg, near.get(pkg));
        }
        for (String pkg : sorted(allDay)) {
            if (offDay.contains(pkg)) continue;
            if (out.size() >= n) break;
            out.putIfAbsent(pkg, 0);
        }
        return out;
    }

    /** Each app's use over all hours. */
    static Map<String, Integer> allDay(Map<String, Integer> usage) {
        Map<String, Integer> out = new HashMap<>();
        for (Map.Entry<String, Integer> e : usage.entrySet()) {
            String k = e.getKey();
            if (Character.isDigit(k.charAt(0))) out.merge(k.substring(k.indexOf('|') + 1), e.getValue(), Integer::sum);
        }
        return out;
    }

    /** Used on one weekday at least WEEKLY_MIN_DAYS times in the kept weeks, and never on most days. */
    private static boolean isWeekly(int[] perWeekday) {
        int best = 0, days = 0;
        for (int c : perWeekday) {
            best = Math.max(best, c);
            days += c;
        }
        return best >= WEEKLY_MIN_DAYS && days < DAILY_MIN_DAYS;
    }

    private static List<String> sorted(Map<String, Integer> scores) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(scores.entrySet());
        list.sort((a, b) -> b.getValue() != a.getValue().intValue()
                ? Integer.compare(b.getValue(), a.getValue()) : a.getKey().compareTo(b.getKey()));
        List<String> out = new ArrayList<>(list.size());
        for (Map.Entry<String, Integer> e : list) out.add(e.getKey());
        return out;
    }

    public static Map<String, Integer> parse(String raw) {
        Map<String, Integer> map = new HashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        for (String line : raw.split("\n")) {
            int tab = line.lastIndexOf('\t');
            if (tab <= 0) continue;
            try {
                map.put(line.substring(0, tab), Integer.parseInt(line.substring(tab + 1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    public static String serialize(Map<String, Integer> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        return sb.toString();
    }
}
