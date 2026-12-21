package com.ab.pocospotlight.search;

import static com.ab.pocospotlight.search.SearchMatcher.contentTerms;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What search learned from the user's picks, and every rule that reads or changes it.
 *
 * Maps (all capped, values are pick counts):
 *   hits   "title|badge" -> picks, plus "inapp:<pkg>" -> "Search in" picks for that app
 *   assoc  "query=>title|badge" -> picks after typing exactly that query
 *   terms  "word=>pkg" -> "Search in <app>" picks whose query had that word
 * The idle job adds per-app boosts and recommended "Search in" apps, both derived from hits/assoc.
 *
 * Immutable: each change returns a new instance, so readers on other threads never see a half update.
 * Pure Java, so the ranking rules are unit tested; SearchMemory stores it in prefs.
 */
public final class LearnedRanking {

    public static final String KEY_HITS = "learned_hits";
    public static final String KEY_ASSOC = "learned_assoc";
    public static final String KEY_TERMS = "learned_inapp_terms";
    public static final String KEY_IDLE_INAPP_RECS = "idle_recommended_inapp";
    public static final String KEY_IDLE_APP_BOOSTS = "idle_app_boosts";
    public static final String KEY_IDLE_LAST_MS = "idle_last_optimized_ms";
    public static final int MAX_ENTRIES = 100;

