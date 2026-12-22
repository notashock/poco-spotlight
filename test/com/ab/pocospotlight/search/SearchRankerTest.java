package com.ab.pocospotlight.search;

import com.ab.pocospotlight.index.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Plain-JVM self-check for SearchRanker: what wins, what is dropped, and which "Search in" rows show.
 * Needs android.jar on the classpath only for type names; no Android code runs.
 */
public class SearchRankerTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final List<SearchItem> NONE = Collections.emptyList();
    private static final LearnedRanking EMPTY = LearnedRanking.EMPTY;

    private static AppEntry app(String title, String pkg) { return new AppEntry(title, pkg, null, false); }

    private static AppEntry searchable(String title, String pkg) {
        return new AppEntry(title, pkg, null, false, "https://example.com/" + pkg + "?q=%s");
    }

    private static SearchItem row(String title, String badge, int score) {
        SearchItem i = new SearchItem();
        i.title = title;
        i.subtitle = "";
        i.badge = badge;
        i.score = score;
        return i;
    }

    private static SearchItem appRow(String title, String badge) {
        SearchItem i = row(title, badge, 0);
        i.appPackage = title;
        return i;
    }

    private static String titles(List<SearchItem> items) {
        List<String> t = new ArrayList<>();
        for (SearchItem i : items) t.add(i.title);
        return String.join(" ", t);
    }

    private static final java.util.Map<String, Integer> NO_BONUS = Collections.emptyMap();

    private static IndexSnapshot snap(List<AppEntry> apps, List<AppEntry> searchable) {
        return new IndexSnapshot(apps, searchable, null, null, null, null, false);
    }

    private static List<SearchItem> rank(String query, List<SearchItem> inMemory, List<SearchItem> contacts,
                                         List<SearchItem> files, List<AppEntry> searchable, LearnedRanking l) {
        return SearchRanker.rank(new SearchRanker.Query(query), inMemory, contacts, files, false, searchable, l);
    }

    private static int count(List<SearchItem> items, String badge) {
        int n = 0;
        for (SearchItem i : items) if (badge.equals(i.badge)) n++;
        return n;
    }

    private static SearchItem first(List<SearchItem> items, String badge) {
        for (SearchItem i : items) if (badge.equals(i.badge)) return i;
        return null;
    }

    public static void main(String[] args) {
        // An exact app name beats a learned favourite ("phone" -> Phone, not PhonePe).
        List<AppEntry> phones = Arrays.asList(app("PhonePe", "com.phonepe.app"), app("Phone", "com.android.dialer"));
        LearnedRanking likesPhonePe = EMPTY;
        for (int i = 0; i < 5; i++) {
            likesPhonePe = likesPhonePe.withPick("phone", "PhonePe", "App", "com.phonepe.app", false, "phonepe");
        }
        SearchRanker.Query phoneQ = new SearchRanker.Query("phone");
        List<SearchItem> ranked = rank("phone", SearchRanker.apps(phoneQ, phones, likesPhonePe, NO_BONUS), NONE, NONE, null, likesPhonePe);
        check("exact name first", ranked.get(0).title, "Phone");
        check("learned favourite still shown", ranked.get(1).title, "PhonePe");

        // Predicted apps move up among equal matches only.
        List<SearchItem> plain = SearchRanker.apps(phoneQ, phones, EMPTY, NO_BONUS);
        java.util.Map<String, Integer> bonus = new java.util.HashMap<>();
        for (AppEntry p : phones) if (!p.titleLower.equals("phone")) bonus.put(p.packageName, 40);
        List<SearchItem> lifted = SearchRanker.apps(phoneQ, phones, EMPTY, bonus);
        for (int i = 0; i < plain.size(); i++) {
            boolean exact = plain.get(i).title.equals("Phone");
            check("bonus for " + plain.get(i).title, plain.get(i).score - lifted.get(i).score, exact ? 0 : 40);
        }
        check("exact name beats a full bonus", rank("phone", lifted, NONE, NONE, null, EMPTY).get(0).title, "Phone");
        check("a full bonus never lifts a weaker match past a stronger one",
                SearchMatcher.computeRankScore(2, 100, 40) > SearchMatcher.computeRankScore(1, 100, 0), true);

        // Nothing on the device matched and no "Search in" apps: empty, no lone web row.
        check("no match -> empty", rank("zzqx", NONE, NONE, NONE, null, EMPTY).size(), 0);

        // Device results are capped, then one web row is added; its intent is left for DeviceSearch.
        List<AppEntry> many = new ArrayList<>();
        for (int i = 1; i <= 20; i++) many.add(app("App " + i, "pkg.app" + i));
        SearchRanker.Query appQ = new SearchRanker.Query("app");
        ranked = rank("app", SearchRanker.apps(appQ, many, EMPTY, NO_BONUS), NONE, NONE, null, EMPTY);
        check("capped + web", ranked.size(), SearchRanker.MAX_RESULTS + 1);
        SearchItem web = first(ranked, "Web");
        check("one web row", count(ranked, "Web"), 1);
        check("web text", web.searchText, "app");
        check("web intent deferred", web.intent, null);
        check("short query web score", web.score, 999);

        // "open x": apps only, no web row. Long queries lift the web row.
        ranked = rank("open phone", SearchRanker.apps(new SearchRanker.Query("open phone"), phones, EMPTY, NO_BONUS),
                NONE, NONE, null, EMPTY);
        check("open: no web row", count(ranked, "Web"), 0);
        ranked = rank("best pizza near me", Collections.singletonList(row("Pizza notes", "Recent", 1400)),
                NONE, NONE, null, EMPTY);
        check("long query web score", first(ranked, "Web").score, 650);

        // Same contact from memory and the provider shows once; a file already shown as a recent is dropped.
        ranked = rank("asha", Arrays.asList(row("Asha", "Contact", 200), row("notes.pdf", "Recent", 400)),
                Collections.singletonList(row("asha", "Contact", 210)),
                Collections.singletonList(row("notes.pdf", "File", 500)), null, EMPTY);
        check("contact deduped", count(ranked, "Contact"), 1);
        check("file shown as recent dropped", count(ranked, "File"), 0);

        // "Search in": the app whose category fits the words wins; apps without a search link never show.
        AppEntry spotify = searchable("Spotify", "com.spotify.music");
        AppEntry youtube = searchable("YouTube", "com.google.android.youtube");
        AppEntry noLink = app("Reddit", "com.reddit.frontpage");
        List<AppEntry> searchApps = Arrays.asList(youtube, spotify, noLink);
        ranked = rank("lofi song", NONE, NONE, NONE, searchApps, EMPTY);
        SearchItem inApp = first(ranked, "In-App");
        check("music words -> Spotify first", inApp.searchApp, spotify);
        check("in-app text", inApp.searchText, "lofi song");
        check("in-app intent deferred", inApp.intent, null);
        check("no link, no row", ranked.stream().anyMatch(i -> i.searchApp == noLink), false);

        // Naming the app ("cats on youtube") searches it for the rest of the words.
        ranked = rank("cats on youtube", NONE, NONE, NONE, searchApps, EMPTY);
        inApp = first(ranked, "In-App");
        check("mentioned app first", inApp.searchApp, youtube);
        check("mention stripped", inApp.searchText, "cats");

        // Two apps share the named word: the closest name wins, even against many past picks.
        AppEntry ytMusic = searchable("YouTube Music", "com.google.android.apps.youtube.music");
        List<AppEntry> bothYt = Arrays.asList(ytMusic, youtube);
        LearnedRanking likesMusic = EMPTY;
        for (int i = 0; i < 20; i++) {
            likesMusic = likesMusic.withPick("cats on youtube", "Search in YouTube Music for \"cats\"", "In-App",
                    ytMusic.packageName, false, ytMusic.titleLower);
        }
        check("youtube -> YouTube over YouTube Music",
                first(rank("cats on youtube", NONE, NONE, NONE, bothYt, likesMusic), "In-App").searchApp, youtube);
        check("youtube music -> YouTube Music",
                first(rank("lofi on youtube music", NONE, NONE, NONE, bothYt, EMPTY), "In-App").searchApp, ytMusic);

        List<SearchItem> slashYt = new ArrayList<>();
        SearchRanker.addSlashCommand("/youtube cats", snap(Arrays.asList(ytMusic, youtube), bothYt), slashYt);
        check("slash exact name first", slashYt.get(0).searchApp, youtube);

        // A "Search in" row already showing as a recent isn't listed a second time.
        ranked = rank("cats on youtube", Arrays.asList(row("Search in YouTube for \"cats\"", "In-App", 400)),
                NONE, NONE, searchApps, EMPTY);
        check("recent in-app row not repeated",
                (int) ranked.stream().filter(i -> i.title.equals("Search in YouTube for \"cats\"")).count(), 1);
        // An old recent of the named app (weak rank) must not let a less-named app overtake it.
        ranked = rank("cats on youtube", Arrays.asList(row("Search in YouTube for \"cats\"", "In-App", 900)),
                NONE, NONE, bothYt, likesMusic);
        check("old recent doesn't sink the named app", first(ranked, "In-App").searchApp, youtube);

        // Past picks with the same words move an app up.
        LearnedRanking likesYouTube = EMPTY;
        for (int i = 0; i < 5; i++) {
            likesYouTube = likesYouTube.withPick("lofi song", "Search in YouTube for \"lofi song\"", "In-App",
                    youtube.packageName, false, youtube.titleLower);
        }
        ranked = rank("lofi song", NONE, NONE, NONE, searchApps, likesYouTube);
        check("learned words -> YouTube first", first(ranked, "In-App").searchApp, youtube);

        // "/youtube cats" searches YouTube: one row per app, the search row, not also "Open YouTube".
        List<SearchItem> out = new ArrayList<>();
        boolean handled = SearchRanker.addSlashCommand("/youtube cats", snap(Arrays.asList(youtube), searchApps), out);
        check("slash handled", handled, true);
        check("slash search row", out.get(0).searchApp, youtube);
        check("slash search text", out.get(0).searchText, "cats");
        check("one row per app", out.size(), 1);
        out.clear();
        SearchRanker.addSlashCommand("/youtube", snap(Arrays.asList(youtube), searchApps), out);
        check("slash without words opens app", out.get(0).title, "Open YouTube");
        check("not a slash command", SearchRanker.addSlashCommand("youtube cats", snap(null, null), new ArrayList<>()), false);

        // Math answers come first.
        List<SearchItem> onDevice = SearchRanker.onDevice(new SearchRanker.Query("2+3"),
                snap(many, null), EMPTY, Collections.emptyList(), NO_BONUS);
        check("math first", onDevice.get(0).title, "= 5");

        // Empty search: apps, then contacts and files with at least one of each, never on the lock screen.
        List<SearchItem> six = new ArrayList<>();
        for (int i = 1; i <= 6; i++) six.add(appRow("A" + i, "Suggested"));
        SearchItem c1 = row("C1", "Contact", 0), c2 = row("C2", "Contact", 0), c3 = row("C3", "Contact", 0), c4 = row("C4", "Contact", 0);
        SearchItem f1 = row("F1", "File", 0), wifi = row("Wi-Fi", "Setting", 0);
        check("a file among many contacts", titles(SearchRanker.emptyLayout(six, Arrays.asList(c1, c2, c3, f1), false)),
                "A1 A2 A3 C1 C2 F1");
        check("only contacts", titles(SearchRanker.emptyLayout(six, Arrays.asList(c1, c2, c3, c4), false)), "A1 A2 A3 C1 C2 C3");
        check("settings fill the gap", titles(SearchRanker.emptyLayout(six, Arrays.asList(wifi, c1), false)), "A1 A2 A3 A4 Wi-Fi C1");
        check("nothing recent: apps", titles(SearchRanker.emptyLayout(six, NONE, false)), "A1 A2 A3 A4 A5 A6");
        check("locked: no contacts or files", titles(SearchRanker.emptyLayout(six, Arrays.asList(c1, f1, wifi), true)),
                "A1 A2 A3 A4 A5 Wi-Fi");
        SearchItem past = row("Search in YouTube for \"cats\"", "In-App", 0);
        check("locked: no past searches", titles(SearchRanker.emptyLayout(six, Arrays.asList(past, wifi), true)),
                "A1 A2 A3 A4 A5 Wi-Fi");
        check("unlocked: past searches stay", SearchRanker.emptyLayout(six, Arrays.asList(past), false).contains(past), true);
        List<SearchItem> typed = Arrays.asList(appRow("A1", "App"), past, wifi);
        check("typing while locked: no past searches", titles(SearchRanker.withoutPastSearches(typed)), "A1 Wi-Fi");
        check("the cached list is left whole", typed.size(), 3);
        check("no app twice", titles(SearchRanker.emptyLayout(six, Arrays.asList(appRow("A1", "App"), appRow("A5", "App")), false)),
                "A1 A2 A3 A4 A6 A5");
        check("few apps", titles(SearchRanker.emptyLayout(six.subList(0, 1), Arrays.asList(c1, f1), false)), "A1 C1 F1");

        check("folder link to path", DeviceSearch.folderPath("primary:Download/x", "/sd"), "/sd/Download/x");
        check("folder on another drive: unknown", DeviceSearch.folderPath("primary:storage/AB12/x", "/sd"), null);

        check("music app offered first", SearchRanker.searchablePriority("com.spotify.music"), 0);
        check("unknown app last", SearchRanker.searchablePriority("com.example.notes"), 10);

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All SearchRanker checks passed");
    }
}
