package com.ab.pocospotlight.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pure text matching and ranking used by search. No Android dependencies, so it can be tested on the JVM. */
public final class SearchMatcher {

    private SearchMatcher() {}

    public static final String[][] NUM_PAIRS = new String[][]{
            {"0", "zero"}, {"1", "one"}, {"2", "two"}, {"3", "three"},
            {"4", "four"}, {"5", "five"}, {"6", "six"}, {"7", "seven"},
            {"8", "eight"}, {"9", "nine"}, {"10", "ten"},
            {"1st", "first"}, {"2nd", "second"}, {"3rd", "third"}
    };

    public static int computeRankScore(int matchRank, int categoryWeight, int learnedBoost) {
        int tier;
        if (matchRank <= 1) tier = 0;
        else if (matchRank == 2) tier = 1;
        else if (matchRank == 3) tier = 2;
        else tier = 3;
        return Math.max(1, tier * 1000 + categoryWeight - Math.min(490, learnedBoost));
    }

    /**
     * Returns match rank (0=best, -1=no match), handling spaces/separators/compact names
     * (e.g. "offer letter" matches "hclofferletter", "offer_letter.pdf", etc.).
     */
    public static int scoreMatch(String targetLower, String initials, String qLower) {
        if (targetLower.startsWith(qLower)) return 0;
        String targetCompact = stripSeparators(targetLower);
        String qCompact = stripSeparators(qLower);
        if (!qCompact.isEmpty() && targetCompact.startsWith(qCompact)) return 0;

        if (targetLower.contains(" " + qLower)) return 1;
        if (targetLower.contains(qLower) || (!qCompact.isEmpty() && targetCompact.contains(qCompact))) return 2;

        // Multi-token match (all words present in target, even in different order or glued together)
        if (qLower.indexOf(' ') >= 0) {
            String[] tokens = qLower.trim().split("\\s+");
            boolean allFound = true;
            for (String tok : tokens) {
                if (!tok.isEmpty() && !targetCompact.contains(stripSeparators(tok))) {
                    allFound = false;
                    break;
                }
            }
            if (allFound) return 2;
        }

        if (!qCompact.isEmpty() && initials.startsWith(qCompact)) return 3;
        if (qCompact.length() >= 2 && isSubsequence(targetCompact, qCompact)) return 4;
        return -1;
    }

    public static String stripSeparators(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '_' && c != '-' && c != '.') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static boolean isSubsequence(String target, String query) {
        int qi = 0;
        int qLen = query.length();
        for (int ti = 0; ti < target.length() && qi < qLen; ti++) {
            if (target.charAt(ti) == query.charAt(qi)) {
                qi++;
            }
        }
        return qi == qLen;
    }

