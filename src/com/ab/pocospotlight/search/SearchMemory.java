package com.ab.pocospotlight.search;

import com.ab.pocospotlight.usage.*;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Everything search remembers between opens: learned picks, recently opened items and folders, and
 * the chat number picked per person. Owns the prefs keys and keeps one in-memory copy per process;
 * the rules live in LearnedRanking and RecentItems.
 */
public final class SearchMemory {

    public static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_RECENT_FOLDERS = "recent_folders";
    private static final String KEY_PICK_POSITIONS = "search_pick_positions";
    private static final int MAX_RECENT_FOLDERS = 10;

    private static volatile LearnedRanking sLearned;
    private static volatile long sIdleLoadedAtMs = -1L;
    private static volatile List<RecentItems.Entry> sRecents;
    private static volatile List<String> sFolders;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Loads whatever isn't in memory yet. Returns true when the learned state changed (callers drop cached results). */
    public static boolean ensureLoaded(Context ctx) {
        if (sRecents == null) sRecents = RecentItems.decode(prefs(ctx).getString(RecentItems.PREF_KEY, ""));
        if (sFolders == null) sFolders = decodeLines(prefs(ctx).getString(KEY_RECENT_FOLDERS, ""));
        return refreshIdleLayer(ctx);
    }

    /**
     * Picks up the idle job's last pass. It may have pruned the learned maps, so they are reloaded too,
     * or our stale copy would overwrite the pruning on the next pick.
     */
    public static synchronized boolean refreshIdleLayer(Context ctx) {
        SharedPreferences p = prefs(ctx);
        long lastMs = p.getLong(LearnedRanking.KEY_IDLE_LAST_MS, 0L);
        if (sLearned != null && lastMs == sIdleLoadedAtMs) return false;
        sLearned = new LearnedRanking(
                TimeOfDayUsage.parse(p.getString(LearnedRanking.KEY_HITS, "")),
                TimeOfDayUsage.parse(p.getString(LearnedRanking.KEY_ASSOC, "")),
                TimeOfDayUsage.parse(p.getString(LearnedRanking.KEY_TERMS, "")),
                TimeOfDayUsage.parse(p.getString(LearnedRanking.KEY_IDLE_APP_BOOSTS, "")),
                p.getString(LearnedRanking.KEY_IDLE_INAPP_RECS, ""));
        sIdleLoadedAtMs = lastMs;
        return true;
    }

    /** Never null; empty until loaded. */
    public static LearnedRanking learned() {
        LearnedRanking l = sLearned;
        return l != null ? l : LearnedRanking.EMPTY;
    }

    public static synchronized void recordPick(Context ctx, String query, String title, String badge,
                                        String appPackage, boolean slashCommand, String appTitleLower) {
        refreshIdleLayer(ctx);
        LearnedRanking before = learned();
        save(ctx, before, before.withPick(query, title, badge, appPackage, slashCommand, appTitleLower));
    }

    /** A picked contact is learned by ID; what was learned under its name moves there first. */
    public static synchronized void recordContactPick(Context ctx, String query, String name, String contactId) {
        refreshIdleLayer(ctx);
        LearnedRanking before = learned();
        String key = LearnedRanking.contactKey(contactId);
        save(ctx, before, before.withMoved(name.toLowerCase(java.util.Locale.ROOT) + "|Contact", key + "|Contact")
                .withPick(query, key, "Contact", null, false, ""));
    }

    public static synchronized java.util.Set<String> learnedPackages(Context ctx) {
        refreshIdleLayer(ctx);
        return learned().packages();
    }

