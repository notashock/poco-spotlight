package com.ab.pocospotlight;

import static com.ab.pocospotlight.SearchMatcher.*;
import android.app.SearchManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.ContactsContract;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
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
 */
final class SearchRanker {

    static final int MAX_RESULTS = 12;

    /** A typed query, parsed once per keystroke. */
    static final class Query {
        final String raw;          // as typed
        final String text;         // without an "open " prefix
        final String lower;
        final List<String> variants; // lower plus number-word spellings ("2" / "two")
        final boolean open;        // "open x": only apps, launch the top one
        final boolean slash;       // "/app query" or "query /app"

        Query(String raw) {
            this.raw = raw;
            this.open = isOpenCommand(raw);
            this.slash = isSlashCommand(raw);
            this.text = open ? stripOpenPrefix(raw) : raw;
            this.lower = text.toLowerCase(Locale.ROOT);
            this.variants = expandNumberVariants(lower);
        }
    }

    /** Apps matching the query; an exact name ("phone" -> Phone) always wins over learned favourites like PhonePe. */
    static List<SearchItem> apps(Query q) {
        List<SearchItem> out = new ArrayList<>();
        List<AppEntry> apps = SearchIndex.snap().apps;
        if (apps == null) return out;
        LearnedRanking learned = SearchMemory.learned();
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
            int boost = learned.boost(q.lower, app.titleLower, "App") + learned.idleAppBoost(app.titleLower);
            item.score = app.titleLower.equals(q.lower) ? 0 : computeRankScore(s, 100, boost);
            out.add(item);
        }
        return out;
    }

    /**
     * Stage 1, instant: everything held in memory. Cached per query until learning or an index changes.
     * Commands are added by the caller (they depend on the raw text, not the cache key).
     */
    static List<SearchItem> onDevice(Query q) {
        List<SearchItem> cached = SearchIndex.cachedResults(q.lower);
        if (cached != null) return new ArrayList<>(cached);
        List<SearchItem> out = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        LearnedRanking learned = SearchMemory.learned();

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
        for (SearchItem item : apps(q)) {
            out.add(item);
            seenKeys.add(item.appPackage + "|App");
        }

        // Device functions: volume, flashlight, screenshot, lock... (150)
        List<ActionEntry> actions = SearchIndex.snap().actions;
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
        List<SettingEntry> settings = SearchIndex.snap().settings;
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
        List<RecentItems.Entry> recents = SearchMemory.recents();
        for (int i = 0; i < recents.size(); i++) {
            RecentItems.Entry r = recents.get(i);
            if (seenKeys.contains(r.titleLower + "|" + r.badge)) continue;
            int s = scoreMatchVariants(r.titleLower, r.initials, q.variants);
            if (s < 0 && !r.queryLower.isEmpty()) s = scoreMatchVariants(r.queryLower, "", q.variants);
            if (s < 0) continue;
            SearchItem item = recentItem(r);
            if (item == null) continue;
            int catWeight = "Contact".equals(item.badge) ? 200 : (400 + i * 5);
            item.score = computeRankScore(s, catWeight, learned.boost(q.lower, r.titleLower, item.badge));
            out.add(item);
            seenKeys.add(r.titleLower + "|" + item.badge);
        }

        if (!out.isEmpty() && SearchIndex.snap().apps != null && SearchIndex.snap().settings != null) {
            SearchIndex.cacheResults(q.lower, new ArrayList<>(out));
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
    static List<SearchItem> rank(Context ctx, Query q, List<SearchItem> inMemory, List<SearchItem> contacts,
                                 List<SearchItem> files, boolean stillFetching) {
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
        if (!q.open && !q.slash && query.length() >= 2) merged.addAll(inAppSuggestions(query));
        if (merged.isEmpty()) return merged;
        if (!q.open) {
            boolean isLongSearch = query.length() >= 14 || query.trim().contains(" ");
            SearchItem web = new SearchItem();
            web.title = "Search Google for \"" + query + "\"";
            web.subtitle = stillFetching ? "Checking device • Tap for Google app" : "Open in Google app";
            web.badge = "Web";
            web.icon = ctx.getDrawable(R.drawable.ic_web);
            web.intent = buildGoogleIntent(ctx, query);
            web.score = isLongSearch ? 650 : 999;
            merged.add(web);
        }
        Collections.sort(merged, Comparator.comparingInt(a -> a.score));
        return merged;
    }

    /** Up to three "Search in <app> for …" rows, ranked by past picks, matching words and app category. */
    private static List<SearchItem> inAppSuggestions(String query) {
        List<SearchItem> inAppScored = new ArrayList<>();
        List<AppEntry> searchable = SearchIndex.snap().searchable;
        if (searchable == null || searchable.isEmpty()) return inAppScored;
        String qLower = query.toLowerCase(Locale.ROOT);
        String[] qTokens = qLower.split("\\s+");
        LearnedRanking memory = SearchMemory.learned();
        String idleInAppRaw = memory.idleInAppRecs;
        Map<String, Integer> termAffinity = memory.inAppAffinity(qLower);
        String qCategory = queryCategory(qLower);
        for (AppEntry app : searchable) {
            // Apps reached only through ACTION_SEARCH mostly drop the query and just open (Reddit,
            // Prime Video, Netflix on this phone), so they stay out of the suggestions; "/app" still reaches them.
            if (app.searchUrlTemplate == null) continue;
            int prio = SearchIndex.searchablePriority(app.packageName);
            if (prio > 3 && appCategory(app.packageName) == null
                    && !termAffinity.containsKey(app.packageName)) continue;
            prio = Math.min(prio, 3);
            boolean appMentioned = mentionsApp(qTokens, app.titleLower);
            String effectiveQuery = appMentioned ? stripAppMention(query, app.titleLower) : query;
            SearchItem inApp = new SearchItem();
            inApp.title = "Search in " + app.title + " for \"" + effectiveQuery + "\"";
            inApp.subtitle = appMentioned ? "Matched app • Search inside " + app.title : "Search inside " + app.title;
            inApp.badge = "In-App";
            inApp.appPackage = app.packageName;
            inApp.intent = buildInAppSearchIntent(app, effectiveQuery);
            int appInAppHits = memory.inAppPicks(app.packageName);
            int idleBoost = idleInAppRaw.contains(app.packageName) ? 12 : 0;
            // What this app was picked for before with these words, and whether the words fit the app.
            Integer affinityObj = termAffinity.get(app.packageName);
            int affinity = affinityObj != null ? affinityObj : 0;
            if (qCategory != null && qCategory.equals(appCategory(app.packageName))) affinity += 120;
            int learned = Math.min(80, appInAppHits * 6) + idleBoost + affinity;
            // Strong learned/content fit: ranks above the web row, still below real on-device matches.
            inApp.score = appMentioned
                    ? computeRankScore(prio * 2, 180, learned)
                    : affinity >= 150
                    ? computeRankScore(0, 600, Math.min(200, learned))
                    : computeRankScore(prio * 4, 800, Math.min(120, learned));
            inAppScored.add(inApp);
        }
        Collections.sort(inAppScored, Comparator.comparingInt(a -> a.score));
        if (inAppScored.size() > 3) inAppScored.subList(3, inAppScored.size()).clear();
        return inAppScored;
    }

    /** Empty search box: apps usually opened at this hour, then by overall use, then up to 3 recents. */
    static List<SearchItem> emptySuggestions(Context ctx) {
        List<SearchItem> suggestions = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> seenAppPkgs = new HashSet<>();
        LearnedRanking learned = SearchMemory.learned();

        final int maxSuggestions = 6;
        int appCount = 0;
        List<AppEntry> apps = SearchIndex.snap().apps;
        List<String> nowApps = TimeOfDayUsage.top(UsageHistory.load(ctx), java.time.LocalDate.now().toEpochDay(),
                java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), maxSuggestions,
                Collections.singleton(ctx.getPackageName()));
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
                int ta = nowApps.indexOf(a.packageName), tb = nowApps.indexOf(b.packageName);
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

        int recentCount = 0;
        for (RecentItems.Entry r : SearchMemory.recents()) {
            if (recentCount >= 3) break;
            if (r.isApp() && !r.appPackage.isEmpty() && !seenAppPkgs.add(r.appPackage)) continue;
            SearchItem item = recentItem(r);
            if (item == null || !seen.add(r.titleLower + "|" + item.badge)) continue;
            if (item.subtitle.isEmpty()) item.subtitle = "Recent";
            item.score = 100 + recentCount;
            suggestions.add(item);
            recentCount++;
        }

        // Cap the list: keep the recents, drop the lowest-ranked suggested apps (they come first in the list).
        while (suggestions.size() > maxSuggestions && appCount > 0) suggestions.remove(--appCount);
        return suggestions;
    }

    static boolean isOpenCommand(String raw) {
        if (raw == null) return false;
        String l = raw.trim().toLowerCase(Locale.ROOT);
        return l.startsWith("open ") || l.startsWith("launch ") || l.startsWith("show ");
    }

    static String stripOpenPrefix(String raw) {
        String t = raw.trim();
        String l = t.toLowerCase(Locale.ROOT);
        if (l.startsWith("open ")) return t.substring(5).trim();
        if (l.startsWith("launch ")) return t.substring(7).trim();
        if (l.startsWith("show ")) return t.substring(5).trim();
        return t;
    }

    static boolean mentionsApp(String[] qTokens, String appTitleLower) {
        if (qTokens == null || appTitleLower == null || appTitleLower.isEmpty()) return false;
        String[] appWords = appTitleLower.split("\\s+");
        for (String qt : qTokens) {
            if (qt.length() < 3) continue;
            for (String aw : appWords) {
                if (aw.length() >= 3 && (aw.equals(qt) || aw.startsWith(qt) && qt.length() >= 4)) {
                    return true;
                }
            }
        }
        return false;
    }

    static String stripAppMention(String rawQuery, String appTitleLower) {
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

    static boolean isSlashCommand(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        return t.startsWith("/") || t.contains(" /");
    }

    static boolean isInsideAndroidFolder(String relPath, String filePath) {
        if (relPath != null) {
            String r = relPath.toLowerCase(Locale.ROOT);
            if (r.equals("android") || r.startsWith("android/")) {
                return true;
            }
        }
        if (filePath != null) {
            String p = filePath.toLowerCase(Locale.ROOT);
            if (p.contains("/android/") || p.endsWith("/android")) {
                return true;
            }
        }
        return false;
    }

    static String normalizeFolderKey(String relPath, String filePath) {
        if (relPath != null && !relPath.isEmpty()) {
            return relPath.toLowerCase(Locale.ROOT);
        }
        if (filePath != null) {
            int slash = filePath.lastIndexOf('/');
            if (slash > 0) {
                return filePath.substring(0, slash + 1).toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    static int pickIconForRecent(String badge, String title) {
        if ("Contact".equals(badge)) return R.drawable.ic_contact;
        if ("Setting".equals(badge)) return R.drawable.ic_setting;
        if ("File".equals(badge) || "Recent".equals(badge)) {
            return pickFileIconRes(title, resolveMimeType(title != null ? title : "", null));
        }
        return R.drawable.ic_search;
    }

    static int pickFileIconRes(String fileName, String mime) {
        String lower = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        String m = mime != null ? mime.toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".pdf") || m.equals("application/pdf")) {
            return R.drawable.ic_file_pdf;
        }
        if (m.startsWith("image/") || lower.endsWith(".png") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif")) {
            return R.drawable.ic_file_image;
        }
        if (m.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv")
                || lower.endsWith(".mov") || lower.endsWith(".webm")) {
            return R.drawable.ic_file_video;
        }
        if (m.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".wav")
                || lower.endsWith(".m4a") || lower.endsWith(".flac") || lower.endsWith(".ogg")) {
            return R.drawable.ic_file_audio;
        }
        if (lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")
                || lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".apk")) {
            return R.drawable.ic_file_archive;
        }
        if (m.startsWith("text/") || lower.endsWith(".doc") || lower.endsWith(".docx")
                || lower.endsWith(".xls") || lower.endsWith(".xlsx") || lower.endsWith(".ppt")
                || lower.endsWith(".pptx") || lower.endsWith(".txt") || lower.endsWith(".csv")
                || lower.endsWith(".md") || lower.endsWith(".json")) {
            return R.drawable.ic_file_doc;
        }
        return R.drawable.ic_file_generic;
    }

    static String resolveMimeType(String fileName, String mediaMime) {
        if (mediaMime != null && !mediaMime.isEmpty() && !"application/octet-stream".equals(mediaMime)) {
            return mediaMime;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mapped != null && !mapped.isEmpty()) {
                return mapped;
            }
        }
        return "*/*";
    }

    static Intent buildFolderIntent(String folderPath) {
        try {
            String extRoot = Environment.getExternalStorageDirectory().getAbsolutePath();
            String rel = folderPath.startsWith(extRoot) ? folderPath.substring(extRoot.length()) : folderPath;
            if (rel.startsWith("/")) rel = rel.substring(1);
            Uri docUri = DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:" + rel);
            Intent i = new Intent(Intent.ACTION_VIEW, docUri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return i;
        } catch (Exception e) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse("file://" + folderPath), "resource/folder");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        }
    }

    static Intent buildInAppSearchIntent(AppEntry app, String query) {
        if (app.searchUrlTemplate != null) {
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse(app.searchUrlTemplate.replace("%s", Uri.encode(query))));
            i.setPackage(app.packageName);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        }
        Intent i = new Intent(app.launchIntent);
        i.putExtra(SearchManager.QUERY, query);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    static boolean addSlashCommand(String rawQuery, List<SearchItem> out) {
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

        if (!searchQuery.isEmpty() && SearchIndex.snap().searchable != null) {
            for (AppEntry app : SearchIndex.snap().searchable) {
                int s = scoreMatch(app.titleLower, app.initials, appLower);
                if (s >= 0 && seenPkgs.add(app.packageName)) {
                    SearchItem item = new SearchItem();
                    item.title = "Search in " + app.title + " for \"" + searchQuery + "\"";
                    item.subtitle = "Search inside " + app.title + " (boosts rank)";
                    item.badge = "In-App";
                    item.appPackage = app.packageName;
                    item.intent = buildInAppSearchIntent(app, searchQuery);
                    item.score = computeRankScore(s, -20, 0);
                    matches.add(item);
                }
            }
        }

        if (SearchIndex.snap().apps != null) {
            for (AppEntry app : SearchIndex.snap().apps) {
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

    static List<SearchItem> searchContactsInMemory(List<ContactBook.Entry> all, String query, String qLower,
                                                    List<String> qVariants, int limit) {
        List<SearchItem> out = new ArrayList<>();
        for (ContactBook.Match m : ContactBook.search(all, query, qVariants)) {
            ContactBook.Entry e = m.shown;
            Uri contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, String.valueOf(e.contactId));
            SearchItem item = new SearchItem();
            item.title = e.displayName;
            item.subtitle = (e.phone != null ? e.phone : "") + (m.numberCount > 1 ? "  \u2022  " + m.numberCount + " numbers" : "");
            item.badge = "Contact";
            item.contactUri = contactUri;
            item.contactPhone = e.phone;
            item.waNumber = m.whatsApp != null ? m.whatsApp.waNumber : null;
            item.waDataId = m.whatsApp != null ? Math.max(0, m.whatsApp.whatsappDataId) : 0;
            item.iconResId = R.drawable.ic_contact;
            item.intent = new Intent(Intent.ACTION_VIEW, contactUri);
            item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            item.score = computeRankScore(m.score, 200, SearchMemory.learned().boost(qLower, e.displayNameLower, "Contact"));
            out.add(item);
        }
        Collections.sort(out, Comparator.comparingInt(a -> a.score));
        if (out.size() > limit) {
            out.subList(limit, out.size()).clear();
        }
        return out;
    }

    static List<SearchItem> queryContacts(Context ctx, String query, String qLower, List<String> qVariants, int limit) {
        List<SearchItem> out = new ArrayList<>();
        Set<String> seenContacts = new HashSet<>();
        Cursor c = null;
        try {
            // Build OR clause across number-word variants + phone number (including stripped digits)
            StringBuilder where = new StringBuilder();
            List<String> args = new ArrayList<>();
            for (String v : qVariants) {
                if (where.length() > 0) where.append(" OR ");
                where.append(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME).append(" LIKE ?");
                args.add(buildLikePattern(v));
            }
            String digitsOnly = stripDigitsAndSpaces(query);
            if (!digitsOnly.isEmpty()) {
                where.append(" OR ").append(ContactsContract.CommonDataKinds.Phone.NUMBER).append(" LIKE ?");
                args.add(buildLikePattern(digitsOnly));
            } else {
                where.append(" OR ").append(ContactsContract.CommonDataKinds.Phone.NUMBER).append(" LIKE ?");
                args.add("%" + query + "%");
            }

            c = ctx.getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    where.toString(),
                    args.toArray(new String[0]),
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            );
            if (c != null) {
                // Rank every row: the loose LIKE plus A-Z order would otherwise drop the best matches.
                while (c.moveToNext()) {
                    long contactId = c.getLong(0);
                    String name = c.getString(1);
                    String number = c.getString(2);
                    if (name == null) continue;
                    String numDigits = stripDigitsAndSpaces(number);
                    String dedupeKey = contactId + "|" + numDigits;
                    if (!seenContacts.add(dedupeKey)) continue;

                    String nameLower = name.toLowerCase(Locale.ROOT);
                    int s = scoreMatchVariants(nameLower, extractInitials(nameLower), qVariants);
                    if (s < 0 && !digitsOnly.isEmpty() && numDigits.contains(digitsOnly)) {
                        s = numDigits.startsWith(digitsOnly) ? 1 : 2;
                    }
                    if (s < 0) s = 4;

                    Uri contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, String.valueOf(contactId));
                    SearchItem item = new SearchItem();
                    item.title = name;
                    item.subtitle = number != null ? number : "";
                    item.badge = "Contact";
                    item.contactUri = contactUri;
                    item.contactPhone = number;
                    item.iconResId = R.drawable.ic_contact;
                    item.intent = new Intent(Intent.ACTION_VIEW, contactUri);
                    item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    item.score = computeRankScore(s, 200, SearchMemory.learned().boost(qLower, nameLower, "Contact"));
                    out.add(item);
                }
            }
            Collections.sort(out, Comparator.comparingInt(a -> a.score));
            if (out.size() > limit) {
                out.subList(limit, out.size()).clear();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    /**
     * Files matching the query, best first. Rows come from the local index (memory, or its database
     * for big libraries) when it is on and loaded, else from MediaStore as before; scoring is the same.
     */
    static List<SearchItem> queryStorageFiles(Context ctx, String query, String qLower, List<String> qVariants, int limit,
                                               android.os.CancellationSignal cancel) {
        long t0 = android.os.SystemClock.uptimeMillis();
        List<String> patterns = new ArrayList<>(qVariants.size());
        for (String v : qVariants) patterns.add(buildFileLikePattern(v));
        List<FileIndex.Entry> rows = null;
        int source = 2;
        if (IndexSync.isActive()) {
            try {
                IndexSnapshot snap = SearchIndex.snap();
                if (snap.files != null) {
                    rows = FileIndex.candidates(snap.files, patterns, FileIndex.CANDIDATES);
                    source = 0;
                } else if (snap.filesInDatabase) {
                    rows = IndexDatabase.get(ctx).searchFiles(patterns, FileIndex.CANDIDATES);
                    source = 1;
                }
            } catch (Throwable t) {
                DebugLog.e("search", "index file search failed, using MediaStore", t);
                rows = null;
                source = 2;
            }
        }
        if (rows == null) rows = mediaStoreFiles(ctx, patterns, cancel);
        List<SearchItem> out = fileItems(rows, qLower, qVariants, limit, source != 2);
        IndexSync.noteFileSearch(source, android.os.SystemClock.uptimeMillis() - t0);
        return out;
    }

    /** The newest 24 matching rows straight from MediaStore (the pre-index path). */
    private static List<FileIndex.Entry> mediaStoreFiles(Context ctx, List<String> patterns,
                                                         android.os.CancellationSignal cancel) {
        List<FileIndex.Entry> out = new ArrayList<>();
        Cursor c = null;
        final int queryLimit = FileIndex.CANDIDATES;
        try {
            Uri filesUri = MediaStore.Files.getContentUri("external");
            String[] projection = new String[]{
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.MIME_TYPE,
                    MediaStore.Files.FileColumns.RELATIVE_PATH,
                    MediaStore.Files.FileColumns.DATA
            };
            StringBuilder nameOr = new StringBuilder("(");
            List<String> selArgsList = new ArrayList<>();
            for (int i = 0; i < patterns.size(); i++) {
                if (i > 0) nameOr.append(" OR ");
                nameOr.append(MediaStore.Files.FileColumns.DISPLAY_NAME).append(" LIKE ?");
                selArgsList.add(patterns.get(i));
            }
            nameOr.append(") AND (")
                    .append(MediaStore.Files.FileColumns.RELATIVE_PATH).append(" IS NULL OR ")
                    .append(MediaStore.Files.FileColumns.RELATIVE_PATH).append(" NOT LIKE ?)");
            selArgsList.add("Android/%");
            String selection = nameOr.toString();
            String[] selArgs = selArgsList.toArray(new String[0]);

            if (Build.VERSION.SDK_INT >= 30) {
                Bundle args = new Bundle();
                args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
                args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selArgs);
                args.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,
                        new String[]{MediaStore.Files.FileColumns.DATE_MODIFIED});
                args.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,
                        ContentResolver.QUERY_SORT_DIRECTION_DESCENDING);
                args.putInt(ContentResolver.QUERY_ARG_LIMIT, queryLimit);
                c = ctx.getContentResolver().query(filesUri, projection, args, cancel);
            } else {
                c = ctx.getContentResolver().query(
                        filesUri, projection, selection, selArgs,
                        MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC LIMIT " + queryLimit, cancel);
            }
            if (c != null) {
                while (c.moveToNext()) {
                    String name = c.getString(1);
                    if (name == null || name.isEmpty()) continue;
                    String filePath = c.getString(4);
                    boolean isDir = filePath != null && !filePath.isEmpty() && new File(filePath).isDirectory();
                    out.add(new FileIndex.Entry(c.getLong(0), name, c.getString(2), c.getString(3), filePath, isDir, 0, 0));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    // fromIndex: rows may be up to a few seconds stale, so a file deleted since the last sync is skipped.
    private static List<SearchItem> fileItems(List<FileIndex.Entry> rows, String qLower, List<String> qVariants, int limit,
                                              boolean fromIndex) {
        List<SearchItem> out = new ArrayList<>();
        try {
            Uri filesUri = MediaStore.Files.getContentUri("external");
            List<String> recentFolders = SearchMemory.recentFolders();
            for (FileIndex.Entry row : rows) {
                long id = row.mediaId;
                String name = row.name;
                String mime = row.mime;
                String relPath = row.relPath;
                String filePath = row.path;
                if (isInsideAndroidFolder(relPath, filePath)) continue;

                File localFile = (filePath != null && !filePath.isEmpty()) ? new File(filePath) : null;
                boolean isDir = row.isDir;
                if (fromIndex && localFile != null && !localFile.exists()) continue;

                Uri mediaUri = ContentUris.withAppendedId(filesUri, id);
                Intent viewIntent;
                int iconRes;
                String badge;
                if (isDir) {
                    badge = "Folder";
                    iconRes = R.drawable.ic_folder;
                    viewIntent = buildFolderIntent(filePath);
                } else {
                    String resolvedMime = resolveMimeType(name, mime);
                    Uri openUri;
                    if (localFile != null && localFile.canRead()) {
                        openUri = SpotlightFileProvider.getUriForPath(filePath);
                    } else if (resolvedMime.startsWith("image/")) {
                        openUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                    } else if (resolvedMime.startsWith("video/")) {
                        openUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                    } else if (resolvedMime.startsWith("audio/")) {
                        openUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                    } else {
                        openUri = mediaUri;
                    }
                    viewIntent = new Intent(Intent.ACTION_VIEW);
                    viewIntent.setDataAndType(openUri, resolvedMime);
                    viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    iconRes = pickFileIconRes(name, resolvedMime);
                    badge = null;
                }

                String folderKey = normalizeFolderKey(relPath, filePath);
                String nameLower = name.toLowerCase(Locale.ROOT);
                int s = scoreMatchVariants(nameLower, "", qVariants);
                int matchScore = (s >= 0) ? s : 5;
                int recentIdx = (recentFolders != null && folderKey != null) ? recentFolders.indexOf(folderKey) : -1;
                if (badge == null) {
                    badge = (recentIdx == 0) ? "Recent" : "File";
                }
                int learned = SearchMemory.learned().boost(qLower, nameLower, badge);

                SearchItem item = new SearchItem();
                item.title = name;
                item.subtitle = (relPath != null && !relPath.isEmpty()) ? relPath : (isDir ? filePath : "Storage");
                item.badge = badge;
                item.folderKey = folderKey;
                item.filePath = filePath;
                item.mediaUri = mediaUri;
                item.isDirectory = isDir;
                item.iconResId = iconRes;
                item.intent = viewIntent;
                int catWeight = (recentIdx >= 0) ? (400 + recentIdx * 10) : (isDir ? 480 : 500);
                item.score = computeRankScore(matchScore, catWeight, learned);
                out.add(item);
            }
            Collections.sort(out, Comparator.comparingInt(a -> a.score));
            if (out.size() > limit) {
                out.subList(limit, out.size()).clear();
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static Intent buildGoogleIntent(Context ctx, String query) {
        Intent googleApp = new Intent(Intent.ACTION_WEB_SEARCH);
        googleApp.setPackage("com.google.android.googlequicksearchbox");
        googleApp.putExtra(SearchManager.QUERY, query);
        googleApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (ctx.getPackageManager().resolveActivity(googleApp, 0) != null) {
            return googleApp;
        }
        Uri uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(query));
        Intent i = new Intent(Intent.ACTION_VIEW, uri);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    private SearchRanker() {}
}
