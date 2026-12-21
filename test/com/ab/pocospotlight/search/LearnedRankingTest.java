package com.ab.pocospotlight.search;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Plain-JVM self-check for LearnedRanking and RecentItems. */
public class LearnedRankingTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    public static void main(String[] args) {
        LearnedRanking l = LearnedRanking.EMPTY;
        check("empty boost", l.boost("wh", "whatsapp", "App"), 0);

        // Picking WhatsApp after typing "whatsapp": hit + exact query association.
        l = l.withPick("whatsapp", "WhatsApp", "App", "com.whatsapp", false, "whatsapp");
        check("hit counted", l.hits.get("whatsapp|App"), 1);
        check("assoc counted", l.assoc.get("whatsapp=>whatsapp|App"), 1);
        check("exact query boost", l.boost("whatsapp", "whatsapp", "App"), 18 + 60);
        check("prefix query boost", l.boost("wh", "whatsapp", "App"), 18 + 32);
        check("unrelated query", l.boost("zz", "whatsapp", "App"), 18);
        check("other badge", l.boost("whatsapp", "whatsapp", "Contact"), 0);
        check("app picks", l.appPicks("whatsapp"), 1);

        // Caps
        LearnedRanking c = LearnedRanking.EMPTY;
        for (int i = 0; i < 80; i++) c = c.withPick("x", "X", "App", null, false, null);
        check("hit cap", c.hits.get("x|App"), 50);
        check("assoc cap", c.assoc.get("x=>x|App"), 20);
        check("boost cap", c.boost("x", "x", "App"), 180 + 300);

        // "Search in" picks learn words per app, not the one-off title.
        LearnedRanking s = LearnedRanking.EMPTY.withPick("lofi beats", "Search YouTube for lofi beats", "In-App",
                "com.google.android.youtube", false, "youtube");
        check("in-app title not a hit", s.hits.containsKey("search youtube for lofi beats|In-App"), false);
        check("in-app no assoc", s.assoc.isEmpty(), true);
        check("in-app picks", s.inAppPicks("com.google.android.youtube"), 3);
        check("affinity by word", s.inAppAffinity("lofi").get("com.google.android.youtube") != null, true);
        check("no affinity", s.inAppAffinity("pizza").isEmpty(), true);

        // Trim keeps the biggest counts.
        Map<String, Integer> big = new HashMap<>();
        for (int i = 0; i < 120; i++) big.put("k" + i, i);
        LearnedRanking.trim(big);
        check("trim size", big.size(), LearnedRanking.MAX_ENTRIES);
        check("trim drops smallest", big.containsKey("k0"), false);
        check("trim keeps biggest", big.containsKey("k119"), true);

        // Idle pass prunes 1-pick noise once maps are big and boosts the top app.
        Map<String, Integer> hits = new HashMap<>();
        for (int i = 0; i < 70; i++) hits.put("noise" + i + "|App", 1);
        hits.put("maps|App", 45);
        hits.put("inapp:com.spotify.music", 9);
        LearnedRanking.IdlePass pass = LearnedRanking.idlePass(hits, new HashMap<>());
        check("noise pruned", pass.hitsRemoved, 70);
        check("decayed", pass.hits.get("maps|App"), 44);
        check("top app", pass.topApps.get(0), "maps");
        check("top app boost", pass.appBoosts.get("maps"), 15);
        check("top in-app", pass.topInApp.get(0), "com.spotify.music");
        check("idle input untouched", hits.size(), 72);

        // Contacts: learned by ID, so a rename keeps it and a new contact with the old name does not inherit it.
        LearnedRanking byName = LearnedRanking.EMPTY.withPick("rav", "Ravi", "Contact", null, false, "");
        int nameBoost = byName.contactBoost("rav", "ravi", "7");
        check("old name-based learning still counts", nameBoost > 0, true);
        LearnedRanking byId = byName.withMoved("ravi|Contact", "contact#7|Contact").withPick("rav", "contact#7", "Contact", null, false, "");
        check("moved to the id and grew", byId.contactBoost("rav", "ravi", "7") > nameBoost, true);
        check("renamed contact keeps learning", byId.contactBoost("rav", "ravi kumar", "7"), byId.contactBoost("rav", "ravi", "7"));
        check("same name, other contact: nothing", byId.contactBoost("rav", "ravi", "8"), 0);

        // Apps: a removal forgets every trace of that app only; a new name keeps the learning.
        LearnedRanking apps = LearnedRanking.EMPTY.withPick("ma", "Maps", "App", "com.maps", false, "")
                .withPick("ma", "Mail", "App", "com.mail", false, "").withPick("ma", "Maps", "File", null, false, "")
                .withPick("lofi beats", "Search in Tunes", "In-App", "com.tunes", false, "tunes");
        LearnedRanking gone = apps.without(java.util.Collections.singleton("com.tunes"), java.util.Collections.singleton("maps"));
        check("removed app forgotten", gone.boost("ma", "maps", "App"), 0);
        check("file with that name kept", gone.boost("ma", "maps", "File"), apps.boost("ma", "maps", "File"));
        check("other app kept", gone.boost("ma", "mail", "App"), apps.boost("ma", "mail", "App"));
        check("search-in learning forgotten", gone.packages().size() + gone.terms.size(), 0);
        check("nothing removed: same counts", apps.without(java.util.Collections.emptySet(),
                java.util.Collections.emptySet()).hits.equals(apps.hits), true);
        LearnedRanking named = apps.withMoved("maps|App", "maps go|App");
        check("new app name keeps learning", named.boost("ma", "maps go", "App"), apps.boost("ma", "maps", "App"));
        check("old app name empty", named.boost("ma", "maps", "App"), 0);

        // Recents: round trip, dedupe, cap.
        List<RecentItems.Entry> r = new ArrayList<>();
        r = RecentItems.push(r, RecentItems.app("Maps", "com.maps", "intent:#1"));
        r = RecentItems.push(r, new RecentItems.Entry("Notes.pdf", "Docs", "File", "", "docs/", "Notes", "content://x"));
        r = RecentItems.push(r, new RecentItems.Entry("Maps", "Application", "Suggested", "com.maps", "", "ma", "intent:#2"));
        check("same app deduped", r.size(), 2);
        check("newest first", r.get(0).intentUri, "intent:#2");
        List<RecentItems.Entry> back = RecentItems.decode(RecentItems.encode(r));
        check("round trip size", back.size(), 2);
        check("round trip query", back.get(1).queryLower, "notes");
        check("tabs cleaned", new RecentItems.Entry("a\tb", null, null, null, null, null, null).title, "a b");
        for (int i = 0; i < 30; i++) r = RecentItems.push(r, RecentItems.app("App" + i, "p" + i, "u"));
        check("app cap, the file stays", r.size(), RecentItems.MAX + 1);
        check("file outlives app switches", r.get(r.size() - 1).title, "Notes.pdf");
        for (int i = 0; i < 30; i++) r = RecentItems.push(r, new RecentItems.Entry("F" + i, "", "File", "", "", "", "u"));
        check("other rows capped too", r.size(), 2 * RecentItems.MAX);
        check("garbled bullet repaired", RecentItems.decode("a\tx â€¢ y\tFile\t\t\t\tu").get(0).subtitle, "x • y");

        if (failures > 0) {
            System.out.println(failures + " LearnedRanking check(s) failed");
            System.exit(1);
        }
        System.out.println("All LearnedRanking checks passed");
    }
}
