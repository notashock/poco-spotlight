package com.ab.pocospotlight.search;

import static com.ab.pocospotlight.search.SearchMatcher.scoreMatchVariants;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides what the live Google panel may send and where a tap in it goes. Text leaves the phone only when
 * the user names Google or nothing on the phone matched. Pure Java, so these rules are unit tested.
 */
public final class LiveSearch {

    static final int MIN_LENGTH = 3;
    private static final int NUMBER_DIGITS = 5; // this many digits and no letters: a phone number or a code

    private static final Pattern IN_APP = Pattern.compile("(.*\\S)\\s+(?:in|on)(?:\\s+(.*))?");
    private static final Pattern GOOGLE_HOST = Pattern.compile("(www\\.|m\\.)?google\\.(com|[a-z]{2}|com?\\.[a-z]{2})");

    /**
     * The text to look up on Google for what was typed, or null to send nothing.
     * onDevice: every row found on the phone; apps: the installed apps (null while loading).
     */
    public static String googleQuery(String typed, List<SearchItem> onDevice, List<AppEntry> apps) {
        String raw = typed.trim();
        if (SearchRanker.isOpenCommand(raw)) return null;
        if (SearchRanker.isSlashCommand(raw)) return longEnough(slashQuery(raw));
        Matcher m = IN_APP.matcher(raw);
        boolean namesApp = m.matches();
        String app = !namesApp || m.group(2) == null ? "" : m.group(2).trim().toLowerCase(Locale.ROOT);
        if (namesApp && app.equals("google")) return longEnough(m.group(1));
        if (apps == null) return null; // just started: "nothing found" means nothing yet
        if (namesApp) {
            // "asha on wh": another app is being named, so this is not meant for Google.
            for (AppEntry a : apps) if (a.titleLower.startsWith(app)) return null;
        }
        if (isNumber(raw) || foundOnPhone(raw, onDevice)) return null;
        boolean prefixed = raw.toLowerCase(Locale.ROOT).startsWith("google ");
        return longEnough(prefixed ? raw.substring("google ".length()) : raw);
    }

    /** "/google cats" or "cats /google", as SearchRanker.addSlashCommand reads them; null for another app. */
    private static String slashQuery(String raw) {
        String app, text;
        if (raw.startsWith("/")) {
            String[] parts = raw.substring(1).trim().split("\\s+", 2);
            app = parts[0];
            text = parts.length > 1 ? parts[1] : "";
        } else {
            int slash = raw.lastIndexOf(" /");
            app = raw.substring(slash + 2).trim();
            text = raw.substring(0, slash);
        }
        return app.equalsIgnoreCase("google") ? text : null;
    }

    private static String longEnough(String text) {
        return text != null && text.trim().length() >= MIN_LENGTH ? text.trim() : null;
    }

    private static boolean isNumber(String s) {
        int digits = 0;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) return false;
            if (Character.isDigit(s.charAt(i))) digits++;
        }
        return digits >= NUMBER_DIGITS;
    }

    /**
     * True when a row really holds the typed words. Letters merely scattered through a name do not count,
     * except for contacts: a mistyped name should stay on the phone.
     */
    static boolean foundOnPhone(String typed, List<SearchItem> onDevice) {
        List<String> variants = SearchMatcher.expandNumberVariants(typed.toLowerCase(Locale.ROOT));
        for (SearchItem i : onDevice) {
            if ("Contact".equals(i.badge) || "Calc".equals(i.badge)) return true;
            if ("In-App".equals(i.badge)) continue; // an earlier search, not something on the phone
            if (holds(i.title, variants) || ("Setting".equals(i.badge) && holds(i.subtitle, variants))) return true;
        }
        return false;
    }

    private static boolean holds(String text, List<String> variants) {
        int s = text == null ? -1 : scoreMatchVariants(text.toLowerCase(Locale.ROOT), "", variants);
        return s >= 0 && s <= 2;
    }

    /**
     * Where a link in the panel goes: null to stay in the panel (Google's results, consent and robot check
     * pages), else the address to open outside it.
     */
    public static String outsideUrl(String link) {
        URL u;
        try {
            u = new URL(link);
        } catch (MalformedURLException e) {
            return link;
        }
        String host = u.getHost().toLowerCase(Locale.ROOT);
        if (host.matches("consent\\.google\\.(com|[a-z]{2}|com?\\.[a-z]{2})")) return null;
        if (!GOOGLE_HOST.matcher(host).matches()) return link;
        String path = u.getPath();
        if (path.equals("/url")) { // Google's own redirect: go straight to the site
            String target = param(u.getQuery(), "q");
            if (target == null) target = param(u.getQuery(), "url");
            return target != null && target.matches("(?i)https?://.*") ? target : link;
        }
        return path.isEmpty() || path.equals("/") || path.equals("/search") || path.startsWith("/sorry") ? null : link;
    }

    private static String param(String query, String name) {
        if (query == null) return null;
        for (String p : query.split("&")) {
            if (!p.startsWith(name + "=")) continue;
            try {
                return URLDecoder.decode(p.substring(name.length() + 1), "UTF-8");
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private LiveSearch() {}
}
