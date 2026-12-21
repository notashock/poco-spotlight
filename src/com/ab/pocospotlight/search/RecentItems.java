package com.ab.pocospotlight.search;

import static com.ab.pocospotlight.search.SearchMatcher.extractInitials;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The "recently opened" list kept in the "recent_items" pref: its row format and the rule for adding
 * a row. The search screen, the accessibility service and Quickball all read or write it through here.
 * Pure Java, so the format and dedupe rule are unit tested.
 */
public final class RecentItems {

    public static final String PREF_KEY = "recent_items";
    /** Kept for apps and for everything else separately: app switches would push contacts and files out. */
    public static final int MAX = 15;

    public static final class Entry {
        public final String title;
        final String titleLower;
        final String initials;
        final String subtitle;
        public final String badge;
        public final String appPackage;
        final String folderKey;
        final String queryLower;
        public final String intentUri;

        public Entry(String title, String subtitle, String badge, String appPackage,
              String folderKey, String queryUsed, String intentUri) {
            this.title = clean(title);
            this.titleLower = this.title.toLowerCase(Locale.ROOT);
            this.initials = extractInitials(this.titleLower);
            this.subtitle = clean(subtitle);
            this.badge = clean(badge);
            this.appPackage = clean(appPackage);
            this.folderKey = clean(folderKey);
            this.queryLower = clean(queryUsed).toLowerCase(Locale.ROOT);
            this.intentUri = clean(intentUri);
        }

        public boolean isApp() {
            return "App".equals(badge) || "Suggested".equals(badge);
        }

        public boolean isContact() { return "Contact".equals(badge); }

        public boolean isFile() { return "File".equals(badge) || "Recent".equals(badge) || "Folder".equals(badge); }
    }

    public static List<Entry> decode(String raw) {
        List<Entry> list = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return list;
        // Builds compiled without -encoding UTF-8 saved "•"/"—" garbled; repair those saved rows on read.
        raw = raw.replace("â€¢", "•").replace("â€”", "—");
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\t", -1);
            if (p.length >= 7) list.add(new Entry(p[0], p[1], p[2], p[3], p[4], p[5], p[6]));
        }
        return list;
    }

    public static String encode(List<Entry> list) {
        StringBuilder sb = new StringBuilder();
        for (Entry r : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(r.title).append('\t').append(r.subtitle).append('\t').append(r.badge).append('\t')
              .append(r.appPackage).append('\t').append(r.folderKey).append('\t')
              .append(r.queryLower).append('\t').append(r.intentUri);
        }
        return sb.toString();
    }

    /** New list with entry first: drops the same app (by package) or the same title+badge, keeps MAX apps and MAX others. */
    public static List<Entry> push(List<Entry> list, Entry entry) {
        List<Entry> out = new ArrayList<>();
        out.add(entry);
        int apps = entry.isApp() ? 1 : 0, others = 1 - apps;
        for (Entry ex : list) {
            boolean sameApp = entry.isApp() && ex.isApp() && !entry.appPackage.isEmpty()
                    && entry.appPackage.equals(ex.appPackage);
            boolean sameRow = ex.titleLower.equals(entry.titleLower) && ex.badge.equals(entry.badge);
            if (sameApp || sameRow) continue;
            if (ex.isApp() ? ++apps <= MAX : ++others <= MAX) out.add(ex);
        }
        return out;
    }

    /** Row the accessibility service adds when an app comes to the front. */
    public static Entry app(String label, String pkg, String launchUri) {
        return new Entry(label, "Application", "App", pkg, "", "", launchUri);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }

    private RecentItems() {}
}