    public static final LearnedRanking EMPTY = new LearnedRanking(
            Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), "");

    public final Map<String, Integer> hits;
    public final Map<String, Integer> assoc;
    public final Map<String, Integer> terms;
    public final Map<String, Integer> idleAppBoosts;
    public final String idleInAppRecs;
    private Map<String, List<Map.Entry<String, Integer>>> assocByItem; // built lazily, once per instance

    public LearnedRanking(Map<String, Integer> hits, Map<String, Integer> assoc, Map<String, Integer> terms,
                   Map<String, Integer> idleAppBoosts, String idleInAppRecs) {
        this.hits = Collections.unmodifiableMap(hits);
        this.assoc = Collections.unmodifiableMap(assoc);
        this.terms = Collections.unmodifiableMap(terms);
        this.idleAppBoosts = Collections.unmodifiableMap(idleAppBoosts);
        this.idleInAppRecs = idleInAppRecs != null ? idleInAppRecs : "";
    }

    LearnedRanking withIdle(Map<String, Integer> hits, Map<String, Integer> assoc,
                            Map<String, Integer> idleAppBoosts, String idleInAppRecs) {
        return new LearnedRanking(hits, assoc, terms, idleAppBoosts, idleInAppRecs);
    }

    // ---- reading ----

    /** Rank bonus for showing this item for this query (higher = earlier). */
    public int boost(String qLower, String titleLower, String badge) {
        int boost = 0;
        String itemKey = titleLower + "|" + badge;
        Integer c = hits.get(itemKey);
        if (c != null && c > 0) boost += Math.min(180, c * 18);
        if (qLower == null || qLower.isEmpty()) return boost;
        Integer ac = assoc.get(qLower + "=>" + itemKey);
        if (ac != null && ac > 0) return boost + Math.min(300, ac * 60);
        // Prefix-learned: picked WhatsApp after typing "whatsapp", so "wh" boosts it too.
        List<Map.Entry<String, Integer>> learned = assocByItem().get(itemKey);
        if (learned != null) {
            for (Map.Entry<String, Integer> e : learned) {
                String q = e.getKey();
                if (q.startsWith(qLower) || qLower.startsWith(q)) return boost + Math.min(160, e.getValue() * 32);
            }
        }
        return boost;
    }

    /** Contacts are learned by ID, so a rename keeps the learning. Older picks were stored by name. */
    public int contactBoost(String qLower, String nameLower, String contactId) {
        return Math.max(boost(qLower, contactKey(contactId), "Contact"), boost(qLower, nameLower, "Contact"));
    }

    static String contactKey(String contactId) { return "contact#" + contactId; }

    /** Times this app was picked, plus the idle job's boost: orders suggested apps. */
    public int appPicks(String titleLower) {
        Integer h = hits.get(titleLower + "|App");
        Integer i = idleAppBoosts.get(titleLower);
        return (h != null ? h : 0) + (i != null ? i : 0);
    }

    public int inAppPicks(String pkg) {
        Integer h = hits.get("inapp:" + pkg);
        return h != null ? h : 0;
    }

    public int idleAppBoost(String titleLower) {
        Integer v = titleLower != null ? idleAppBoosts.get(titleLower) : null;
        return v != null ? v : 0;
    }

    /** package -> boost from earlier "Search in" picks whose words match (or start with) the typed words. */
    public Map<String, Integer> inAppAffinity(String qLower) {
        Map<String, Integer> out = new HashMap<>();
        if (terms.isEmpty()) return out;
        List<String> typed = contentTerms(qLower, null);
        for (Map.Entry<String, Integer> e : terms.entrySet()) {
            String k = e.getKey();
            int sep = k.indexOf("=>");
            if (sep <= 0) continue;
            String word = k.substring(0, sep);
            for (String t : typed) {
                if (word.equals(t) || word.startsWith(t)) {
                    out.merge(k.substring(sep + 2), Math.min(150, e.getValue() * 60), Integer::sum);
                    break;
                }
            }
        }
        for (Map.Entry<String, Integer> e : out.entrySet()) e.setValue(Math.min(300, e.getValue()));
        return out;
    }

    // itemKey -> [(learned query, count)], instead of scanning assoc for every item on every keystroke.
    private synchronized Map<String, List<Map.Entry<String, Integer>>> assocByItem() {
        if (assocByItem == null) {
            Map<String, List<Map.Entry<String, Integer>>> idx = new HashMap<>();
            for (Map.Entry<String, Integer> e : assoc.entrySet()) {
                String k = e.getKey();
                int sep = k.indexOf("=>");
                if (sep > 0) {
                    idx.computeIfAbsent(k.substring(sep + 2), x -> new ArrayList<>())
                            .add(new AbstractMap.SimpleImmutableEntry<>(k.substring(0, sep), e.getValue()));
                }
            }
            assocByItem = idx;
        }
        return assocByItem;
    }

    // ---- learning ----

    /**
     * After the user opens an item. "In-App" ("Search in X for …") titles embed the query, so they learn
     * through "inapp:<pkg>" and the word map instead of becoming one-off keys that push real learning out.
     * appTitleLower: the target app's name, so its own words aren't learned as content.
     */
    LearnedRanking withPick(String query, String title, String badge, String appPackage,
                            boolean slashCommand, String appTitleLower) {
        if (title == null) return this;
        String itemKey = title.toLowerCase(Locale.ROOT) + "|" + (badge != null ? badge : "");
        boolean inApp = "In-App".equals(badge);
        boolean hasPkg = appPackage != null && !appPackage.isEmpty();
        Map<String, Integer> h = new HashMap<>(hits);
        Map<String, Integer> t = terms;
        if (!inApp) {
            h.merge(itemKey, 1, (a, b) -> Math.min(50, a + b));
        } else if (query != null && appPackage != null) {
            t = new HashMap<>(terms);
            for (String w : contentTerms(query.toLowerCase(Locale.ROOT), appTitleLower != null ? appTitleLower : "")) {
                t.merge(w + "=>" + appPackage, 1, (a, b) -> Math.min(20, a + b));
            }
            trim(t);
        }
        if ((inApp || slashCommand) && hasPkg) {
            h.merge("inapp:" + appPackage, 3, (a, b) -> Math.min(60, a + b));
        }
        trim(h);
        Map<String, Integer> as = assoc;
        if (!inApp && query != null && !query.trim().isEmpty()) {
            as = new HashMap<>(assoc);
            as.merge(query.trim().toLowerCase(Locale.ROOT) + "=>" + itemKey, 1, (a, b) -> Math.min(20, a + b));
            trim(as);
        }
        return new LearnedRanking(h, as, t, idleAppBoosts, idleInAppRecs);
    }

    /** Everything learned about oldKey ("name|badge") moves to newKey, added to what is there. */
    LearnedRanking withMoved(String oldKey, String newKey) {
        Map<String, Integer> h = new HashMap<>(), as = new HashMap<>();
        for (Map.Entry<String, Integer> e : hits.entrySet()) {
            h.merge(e.getKey().equals(oldKey) ? newKey : e.getKey(), e.getValue(), (a, b) -> Math.min(50, a + b));
        }
        for (Map.Entry<String, Integer> e : assoc.entrySet()) {
            String k = e.getKey();
            if (k.endsWith("=>" + oldKey)) k = k.substring(0, k.length() - oldKey.length()) + newKey;
            as.merge(k, e.getValue(), (a, b) -> Math.min(20, a + b));
        }
        return new LearnedRanking(h, as, terms, idleAppBoosts, idleInAppRecs);
    }

    /** Without apps that were removed: pkgs by package, titles by lower-case name. */
    LearnedRanking without(java.util.Set<String> pkgs, java.util.Set<String> titles) {
        Map<String, Integer> h = new HashMap<>(hits), as = new HashMap<>(assoc), t = new HashMap<>(terms),
                boosts = new HashMap<>(idleAppBoosts);
        h.keySet().removeIf(k -> isAppIn(k, titles) || (k.startsWith("inapp:") && pkgs.contains(k.substring(6))));
        as.keySet().removeIf(k -> isAppIn(k.substring(k.indexOf("=>") + 2), titles));
        t.keySet().removeIf(k -> pkgs.contains(k.substring(k.indexOf("=>") + 2)));
        boosts.keySet().removeIf(titles::contains);
        return new LearnedRanking(h, as, t, boosts, idleInAppRecs);
    }

    private static boolean isAppIn(String itemKey, java.util.Set<String> titles) {
        int bar = itemKey.lastIndexOf('|');
        if (bar < 0) return false;
        String badge = itemKey.substring(bar + 1);
        return ("App".equals(badge) || "Suggested".equals(badge)) && titles.contains(itemKey.substring(0, bar));
    }

    /** Apps learned by package: "Search in" picks and their words. */
    java.util.Set<String> packages() {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String k : hits.keySet()) if (k.startsWith("inapp:")) out.add(k.substring(6));
        for (String k : terms.keySet()) out.add(k.substring(k.indexOf("=>") + 2));
        return out;
    }

    /** Keeps the MAX_ENTRIES biggest counts. */
    public static void trim(Map<String, Integer> map) {
        if (map.size() <= MAX_ENTRIES) return;
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(map.entrySet());
        entries.sort(Comparator.comparingInt(Map.Entry::getValue));
        int toRemove = map.size() - MAX_ENTRIES;
        List<String> drop = new ArrayList<>();
        for (int i = 0; i < toRemove; i++) drop.add(entries.get(i).getKey());
        for (String k : drop) map.remove(k);
    }

    // ---- idle job (runs while charging) ----

    /** Result of the idle pass: pruned maps plus the boosts search reads until the next pass. */
    public static final class IdlePass {
        public final Map<String, Integer> hits = new HashMap<>();
        public final Map<String, Integer> assoc = new HashMap<>();
        public int hitsRemoved, assocRemoved;
        public boolean hitsChanged, assocChanged;
        public final Map<String, Integer> appBoosts = new HashMap<>(); // app title lower -> 1..15
        public List<String> topApps = new ArrayList<>();
        public List<String> topInApp = new ArrayList<>();
    }

    /** Drops 1-pick noise from big maps, decays runaway counts, and scores apps and "Search in" targets. */
    public static IdlePass idlePass(Map<String, Integer> hitsIn, Map<String, Integer> assocIn) {
        IdlePass r = new IdlePass();
        r.hits.putAll(hitsIn);
        r.assoc.putAll(assocIn);
        if (r.hits.size() > 60) {
            List<String> drop = new ArrayList<>();
            for (Map.Entry<String, Integer> e : r.hits.entrySet()) {
                if (e.getValue() <= 1) drop.add(e.getKey());
                else if (e.getValue() > 40) { e.setValue(e.getValue() - 1); r.hitsChanged = true; }
            }
            for (String k : drop) r.hits.remove(k);
            r.hitsRemoved = drop.size();
        }
        if (r.assoc.size() > 45) {
            List<String> drop = new ArrayList<>();
            for (Map.Entry<String, Integer> e : r.assoc.entrySet()) if (e.getValue() <= 1) drop.add(e.getKey());
            for (String k : drop) r.assoc.remove(k);
            r.assocRemoved = drop.size();
        }
        r.hitsChanged |= r.hitsRemoved > 0;
        r.assocChanged = r.assocRemoved > 0;

        Map<String, Double> appScores = new HashMap<>();
        Map<String, Double> inAppScores = new HashMap<>();
        for (Map.Entry<String, Integer> e : r.hits.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("inapp:")) inAppScores.merge(k.substring(6), e.getValue() * 1.5, Double::sum);
            else if (k.endsWith("|App")) appScores.merge(k.substring(0, k.length() - 4), e.getValue() * 1.2, Double::sum);
        }
        for (Map.Entry<String, Integer> e : r.assoc.entrySet()) {
            String k = e.getKey();
            int sep = k.indexOf("=>");
            if (sep <= 0) continue;
            String target = k.substring(sep + 2);
            if (!target.endsWith("|App")) continue;
            double weight = e.getValue() * (k.substring(0, sep).length() >= 4 ? 1.4 : 1.0);
            appScores.merge(target.substring(0, target.length() - 4), weight, Double::sum);
        }
        r.topApps = topKeys(appScores, 8);
        r.topInApp = topKeys(inAppScores, 6);
        double max = 1.0;
        for (double v : appScores.values()) max = Math.max(max, v);
        for (Map.Entry<String, Double> e : appScores.entrySet()) {
            int boost = (int) Math.min(15, Math.round(e.getValue() / max * 15.0));
            if (boost > 0) r.appBoosts.put(e.getKey(), boost);
        }
        return r;
    }

    private static List<String> topKeys(Map<String, Double> scores, int limit) {
        List<Map.Entry<String, Double>> list = new ArrayList<>(scores.entrySet());
        list.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) out.add(list.get(i).getKey());
        return out;
    }
}
