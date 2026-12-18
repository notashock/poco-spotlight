package com.ab.pocospotlight.search;

import java.util.List;

/**
 * Plain-JVM self-check for SearchMatcher (no JUnit in this repo). Run:
 *   javac -d out src/com/ab/pocospotlight/SearchMatcher.java test/com/ab/pocospotlight/SearchMatcherTest.java
 *   java -cp out com.ab.pocospotlight.SearchMatcherTest
 */
public class SearchMatcherTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    public static void main(String[] args) {
        // Matching ranks
        check("prefix", SearchMatcher.scoreMatch("whatsapp", "w", "wh"), 0);
        check("word start", SearchMatcher.scoreMatch("google maps", "gm", "maps"), 1);
        check("glued words", SearchMatcher.scoreMatch("hclofferletter.pdf", "h", "offer letter"), 2);
        check("initials", SearchMatcher.scoreMatch("google play store", "gps", "gps"), 3);
        check("subsequence", SearchMatcher.scoreMatch("calculator", "c", "clc"), 4);
        check("no match", SearchMatcher.scoreMatch("camera", "c", "xyz"), -1);

        // SQL LIKE patterns
        check("loose like", SearchMatcher.buildLikePattern("rsm"), "%r%s%m%");
        check("file like single", SearchMatcher.buildFileLikePattern("resume"), "%resume%");
        check("file like multi", SearchMatcher.buildFileLikePattern("offer letter"), "%offer%letter%");

        // Number variants (fix 12: no "ph1" / "of10" noise)
        check("phone untouched", SearchMatcher.expandNumberVariants("phone"), List.of("phone"));
        check("often untouched", SearchMatcher.expandNumberVariants("often"), List.of("often"));
        check("word to digit", SearchMatcher.expandNumberVariants("one").contains("1"), true);
        check("digit to word", SearchMatcher.expandNumberVariants("1").contains("one"), true);
        check("glued digit", SearchMatcher.expandNumberVariants("1plus").contains("oneplus"), true);
        check("year untouched", SearchMatcher.expandNumberVariants("2024"), List.of("2024"));

        // Math
        check("precedence", SearchMatcher.tryEvalMath("2+3*4"), "14");
        check("decimal", SearchMatcher.tryEvalMath("10/4"), "2.5");
        check("parens", SearchMatcher.tryEvalMath("(1+2)*3"), "9");
        check("div by zero", SearchMatcher.tryEvalMath("1/0"), null);
        check("not math", SearchMatcher.tryEvalMath("abc"), null);

        // Ranking
        check("rank base", SearchMatcher.computeRankScore(0, 100, 0), 100);
        check("rank learned capped", SearchMatcher.computeRankScore(0, 100, 10000), 1);
        check("rank tier", SearchMatcher.computeRankScore(4, 100, 0), 3100);
        check("category food", SearchMatcher.queryCategory("chicken biryani"), "food");
        check("category last word wins", SearchMatcher.queryCategory("iphone review"), "video");
        check("category none", SearchMatcher.queryCategory("ashok"), null);
        check("app category music before video", SearchMatcher.appCategory("com.google.android.apps.youtube.music"), "music");
        check("app category video", SearchMatcher.appCategory("com.google.android.youtube"), "video");
        check("terms drop filler and app name", SearchMatcher.contentTerms("search iphone 15 case on amazon", "amazon shopping").toString(), "[iphone, case]");

        if (failures > 0) {
            System.out.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All SearchMatcher checks passed");
    }
}
