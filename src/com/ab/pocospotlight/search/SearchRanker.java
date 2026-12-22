package com.ab.pocospotlight.search;

import com.ab.pocospotlight.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;

import static com.ab.pocospotlight.search.SearchMatcher.*;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Decides what the search screen shows and in what order: commands ("open x", "/app q", "play x",
 * "asha in whatsapp"), math, apps, device actions, settings, recents, contacts, files, "Search in"
 * rows and the web row, all scored with SearchMatcher and boosted by what LearnedRanking learned.
 * The screen only schedules the stages and draws the list. Lower score = higher on screen.
 * Takes its data as arguments and builds no Intents (DeviceSearch.attachIntents does), so it runs in plain JVM tests.
 */
public final class SearchRanker {

    public static final int MAX_RESULTS = 12;

    /** A typed query, parsed once per keystroke. */
    public static final class Query {
        final String raw;          // as typed
        public final String text;         // without an "open " prefix
        public final String lower;
        public final List<String> variants; // lower plus number-word spellings ("2" / "two")
        public final boolean open;        // "open x": only apps, launch the top one
        final boolean slash;       // "/app query" or "query /app"

        public Query(String raw) {
            this.raw = raw;
            this.open = isOpenCommand(raw);
            this.slash = isSlashCommand(raw);
            this.text = open ? stripOpenPrefix(raw) : raw;
            this.lower = text.toLowerCase(Locale.ROOT);
            this.variants = expandNumberVariants(lower);
        }
    }

    /** The predicted next apps, best first, with their rank bonus (SwitchSuggestions). */
    public static Map<String, Integer> predicted(Context ctx) {
        return SwitchSuggestions.searchBonus(ctx, SpotlightAccessibilityService.getCurrentForegroundPkg());
    }

    /** Apps matching the query; predicted: package -> bonus. An exact name ("phone" -> Phone) always wins over learned favourites like PhonePe. */
    public static List<SearchItem> apps(Query q, List<AppEntry> apps, LearnedRanking learned,
                                        Map<String, Integer> predicted) {
        List<SearchItem> out = new ArrayList<>();
        if (apps == null) return out;
        for (AppEntry app : apps) {
            int s = scoreMatchVariants(app.titleLower, app.initials, q.variants);
            if (s < 0) continue;
            SearchItem item = new SearchItem();
            item.title = app.title;
            item.subtitle = "Application";
            item.badge = "App";
            item.appPackage = app.packageName;
            item.canUninstall = app.canUninstall;
            item.intent = app.launchIntent;
            int boost = learned.boost(q.lower, app.titleLower, "App") + learned.idleAppBoost(app.titleLower)
                    + predicted.getOrDefault(app.packageName, 0);
            item.score = app.titleLower.equals(q.lower) ? 0 : computeRankScore(s, 100, boost);
            out.add(item);
        }
        return out;
    }

    /**
     * Stage 1, instant: everything held in memory. Cached per query until learning or an index changes.
     * Commands are added by the caller (they depend on the raw text, not the cache key).
     */
    public static List<SearchItem> onDevice(Context ctx, Query q) {
        List<SearchItem> cached = SearchIndex.cachedResults(q.lower);
        if (cached != null) return hidePastSearchesIfLocked(ctx, new ArrayList<>(cached));
        IndexSnapshot snap = SearchIndex.snap();
        List<SearchItem> out = onDevice(q, snap, SearchMemory.learned(), SearchMemory.recents(), predicted(ctx));
        if (!out.isEmpty() && snap.apps != null && snap.settings != null) {
            SearchIndex.cacheResults(q.lower, new ArrayList<>(out)); // whole list: it is also used once unlocked
        }
        return hidePastSearchesIfLocked(ctx, out);
    }

    /** Asks the system about the lock only when there is a past search to hide, so typing stays as fast. */
    private static List<SearchItem> hidePastSearchesIfLocked(Context ctx, List<SearchItem> stage1) {
        for (SearchItem i : stage1) {
            if (isInAppSearch(i)) return isLocked(ctx) ? withoutPastSearches(stage1) : stage1;
        }
        return stage1;
    }

