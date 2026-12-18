package com.ab.pocospotlight.index;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The on-device file list search scans instead of asking MediaStore on every keystroke.
 * Pure Java (unit tested): the entry type, the newest-first order, applying a sync's changes,
 * and the same name filter the old MediaStore LIKE query used.
 */
public final class FileIndex {

    /** Above this many files the list is not kept in memory; search asks the index database instead. */
    public static final int MEMORY_LIMIT = 30_000;
    /** Same cap as the old MediaStore query: the newest matching rows, then ranked. */
    public static final int CANDIDATES = 24;

    public static final Comparator<Entry> NEWEST_FIRST = (a, b) -> {
        int c = Long.compare(b.dateModified, a.dateModified);
        return c != 0 ? c : Long.compare(b.mediaId, a.mediaId);
    };

    public static final class Entry {
        public final long mediaId;
        public final String name;
        final String nameLower;
        public final String mime;         // may be null
        public final String relPath;      // may be null
        public final String path;         // may be null
        public final boolean isDir;
        final long dateModified;   // seconds, MediaStore DATE_MODIFIED
        final long generation;     // MediaStore GENERATION_MODIFIED, 0 below Android 11

        public Entry(long mediaId, String name, String mime, String relPath, String path, boolean isDir,
              long dateModified, long generation) {
            this.mediaId = mediaId;
            this.name = name;
            this.nameLower = name.toLowerCase(Locale.ROOT);
            this.mime = mime;
            this.relPath = relPath;
            this.path = path;
            this.isDir = isDir;
            this.dateModified = dateModified;
            this.generation = generation;
        }
    }

    /**
     * New newest-first list: existing entries with the same id replaced by changed ones,
     * deleted ids removed. Inputs are not modified.
     */
    public static List<Entry> apply(List<Entry> existing, List<Entry> changed, Set<Long> deleted) {
        Map<Long, Entry> byId = new HashMap<>(existing.size() + changed.size());
        for (Entry e : existing) byId.put(e.mediaId, e);
        for (Entry e : changed) byId.put(e.mediaId, e);
        if (deleted != null) for (Long id : deleted) byId.remove(id);
        List<Entry> out = new ArrayList<>(byId.values());
        out.sort(NEWEST_FIRST);
        return Collections.unmodifiableList(out);
    }

    /** The newest entries (up to max) whose name matches any LIKE pattern. files must be newest first. */
    public static List<Entry> candidates(List<Entry> files, List<String> likePatterns, int max) {
        List<String> patterns = new ArrayList<>(likePatterns.size());
        for (String p : likePatterns) patterns.add(p.toLowerCase(Locale.ROOT));
        List<Entry> out = new ArrayList<>(max);
        for (Entry e : files) {
            for (String p : patterns) {
                if (likeMatch(p, e.nameLower)) {
                    out.add(e);
                    break;
                }
            }
            if (out.size() >= max) break;
        }
        return out;
    }

    /** SQL LIKE on already-lowercased text: '%' any run, '_' any one character. */
    public static boolean likeMatch(String pattern, String text) {
        int p = 0, t = 0, starP = -1, starT = 0;
        while (t < text.length()) {
            char pc = p < pattern.length() ? pattern.charAt(p) : 0;
            if (p < pattern.length() && pc != '%' && (pc == '_' || pc == text.charAt(t))) {
                p++;
                t++;
            } else if (p < pattern.length() && pc == '%') {
                starP = p++;
                starT = t;
            } else if (starP >= 0) {
                p = starP + 1;
                t = ++starT;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '%') p++;
        return p == pattern.length();
    }

    private FileIndex() {}
}
