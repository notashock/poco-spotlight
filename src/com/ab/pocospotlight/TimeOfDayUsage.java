package com.ab.pocospotlight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which apps the user opens at each hour of the day. Keys are "hour|package", values are open counts.
 * Pure Java so it can be tested on the JVM.
 */
final class TimeOfDayUsage {

    static final String PREF_KEY = "tod_usage";
    private static final int HOUR_CAP = 120; // when an hour's total passes this, halve it: old habits fade

    private TimeOfDayUsage() {}

    static void record(Map<String, Integer> usage, int hour, String pkg) {
        usage.merge(hour + "|" + pkg, 1, Integer::sum);
        String prefix = hour + "|";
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
     * Top apps for this hour: the hour counts x4, one hour away x2, two hours away x1 (wrapping at
     * midnight). Apps never used near this hour fill the remaining slots by all-day use.
     */
    static List<String> top(Map<String, Integer> usage, int hour, int n, Set<String> exclude) {
        Map<String, Integer> near = new HashMap<>();
        Map<String, Integer> allDay = new HashMap<>();
        for (Map.Entry<String, Integer> e : usage.entrySet()) {
            String k = e.getKey();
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
        List<String> out = new ArrayList<>(sorted(near));
        for (String pkg : sorted(allDay)) {
            if (out.size() >= n) break;
            if (!out.contains(pkg)) out.add(pkg);
        }
        return out.size() > n ? new ArrayList<>(out.subList(0, n)) : out;
    }

    private static List<String> sorted(Map<String, Integer> scores) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(scores.entrySet());
        list.sort((a, b) -> b.getValue() != a.getValue().intValue()
                ? Integer.compare(b.getValue(), a.getValue()) : a.getKey().compareTo(b.getKey()));
        List<String> out = new ArrayList<>(list.size());
        for (Map.Entry<String, Integer> e : list) out.add(e.getKey());
        return out;
    }

    static Map<String, Integer> parse(String raw) {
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

    static String serialize(Map<String, Integer> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        return sb.toString();
    }
}