    /** Only for rows opened before (recents and stage 1): there every "Search in <app> for ..." row is an old search. */
    static List<SearchItem> withoutPastSearches(List<SearchItem> rows) {
        List<SearchItem> out = new ArrayList<>(rows);
        out.removeIf(SearchRanker::isInAppSearch);
        return out;
    }

    private static boolean isInAppSearch(SearchItem i) { return "In-App".equals(i.badge); }

    public static boolean isLocked(Context ctx) {
        KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    static List<SearchItem> onDevice(Query q, IndexSnapshot snap, LearnedRanking learned,
                                     List<RecentItems.Entry> recents, Map<String, Integer> predicted) {
        List<SearchItem> out = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        String mathResult = tryEvalMath(q.text);
        if (mathResult != null) {
            SearchItem calc = new SearchItem();
            calc.title = "= " + mathResult;
            calc.subtitle = q.text;
            calc.badge = "Calc";
            calc.iconResId = R.drawable.ic_calc;
            calc.score = 0;
            out.add(calc);
        }

        // Apps (categoryWeight 100)
        for (SearchItem item : apps(q, snap.apps, learned, predicted)) {
            out.add(item);
            seenKeys.add(item.appPackage + "|App");
        }

        // Device functions: volume, flashlight, screenshot, lock... (150)
        List<ActionEntry> actions = snap.actions;
        if (actions != null) {
            for (ActionEntry act : actions) {
                int s = scoreMatchVariants(act.titleLower, act.initials, q.variants);
                if (s < 0) continue;
                SearchItem item = new SearchItem();
                item.title = act.title;
                item.subtitle = act.subtitle;
                item.badge = "Action";
                item.actionId = act.actionId;
                item.iconResId = R.drawable.ic_action;
                item.score = computeRankScore(s, 150, learned.boost(q.lower, act.titleLower, "Action"));
                out.add(item);
            }
        }

        // Settings (300; contacts sit at 200)
        List<SettingEntry> settings = snap.settings;
        if (settings != null) {
            for (SettingEntry st : settings) {
                if (seenKeys.contains(st.titleLower + "|Setting")) continue;
                int s = scoreMatchVariants(st.titleLower, st.initials, q.variants);
                if (s < 0) {
                    int subScore = scoreMatchVariants(st.subtitleLower, "", q.variants);
                    if (subScore >= 0) s = 1 + Math.min(2, subScore);
                }
                if (s < 0) continue;
                SearchItem item = new SearchItem();
                item.title = st.title;
                item.subtitle = st.subtitle;
                item.badge = "Setting";
                item.iconResId = R.drawable.ic_setting;
                item.intent = st.intent;
                item.score = computeRankScore(s, 300, learned.boost(q.lower, st.titleLower, "Setting"));
                out.add(item);
                seenKeys.add(st.titleLower + "|Setting");
            }
        }

        // Recently opened things (400+), matched by name or by the query that found them
        int appPos = 0, otherPos = 0; // apps and other rows are kept separately, so each has its own age
        for (RecentItems.Entry r : recents) {
            int i = r.isApp() ? appPos++ : otherPos++;
            if (seenKeys.contains(r.titleLower + "|" + r.badge)) continue;
            int s = scoreMatchVariants(r.titleLower, r.initials, q.variants);
            if (s < 0 && !r.queryLower.isEmpty()) s = scoreMatchVariants(r.queryLower, "", q.variants);
            if (s < 0) continue;
            SearchItem item = recentItem(r);
            if (item != null) item = DeviceSearch.currentRow(r, item, snap.contacts);
            if (item == null) continue;
            String titleLower = item.title.toLowerCase(Locale.ROOT); // a contact may have a new name
            if (!titleLower.equals(r.titleLower)) {
                s = scoreMatchVariants(titleLower, "", q.variants);
                if (s < 0 || seenKeys.contains(titleLower + "|" + item.badge)) continue;
            }
            int catWeight = r.isContact() ? 200 : (400 + i * 5);
            item.score = computeRankScore(s, catWeight, r.isContact()
                    ? learned.contactBoost(q.lower, titleLower, DeviceSearch.contactId(item))
                    : learned.boost(q.lower, titleLower, item.badge));
            out.add(item);
            seenKeys.add(titleLower + "|" + item.badge);
        }
        return out;
    }

    private static SearchItem recentItem(RecentItems.Entry r) {
        try {
            Intent intent = Intent.parseUri(r.intentUri, Intent.URI_INTENT_SCHEME);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            SearchItem item = new SearchItem();
            item.title = r.title;
            item.subtitle = r.subtitle;
            item.badge = r.badge.isEmpty() ? "Recent" : r.badge;
            item.appPackage = r.appPackage;
            item.folderKey = r.folderKey;
            item.iconResId = pickIconForRecent(r.badge, r.title);
            item.intent = intent;
            return item;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Final list for a query, best first: stage results deduped and capped, then up to three
     * "Search in <app>" rows and the web row. Empty when nothing on the device matched.
     */
    public static List<SearchItem> rank(Query q, List<SearchItem> inMemory, List<SearchItem> contacts,
                                 List<SearchItem> files, boolean stillFetching,
                                 List<AppEntry> searchable, LearnedRanking learned) {
        List<SearchItem> merged = new ArrayList<>(inMemory.size() + contacts.size() + files.size() + 4);
        Set<String> seen = new HashSet<>(inMemory.size() * 2);
        Set<String> seenAppPkgs = new HashSet<>();
        for (SearchItem item : inMemory) {
            if ("App".equals(item.badge) && item.appPackage != null) {
                if (seenAppPkgs.add(item.appPackage + "|" + item.title)) merged.add(item);
                continue;
            }
            if (seen.add(item.title.toLowerCase(Locale.ROOT) + "|" + item.badge)) merged.add(item);
        }
        for (SearchItem item : contacts) {
            if (seen.add(item.title.toLowerCase(Locale.ROOT) + "|" + item.badge)) merged.add(item);
        }
        for (SearchItem item : files) {
            String key = item.title.toLowerCase(Locale.ROOT) + "|File";
            String recentKey = item.title.toLowerCase(Locale.ROOT) + "|Recent";
            if (!seen.contains(key) && !seen.contains(recentKey)) {
                seen.add(key);
                merged.add(item);
            }
        }
        Collections.sort(merged, Comparator.comparingInt(a -> a.score));
        if (merged.size() > MAX_RESULTS) merged.subList(MAX_RESULTS, merged.size()).clear();

        String query = q.text;
        if (!q.open && !q.slash && query.length() >= 2) {
            // A "Search in" row picked before also shows as a recent. Keep the fresh row: it is ranked
            // by the app the user named, while the recent's rank fades as newer recents push it down.
            for (SearchItem item : inAppSuggestions(query, searchable, learned)) {
                merged.removeIf(m -> m.title.equalsIgnoreCase(item.title));
                merged.add(item);
            }
        }
        if (merged.isEmpty()) return merged;
        if (!q.open) {
            boolean isLongSearch = query.length() >= 14 || query.trim().contains(" ");
            SearchItem web = new SearchItem();
            web.title = "Search Google for \"" + query + "\"";
            web.subtitle = stillFetching ? "Checking device • Tap for Google app" : "Open in Google app";
            web.badge = "Web";
            web.searchText = query;
            web.score = isLongSearch ? 650 : 999;
            merged.add(web);
        }
        Collections.sort(merged, Comparator.comparingInt(a -> a.score));
        return merged;
    }

    /** Up to three "Search in <app> for …" rows, ranked by past picks, matching words and app category. */
    private static List<SearchItem> inAppSuggestions(String query, List<AppEntry> searchable, LearnedRanking memory) {
        List<SearchItem> inAppScored = new ArrayList<>();
        if (searchable == null || searchable.isEmpty()) return inAppScored;
        String qLower = query.toLowerCase(Locale.ROOT);
        String[] qTokens = qLower.split("\\s+");
        String idleInAppRaw = memory.idleInAppRecs;
        Map<String, Integer> termAffinity = memory.inAppAffinity(qLower);
        String qCategory = queryCategory(qLower);
        for (AppEntry app : searchable) {
            // Apps reached only through ACTION_SEARCH mostly drop the query and just open (Reddit,
            // Prime Video, Netflix on this phone), so they stay out of the suggestions; "/app" still reaches them.
            if (app.searchUrlTemplate == null) continue;
            int prio = searchablePriority(app.packageName);
            if (prio > 3 && appCategory(app.packageName) == null
                    && !termAffinity.containsKey(app.packageName)) continue;
            prio = Math.min(prio, 3);
            int named = mentionedWords(qTokens, app.titleLower);
            boolean appMentioned = named > 0;
            String effectiveQuery = appMentioned ? stripAppMention(query, app.titleLower) : query;
            SearchItem inApp = new SearchItem();
            inApp.title = "Search in " + app.title + " for \"" + effectiveQuery + "\"";
            inApp.subtitle = appMentioned ? "Matched app • Search inside " + app.title : "Search inside " + app.title;
            inApp.badge = "In-App";
            inApp.appPackage = app.packageName;
            inApp.searchApp = app;
            inApp.searchText = effectiveQuery;
            int appInAppHits = memory.inAppPicks(app.packageName);
            int idleBoost = idleInAppRaw.contains(app.packageName) ? 12 : 0;
            // What this app was picked for before with these words, and whether the words fit the app.
            Integer affinityObj = termAffinity.get(app.packageName);
            int affinity = affinityObj != null ? affinityObj : 0;
            if (qCategory != null && qCategory.equals(appCategory(app.packageName))) affinity += 120;
            int learned = Math.min(80, appInAppHits * 6) + idleBoost + affinity;
            // Strong learned/content fit: ranks above the web row, still below real on-device matches.
            // The app the user named. The closest name wins: "youtube" picks YouTube over YouTube Music
            // (an unnamed title word costs 200), "youtube music" picks YouTube Music (each named word
            // is worth 100). Past picks only break ties, so they are capped below those steps.
            int unnamed = app.titleLower.trim().split("\\s+").length - named;
            inApp.score = appMentioned
                    ? computeRankScore(0, 300 + prio + 200 * unnamed - 100 * (Math.min(3, named) - 1), Math.min(90, learned))
                    : affinity >= 150
                    ? computeRankScore(0, 600, Math.min(200, learned))
                    : computeRankScore(prio * 4, 800, Math.min(120, learned));
            inAppScored.add(inApp);
        }
        Collections.sort(inAppScored, Comparator.comparingInt(a -> a.score));
        if (inAppScored.size() > 3) inAppScored.subList(3, inAppScored.size()).clear();
        return inAppScored;
    }

    /** Empty search box: the predicted next apps, then by overall use, with contacts and files (emptyLayout). */
    public static List<SearchItem> emptySuggestions(Context ctx) {
        List<SearchItem> suggestions = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> seenAppPkgs = new HashSet<>();
        LearnedRanking learned = SearchMemory.learned();

        final int maxSuggestions = EMPTY_ROWS;
        int appCount = 0;
        List<AppEntry> apps = SearchIndex.snap().apps;
        List<String> nowApps = new ArrayList<>(predicted(ctx).keySet());
        if (nowApps.isEmpty()) { // no prediction ready (accessibility off, or just started): the hour's usual apps
            nowApps = TimeOfDayUsage.top(UsageHistory.load(ctx), java.time.LocalDate.now().toEpochDay(),
                    java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), maxSuggestions,
                    Collections.singleton(ctx.getPackageName()));
        }
        final List<String> likely = nowApps;
        if (apps == null || apps.isEmpty()) {
            // Cold start: the full app list is still loading. Fill from the hour's apps directly
            // (a few package lookups) so the list doesn't grow from 3 rows to 6 a moment later.
            PackageManager pm = ctx.getPackageManager();
            for (String pkg : nowApps) {
                if (appCount >= maxSuggestions) break;
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch == null || !seenAppPkgs.add(pkg)) continue;
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                SearchItem item = new SearchItem();
                try {
                    item.title = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
                } catch (Exception e) {
                    continue;
                }
                item.subtitle = "Suggested app";
                item.badge = "Suggested";
                item.appPackage = pkg;
                item.intent = launch;
                item.score = appCount;
                suggestions.add(item);
                appCount++;
            }
        } else {
            List<AppEntry> rankedApps = new ArrayList<>(apps);
            rankedApps.sort((a, b) -> {
                int ta = likely.indexOf(a.packageName), tb = likely.indexOf(b.packageName);
                if (ta != tb) return Integer.compare(ta < 0 ? Integer.MAX_VALUE : ta, tb < 0 ? Integer.MAX_VALUE : tb);
                return Integer.compare(learned.appPicks(b.titleLower), learned.appPicks(a.titleLower));
            });
            for (AppEntry app : rankedApps) {
                if (appCount >= maxSuggestions) break;
                if (!seenAppPkgs.add(app.packageName)) continue;
                SearchItem item = new SearchItem();
                item.title = app.title;
                item.subtitle = "Suggested app";
                item.badge = "Suggested";
                item.appPackage = app.packageName;
                item.canUninstall = app.canUninstall;
                item.intent = app.launchIntent;
                item.score = appCount;
                suggestions.add(item);
                appCount++;
            }
        }

        boolean locked = isLocked(ctx);
        IndexSnapshot snap = SearchIndex.snap();
        List<SearchItem> recents = new ArrayList<>();
        boolean anyContact = false, anyFile = false;
        for (RecentItems.Entry r : SearchMemory.recents()) {
            if (locked && (r.isContact() || r.isFile())) continue;
            SearchItem item = recentItem(r);
            if (item != null) item = DeviceSearch.currentRow(r, item, snap.contacts);
            if (item == null || !seen.add(item.title.toLowerCase(Locale.ROOT) + "|" + item.badge)) continue;
            anyContact |= r.isContact();
            anyFile |= r.isFile();
            if (item.subtitle.isEmpty()) item.subtitle = "Recent";
            recents.add(item);
        }
        // Nothing opened from search yet: the person last called and the newest file.
        if (!locked && !anyContact && snap.contacts != null) {
            ContactBook.Entry last = ContactBook.lastCalled(snap.contacts);
            SearchItem item = last == null ? null
                    : DeviceSearch.contactRow(snap.contacts, String.valueOf(last.contactId));
            if (item != null) recents.add(item);
        }
        if (!locked && !anyFile) {
            SearchItem item = DeviceSearch.newestFile(snap.files);
            if (item != null) recents.add(item);
        }
        return emptyLayout(suggestions, recents, locked);
    }

    static final int EMPTY_ROWS = 6;
    private static final int EMPTY_OTHER_ROWS = 3;

    /**
     * The empty-search rows, best first: apps, then up to 3 contacts and files, at least one of each when there
     * is one. Other recents, then more apps, fill what is left. On the lock screen contacts, files and past
     * searches stay hidden.
     * recents: newest first.
     */
    static List<SearchItem> emptyLayout(List<SearchItem> apps, List<SearchItem> recents, boolean locked) {
        if (locked) recents = withoutPastSearches(recents);
        List<SearchItem> contacts = new ArrayList<>(), files = new ArrayList<>(), others = new ArrayList<>();
        Set<String> shownApps = new HashSet<>();
        for (SearchItem a : apps.subList(0, Math.min(EMPTY_ROWS - EMPTY_OTHER_ROWS, apps.size()))) shownApps.add(a.appPackage);
        for (SearchItem r : recents) {
            if ("Contact".equals(r.badge)) contacts.add(r);
            else if ("File".equals(r.badge) || "Recent".equals(r.badge) || "Folder".equals(r.badge)) files.add(r);
            else if (!isAppRow(r) || shownApps.add(r.appPackage)) others.add(r);
        }
        Set<SearchItem> picked = new HashSet<>();
        if (!locked) {
            if (!contacts.isEmpty()) picked.add(contacts.get(0));
            if (!files.isEmpty()) picked.add(files.get(0));
            for (SearchItem r : recents) {
                if (picked.size() < EMPTY_OTHER_ROWS && (contacts.contains(r) || files.contains(r))) picked.add(r);
            }
        }
        for (SearchItem r : others) if (picked.size() < EMPTY_OTHER_ROWS) picked.add(r);

        Set<String> recentApps = new HashSet<>();
        for (SearchItem r : picked) if (isAppRow(r)) recentApps.add(r.appPackage);
        List<SearchItem> out = new ArrayList<>();
        for (SearchItem a : apps) {
            if (out.size() < EMPTY_ROWS - picked.size() && !recentApps.contains(a.appPackage)) out.add(a);
        }
        for (SearchItem r : recents) if (picked.contains(r)) out.add(r);
        for (int i = 0; i < out.size(); i++) out.get(i).score = i;
        return out;
    }

    private static boolean isAppRow(SearchItem i) {
        return "App".equals(i.badge) || "Suggested".equals(i.badge);
    }

    public static boolean isOpenCommand(String raw) {
        if (raw == null) return false;
        String l = raw.trim().toLowerCase(Locale.ROOT);
        return l.startsWith("open ") || l.startsWith("launch ") || l.startsWith("show ");
    }

    public static String stripOpenPrefix(String raw) {
        String t = raw.trim();
        String l = t.toLowerCase(Locale.ROOT);
        if (l.startsWith("open ")) return t.substring(5).trim();
        if (l.startsWith("launch ")) return t.substring(7).trim();
        if (l.startsWith("show ")) return t.substring(5).trim();
        return t;
    }

    public static boolean mentionsApp(String[] qTokens, String appTitleLower) {
        return mentionedWords(qTokens, appTitleLower) > 0;
    }

    /** How many words of the app's title the query names ("cats on youtube": YouTube 1, YouTube Music 1). */
    public static int mentionedWords(String[] qTokens, String appTitleLower) {
        if (qTokens == null || appTitleLower == null || appTitleLower.isEmpty()) return 0;
        int n = 0;
        for (String aw : appTitleLower.split("\\s+")) {
            if (aw.length() < 3) continue;
            for (String qt : qTokens) {
                if (qt.length() >= 3 && (aw.equals(qt) || aw.startsWith(qt) && qt.length() >= 4)) {
                    n++;
                    break;
                }
            }
        }
        return n;
    }

    public static String stripAppMention(String rawQuery, String appTitleLower) {
        String trimmed = rawQuery.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int inIdx = Math.max(lower.lastIndexOf(" in "), lower.lastIndexOf(" on "));
        if (inIdx > 0) {
            String tail = lower.substring(inIdx + 4).trim();
            if (appTitleLower.contains(tail) || tail.contains(appTitleLower)) {
                String head = trimmed.substring(0, inIdx).trim();
                if (!head.isEmpty()) return head;
            }
        }
        return trimmed;
    }

    /** Lower = offered first in "Search in" rows: music, shopping/food, stores/video, social/docs; 10 = other. */
    public static int searchablePriority(String pkg) {
        if (pkg.contains("youtube.music") || pkg.contains("apple.android.music") || pkg.contains("spotify")) return 0;
        if (pkg.contains("amazon") || pkg.contains("flipkart") || pkg.contains("meesho")
                || pkg.contains("myntra") || pkg.contains("bigbasket") || pkg.contains("grofers")
                || pkg.contains("zepto") || pkg.contains("ajio") || pkg.contains("fsn.nds")
                || pkg.contains("jiomart") || pkg.contains("swiggy") || pkg.contains("zomato")
                || pkg.contains("tatacliq") || pkg.contains("youtube")) return 1;
        if (pkg.equals("com.android.vending") || pkg.contains("netflix") || pkg.contains("avod")) return 2;
        if (pkg.contains("reddit") || pkg.contains("linkedin") || pkg.contains("docs")) return 3;
        return 10;
    }

    public static boolean isSlashCommand(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        return t.startsWith("/") || t.contains(" /");
    }

    public static int pickIconForRecent(String badge, String title) {
        if ("Contact".equals(badge)) return R.drawable.ic_contact;
        if ("Setting".equals(badge)) return R.drawable.ic_setting;
        if ("File".equals(badge) || "Recent".equals(badge)) {
            return DeviceSearch.pickFileIconRes(title, DeviceSearch.resolveMimeType(title != null ? title : "", null));
        }
        return R.drawable.ic_search;
    }

    public static boolean addSlashCommand(String rawQuery, IndexSnapshot snap, List<SearchItem> out) {
        if (!isSlashCommand(rawQuery)) return false;
        String trimmed = rawQuery.trim();
        String appPart;
        String searchQuery;
        if (trimmed.startsWith("/")) {
            String after = trimmed.substring(1).trim();
            int sp = after.indexOf(' ');
            if (sp > 0) {
                appPart = after.substring(0, sp).trim();
                searchQuery = after.substring(sp + 1).trim();
            } else {
                appPart = after;
                searchQuery = "";
            }
        } else {
            int slashIdx = trimmed.lastIndexOf(" /");
            searchQuery = trimmed.substring(0, slashIdx).trim();
            appPart = trimmed.substring(slashIdx + 2).trim();
        }
        if (appPart.isEmpty()) return false;

        String appLower = appPart.toLowerCase(Locale.ROOT);
        Set<String> seenPkgs = new HashSet<>();
        List<SearchItem> matches = new ArrayList<>();

        if (!searchQuery.isEmpty() && snap.searchable != null) {
            for (AppEntry app : snap.searchable) {
                int s = scoreMatch(app.titleLower, app.initials, appLower);
                if (s >= 0 && seenPkgs.add(app.packageName)) {
                    SearchItem item = new SearchItem();
                    item.title = "Search in " + app.title + " for \"" + searchQuery + "\"";
                    item.subtitle = "Search inside " + app.title + " (boosts rank)";
                    item.badge = "In-App";
                    item.appPackage = app.packageName;
                    item.searchApp = app;
                    item.searchText = searchQuery;
                    // "/youtube" also prefix-matches YouTube Music; the exact name wins that tie.
                    item.score = computeRankScore(s, -20, 0) + (app.titleLower.equals(appLower) ? 0 : 1);
                    matches.add(item);
                }
            }
        }

        if (snap.apps != null) {
            for (AppEntry app : snap.apps) {
                int s = scoreMatch(app.titleLower, app.initials, appLower);
                if (s >= 0 && seenPkgs.add(app.packageName)) {
                    SearchItem item = new SearchItem();
                    item.title = "Open " + app.title;
                    item.subtitle = searchQuery.isEmpty() ? "Launch app" : "Open " + app.title + " (boosts rank)";
                    item.badge = searchQuery.isEmpty() ? "App" : "In-App";
                    item.appPackage = app.packageName;
                    item.canUninstall = app.canUninstall;
                    item.intent = app.launchIntent;
                    item.score = computeRankScore(s, 0, 0);
                    matches.add(item);
                }
            }
        }

        Collections.sort(matches, Comparator.comparingInt(a -> a.score));
        int limit = Math.min(6, matches.size());
        for (int i = 0; i < limit; i++) {
            out.add(matches.get(i));
        }
        return true;
    }

    private SearchRanker() {}
}