    public static String extractInitials(String lower) {
        StringBuilder sb = new StringBuilder();
        boolean takeNext = true;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == ' ' || c == '-' || c == '_') {
                takeNext = true;
            } else if (takeNext) {
                sb.append(c);
                takeNext = false;
            }
        }
        return sb.toString();
    }

    public static String buildLikePattern(String query) {
        String trimmed = query.trim();
        // Multi-word or separator query: "offer letter" -> "%offer%letter%"
        if (trimmed.contains(" ") || trimmed.contains("_") || trimmed.contains("-")) {
            String[] parts = trimmed.split("[\\s_\\-]+");
            StringBuilder sb = new StringBuilder("%");
            for (String p : parts) {
                if (!p.isEmpty()) {
                    sb.append(p).append('%');
                }
            }
            return sb.toString();
        }
        // Short single token: "rsm" -> "%r%s%m%"
        if (trimmed.length() >= 2 && trimmed.length() <= 6 && !trimmed.contains("%") && !trimmed.contains("_")) {
            StringBuilder sb = new StringBuilder("%");
            for (int i = 0; i < trimmed.length(); i++) {
                sb.append(trimmed.charAt(i)).append('%');
            }
            return sb.toString();
        }
        return "%" + trimmed + "%";
    }

    // Files are capped at the 24 newest rows, so no "%r%s%m%" subsequence pattern: it fills the cap with noise.
    public static String buildFileLikePattern(String query) {
        String trimmed = query.trim();
        return trimmed.matches(".*[\\s_\\-].*") ? buildLikePattern(trimmed) : "%" + trimmed + "%";
    }

    public static List<String> expandNumberVariants(String qLower) {
        List<String> variants = new ArrayList<>(3);
        variants.add(qLower);

        StringBuilder digitToWord = new StringBuilder();
        StringBuilder wordToDigit = new StringBuilder();
        StringBuilder gluedD2W = new StringBuilder();
        String[] tokens = qLower.split("\\s+");
        boolean hasD2W = false;
        boolean hasW2D = false;

        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i];
            String w = null;
            String d = null;
            for (String[] pair : NUM_PAIRS) {
                if (pair[0].equals(tok)) { w = pair[1]; break; }
                if (pair[1].equals(tok)) { d = pair[0]; break; }
            }
            if (i > 0) {
                digitToWord.append(' ');
                wordToDigit.append(' ');
                gluedD2W.append(' ');
            }
            if (w != null) { digitToWord.append(w); hasD2W = true; } else { digitToWord.append(tok); }
            if (d != null) { wordToDigit.append(d); hasW2D = true; } else { wordToDigit.append(tok); }

            // Glued digits only inside tokens mixing letters and digits ("1plus" -> "oneplus").
            // Words are never swapped for digits inside a token: "phone" must not become "ph1".
            String glued = tok;
            if (tok.matches(".*[0-9].*") && tok.matches(".*[a-z].*")) {
                for (String[] pair : NUM_PAIRS) {
                    if (pair[0].length() == 1) glued = glued.replace(pair[0], pair[1]);
                }
            }
            gluedD2W.append(glued);
        }
        if (hasD2W) variants.add(digitToWord.toString());
        if (hasW2D) variants.add(wordToDigit.toString());
        if (!variants.contains(gluedD2W.toString())) variants.add(gluedD2W.toString());
        return variants;
    }

    public static int scoreMatchVariants(String targetLower, String initials, List<String> qVariants) {
        int best = -1;
        for (int i = 0; i < qVariants.size(); i++) {
            int s = scoreMatch(targetLower, initials, qVariants.get(i));
            if (s >= 0 && (best < 0 || s < best)) {
                best = s;
                if (best == 0) return 0;
            }
        }
        return best;
    }

    public static String stripDigitsAndSpaces(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') sb.append(c);
        }
        return sb.toString();
    }

    public static String tryEvalMath(String expr) {
        String s = expr.replaceAll("\\s+", "");
        if (!s.matches("[0-9.+\\-*/()]{3,}") || !s.matches(".*[+\\-*/].*")) return null;
        try {
            double val = new Object() {
                int pos = -1, ch;
                void nextChar() { ch = (++pos < s.length()) ? s.charAt(pos) : -1; }
                boolean eat(int charToEat) {
                    if (ch == charToEat) { nextChar(); return true; }
                    return false;
                }
                double parse() {
                    nextChar();
                    double x = parseExpression();
                    if (pos < s.length()) throw new RuntimeException();
                    return x;
                }
                double parseExpression() {
                    double x = parseTerm();
                    for (;;) {
                        if (eat('+')) x += parseTerm();
                        else if (eat('-')) x -= parseTerm();
                        else return x;
                    }
                }
                double parseTerm() {
                    double x = parseFactor();
                    for (;;) {
                        if (eat('*')) x *= parseFactor();
                        else if (eat('/')) x /= parseFactor();
                        else return x;
                    }
                }
                double parseFactor() {
                    if (eat('+')) return parseFactor();
                    if (eat('-')) return -parseFactor();
                    double x;
                    int startPos = this.pos;
                    if (eat('(')) {
                        x = parseExpression();
                        if (!eat(')')) throw new RuntimeException();
                    } else if ((ch >= '0' && ch <= '9') || ch == '.') {
                        while ((ch >= '0' && ch <= '9') || ch == '.') nextChar();
                        x = Double.parseDouble(s.substring(startPos, this.pos));
                    } else {
                        throw new RuntimeException();
                    }
                    return x;
                }
            }.parse();
            if (Double.isNaN(val) || Double.isInfinite(val)) return null;
            if (val == Math.floor(val) && Math.abs(val) < 1e12) {
                return String.valueOf((long) val);
            }
            return String.format(Locale.US, "%.4f", val).replaceAll("0+$", "").replaceAll("\\.$", "");
        } catch (Exception e) {
            return null;
        }
    }

    // ---- "Search in <app>" content hints ----
    private static final java.util.Map<String, String> TERM_CATEGORY = new java.util.HashMap<>();
    private static void cat(String c, String... words) { for (String w : words) TERM_CATEGORY.put(w, c); }
    static {
        cat("music", "song", "songs", "lyrics", "album", "playlist", "remix", "lofi", "music", "singer", "dj", "bgm");
        cat("video", "trailer", "movie", "movies", "review", "tutorial", "vlog", "episode", "series", "video",
                "videos", "podcast", "highlights", "how", "unboxing", "watch", "teaser");
        cat("shop", "buy", "price", "case", "cover", "shoes", "shirt", "tshirt", "jeans", "watch", "earbuds",
                "headphones", "charger", "cable", "laptop", "phone", "iphone", "samsung", "kurta", "saree", "bag",
                "deal", "deals", "offer", "offers", "cheap", "dress", "mixer", "tv", "fridge");
        cat("food", "pizza", "biryani", "burger", "food", "restaurant", "dosa", "idli", "cake", "coffee",
                "chicken", "paneer", "momos", "noodles", "shawarma", "thali", "dinner", "lunch", "breakfast");
        cat("grocery", "milk", "eggs", "bread", "vegetables", "fruits", "atta", "rice", "dal", "oil", "grocery");
        cat("apps", "app", "apk", "install", "game", "games");
    }

    /** Category the query's words point to, or null. Later words win ("iphone review" -> video). */
    public static String queryCategory(String qLower) {
        String found = null;
        for (String t : qLower.split("\\s+")) {
            String c = TERM_CATEGORY.get(t);
            if (c != null) found = c;
        }
        return found;
    }

    public static String appCategory(String pkg) {
        if (pkg.contains("youtube.music") || pkg.contains("apple.android.music") || pkg.contains("spotify")
                || pkg.contains("jiosaavn") || pkg.contains("gaana") || pkg.contains("wynk")) return "music";
        if (pkg.contains("swiggy") || pkg.contains("zomato")) return "food";
        if (pkg.contains("bigbasket") || pkg.contains("grofers") || pkg.contains("zepto")
                || pkg.contains("jiomart") || pkg.contains("blinkit")) return "grocery";
        if (pkg.contains("amazon") || pkg.contains("flipkart") || pkg.contains("meesho") || pkg.contains("myntra")
                || pkg.contains("ajio") || pkg.contains("fsn.nds") || pkg.contains("tatacliq")) return "shop";
        if (pkg.contains("youtube") || pkg.contains("netflix") || pkg.contains("avod") || pkg.contains("hotstar")) return "video";
        if (pkg.equals("com.android.vending")) return "apps";
        return null;
    }

    /** Words worth learning an app preference from: 3+ letters, not filler, not the app's own name. */
    public static List<String> contentTerms(String qLower, String appTitleLower) {
        List<String> out = new ArrayList<>();
        for (String t : qLower.split("[^\\p{L}\\p{N}]+")) {
            if (t.length() < 3 || out.contains(t)) continue;
            if (t.equals("for") || t.equals("the") || t.equals("and") || t.equals("search")) continue;
            if (appTitleLower != null && appTitleLower.contains(t)) continue;
            out.add(t);
        }
        return out;
    }
}
