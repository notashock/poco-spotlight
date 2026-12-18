package com.ab.pocospotlight.index;

import com.ab.pocospotlight.search.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** Plain-JVM self-check for FileIndex: LIKE matching (same as the old MediaStore query), candidates, sync merge. */
public class FileIndexTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static FileIndex.Entry f(long id, String name, long modified) {
        return new FileIndex.Entry(id, name, "application/pdf", "Download/", "/sdcard/Download/" + name, false, modified, 0);
    }

    private static List<Long> ids(List<FileIndex.Entry> l) {
        List<Long> out = new ArrayList<>();
        for (FileIndex.Entry e : l) out.add(e.mediaId);
        return out;
    }

    public static void main(String[] args) {
        check("substring", FileIndex.likeMatch("%offer%", "my offer letter.pdf"), true);
        check("prefix and suffix anchors", FileIndex.likeMatch("offer%", "my offer.pdf"), false);
        check("words in order", FileIndex.likeMatch("%offer%letter%", "offer_final letter.pdf"), true);
        check("words out of order", FileIndex.likeMatch("%letter%offer%", "offer letter.pdf"), false);
        check("subsequence", FileIndex.likeMatch("%r%s%m%", "resume.pdf"), true);
        check("underscore is one char", FileIndex.likeMatch("a_c", "abc"), true);
        check("underscore needs a char", FileIndex.likeMatch("a_c", "ac"), false);
        check("empty text", FileIndex.likeMatch("%x%", ""), false);
        check("only percent", FileIndex.likeMatch("%", ""), true);
        check("backtracking", FileIndex.likeMatch("%aab%", "aaab"), true);
        check("builder patterns match", FileIndex.likeMatch(SearchMatcher.buildFileLikePattern("offer letter"), "offer-letter.pdf"), true);

        List<FileIndex.Entry> files = new ArrayList<>(Arrays.asList(
                f(1, "Offer.pdf", 300), f(2, "notes.txt", 200), f(3, "offer copy.pdf", 100)));
        files.sort(FileIndex.NEWEST_FIRST);
        check("case-insensitive, newest first", ids(FileIndex.candidates(files, Arrays.asList("%OFFER%"), 24)), Arrays.asList(1L, 3L));
        check("cap", ids(FileIndex.candidates(files, Arrays.asList("%o%"), 1)), Collections.singletonList(1L));
        check("any variant", ids(FileIndex.candidates(files, Arrays.asList("%zzz%", "%notes%"), 24)), Collections.singletonList(2L));

        List<FileIndex.Entry> next = FileIndex.apply(files,
                Arrays.asList(f(2, "notes v2.txt", 400), f(4, "new.pdf", 50)), new HashSet<>(Arrays.asList(3L)));
        check("apply: update moves to front, delete, insert", ids(next), Arrays.asList(2L, 1L, 4L));
        check("apply: updated name", next.get(0).name, "notes v2.txt");
        check("apply: input untouched", files.size(), 3);
        check("apply: null deletes", FileIndex.apply(files, Collections.emptyList(), null).size(), 3);
        try {
            next.add(f(9, "x", 1));
            check("apply result is read-only", "mutable", "read-only");
        } catch (UnsupportedOperationException expected) {
        }

        if (failures > 0) {
            System.out.println(failures + " FileIndex checks failed");
            System.exit(1);
        }
        System.out.println("FileIndexTest: all checks passed");
    }
}
