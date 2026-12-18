package com.ab.pocospotlight.usage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Installed/removed app history: compares the launchable apps now with the last saved snapshot.
 * A snapshot diff (not only package broadcasts) also catches changes made while the app wasn't running.
 * Pure Java so it can be tested on the JVM.
 */
public final class AppChanges {

    public static final String LOG_FILE = "app_changes.log";
    public static final String PREF_SNAPSHOT = "app_snapshot";

    /** One "pkg\tlabel" line per app. */
    public static String encode(Map<String, String> apps) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(apps).entrySet()) {
            sb.append(e.getKey()).append('\t').append(clean(e.getValue())).append('\n');
        }
        return sb.toString();
    }

    public static Map<String, String> decode(String raw) {
        Map<String, String> out = new TreeMap<>();
        if (raw == null) return out;
        for (String line : raw.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab > 0) out.put(line.substring(0, tab), line.substring(tab + 1));
        }
        return out;
    }

    /** Log lines "stamp\tInstalled|Removed\tlabel\tpkg", removals first. */
    public static List<String> diff(Map<String, String> before, Map<String, String> now, String stamp) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : new TreeMap<>(before).entrySet()) {
            if (!now.containsKey(e.getKey())) out.add(stamp + "\tRemoved\t" + clean(e.getValue()) + "\t" + e.getKey());
        }
        for (Map.Entry<String, String> e : new TreeMap<>(now).entrySet()) {
            if (!before.containsKey(e.getKey())) out.add(stamp + "\tInstalled\t" + clean(e.getValue()) + "\t" + e.getKey());
        }
        return out;
    }

    private static String clean(String label) {
        return label == null ? "" : label.replace('\t', ' ').replace('\n', ' ');
    }

    private AppChanges() {}
}