    /** Drops removed apps from what was learned and from recents; renamed (old -> new name) keep their learning. */
    public static synchronized void forgetApps(Context ctx, java.util.Set<String> pkgs, java.util.Set<String> titles,
                                               java.util.Map<String, String> renamed) {
        refreshIdleLayer(ctx);
        LearnedRanking before = learned(), after = before.without(pkgs, titles);
        for (java.util.Map.Entry<String, String> e : renamed.entrySet()) {
            for (String badge : new String[]{"|App", "|Suggested"}) {
                after = after.withMoved(e.getKey() + badge, e.getValue() + badge);
            }
        }
        save(ctx, before, after);
        List<RecentItems.Entry> list = new ArrayList<>(
                RecentItems.decode(prefs(ctx).getString(RecentItems.PREF_KEY, "")));
        if (list.removeIf(r -> pkgs.contains(r.appPackage))) {
            sRecents = list;
            prefs(ctx).edit().putString(RecentItems.PREF_KEY, RecentItems.encode(list)).apply();
        }
    }

    private static void save(Context ctx, LearnedRanking before, LearnedRanking after) {
        if (after == before) return;
        sLearned = after;
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (!after.hits.equals(before.hits)) ed.putString(LearnedRanking.KEY_HITS, TimeOfDayUsage.serialize(after.hits));
        if (!after.assoc.equals(before.assoc)) ed.putString(LearnedRanking.KEY_ASSOC, TimeOfDayUsage.serialize(after.assoc));
        if (!after.terms.equals(before.terms)) ed.putString(LearnedRanking.KEY_TERMS, TimeOfDayUsage.serialize(after.terms));
        if (!after.idleAppBoosts.equals(before.idleAppBoosts)) {
            ed.putString(LearnedRanking.KEY_IDLE_APP_BOOSTS, TimeOfDayUsage.serialize(after.idleAppBoosts));
        }
        ed.apply();
    }

    /** Counts which row a typed search was answered from (0 = best match), for the debug export. */
    public static synchronized void recordPosition(Context ctx, int position) {
        java.util.Map<String, Integer> counts = TimeOfDayUsage.parse(prefs(ctx).getString(KEY_PICK_POSITIONS, ""));
        counts.merge(position >= 5 ? "5+" : String.valueOf(position), 1, Integer::sum);
        prefs(ctx).edit().putString(KEY_PICK_POSITIONS, TimeOfDayUsage.serialize(counts)).apply();
    }

    public static String pickPositions(Context ctx) {
        return new java.util.TreeMap<>(TimeOfDayUsage.parse(prefs(ctx).getString(KEY_PICK_POSITIONS, ""))).toString();
    }

    // ---- recently opened ----

    public static List<RecentItems.Entry> recents() {
        List<RecentItems.Entry> r = sRecents;
        return r != null ? r : new ArrayList<>();
    }

    /** Re-reads the list: the accessibility service adds app rows from its own process state. */
    public static void reloadRecents(Context ctx) {
        sRecents = RecentItems.decode(prefs(ctx).getString(RecentItems.PREF_KEY, ""));
    }

    public static synchronized void recordRecent(Context ctx, RecentItems.Entry entry) {
        // Fresh read: the accessibility service writes this key too.
        List<RecentItems.Entry> list = RecentItems.push(
                RecentItems.decode(prefs(ctx).getString(RecentItems.PREF_KEY, "")), entry);
        sRecents = list;
        prefs(ctx).edit().putString(RecentItems.PREF_KEY, RecentItems.encode(list)).apply();
    }

    // ---- recent folders ----

    public static List<String> recentFolders() {
        List<String> f = sFolders;
        return f != null ? f : new ArrayList<>();
    }

    public static synchronized void recordFolder(Context ctx, String folderKey) {
        List<String> list = new ArrayList<>(sFolders != null ? sFolders
                : decodeLines(prefs(ctx).getString(KEY_RECENT_FOLDERS, "")));
        list.remove(folderKey);
        list.add(0, folderKey);
        if (list.size() > MAX_RECENT_FOLDERS) list.subList(MAX_RECENT_FOLDERS, list.size()).clear();
        sFolders = list;
        prefs(ctx).edit().putString(KEY_RECENT_FOLDERS, String.join("\n", list)).apply();
    }

    private static List<String> decodeLines(String raw) {
        List<String> list = new ArrayList<>();
        for (String part : raw.split("\n")) if (!part.isEmpty()) list.add(part);
        return list;
    }

    private SearchMemory() {}
}
