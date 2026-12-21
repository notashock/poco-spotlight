package com.ab.pocospotlight.index;

import static com.ab.pocospotlight.search.SearchMatcher.extractInitials;
import static com.ab.pocospotlight.search.SearchMatcher.scoreMatchVariants;
import static com.ab.pocospotlight.search.SearchMatcher.stripDigitsAndSpaces;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Contact search rules, free of Android so they run in plain unit tests: merging phone rows with
 * WhatsApp rows, and turning matches into one row per person with the number worth showing.
 * ContactDirectory feeds it from the contacts provider and call log.
 */
public final class ContactBook {

    /** One number of one contact. */
    public static final class Entry {
        public final String displayName;
        public final String displayNameLower;
        final String initials;
        public final String phone;
        final String phoneDigits;
        public final long whatsappDataId;
        public final long contactId;
        public String waNumber;   // number WhatsApp stores for this row (international digits), null if not on WhatsApp
        long lastDialed;   // last outgoing call to this number, 0 if never / no call-log access

        public Entry(long contactId, String displayName, String phone, long whatsappDataId) {
            this.contactId = contactId;
            this.displayName = displayName;
            this.displayNameLower = displayName.toLowerCase(Locale.ROOT);
            this.initials = extractInitials(this.displayNameLower);
            this.phone = phone;
            this.phoneDigits = stripDigitsAndSpaces(phone);
            this.whatsappDataId = whatsappDataId;
        }
    }

    /** One person in the results: the number to show, its WhatsApp row (may be another number), best match score. */
    public static final class Match {
        public final Entry shown;
        public final Entry whatsApp;
        public final int score;
        public final int numberCount;

        Match(Entry shown, Entry whatsApp, int score, int numberCount) {
            this.shown = shown;
            this.whatsApp = whatsApp;
            this.score = score;
            this.numberCount = numberCount;
        }
    }

    /** Last 10 digits, so +91 98xxx and 098xxx are the same number. */
    public static String phoneTail(String phone) {
        if (phone == null) return "";
        String d = phone.replaceAll("[^0-9]", "");
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    /** Collects provider rows, then {@link #build} turns them into entries. */
    public static final class Builder {
        private final Map<Long, String> names = new LinkedHashMap<>();
        private final Map<Long, List<String>> phones = new HashMap<>();
        private final Map<Long, Map<String, Long>> waData = new HashMap<>();
        private final Map<Long, Map<String, String>> waNum = new HashMap<>();

        void addPhone(long contactId, String name, String phone) {
            if (name != null && !name.isEmpty()) names.putIfAbsent(contactId, name.trim());
            if (phone == null || phone.trim().isEmpty()) return;
            String trimmed = phone.trim();
            String tail = phoneTail(trimmed);
            List<String> list = phones.computeIfAbsent(contactId, k -> new ArrayList<>());
            for (int i = 0; i < list.size(); i++) {
                if (phoneTail(list.get(i)).equals(tail)) {
                    // Same number twice: keep the spelling with the country code.
                    if (trimmed.startsWith("+") && !list.get(i).startsWith("+")) list.set(i, trimmed);
                    return;
                }
            }
            list.add(trimmed);
        }

        /** data1 is WhatsApp's "digits@s.whatsapp.net". */
        void addWhatsApp(long dataId, long contactId, String name, String data1) {
            if (name != null && !name.isEmpty()) names.putIfAbsent(contactId, name.trim());
            String num = "";
            if (data1 != null) {
                int at = data1.indexOf('@');
                num = at > 0 ? data1.substring(0, at) : data1;
            }
            String tail = phoneTail(num);
            if (tail.isEmpty()) return;
            waData.computeIfAbsent(contactId, k -> new HashMap<>()).putIfAbsent(tail, dataId);
            waNum.computeIfAbsent(contactId, k -> new HashMap<>()).putIfAbsent(tail, num);
        }

        /** dialedAt: phone tail -> last outgoing call time. */
        List<Entry> build(Map<String, Long> dialedAt) {
            List<Entry> list = new ArrayList<>();
            for (Map.Entry<Long, String> c : names.entrySet()) {
                long id = c.getKey();
                String name = c.getValue();
                Map<String, Long> wa = waData.get(id);
                Map<String, String> wn = waNum.get(id);
                Set<String> emitted = new HashSet<>();
                List<String> ph = phones.get(id);
                if (ph != null) {
                    for (String p : ph) {
                        String tail = phoneTail(p);
                        emitted.add(tail);
                        long waId = wa != null && wa.containsKey(tail) ? wa.get(tail) : -1L;
                        Entry e = new Entry(id, name, p, waId);
                        if (waId > 0 && wn != null) e.waNumber = wn.get(tail);
                        e.lastDialed = dialedAt.getOrDefault(tail, 0L);
                        list.add(e);
                    }
                }
                if (wa != null) {
                    // WhatsApp numbers the address book doesn't list.
                    for (Map.Entry<String, Long> w : wa.entrySet()) {
                        if (!emitted.add(w.getKey())) continue;
                        String num = wn != null ? wn.get(w.getKey()) : w.getKey();
                        Entry e = new Entry(id, name, num, w.getValue());
                        e.waNumber = num;
                        e.lastDialed = dialedAt.getOrDefault(w.getKey(), 0L);
                        list.add(e);
                    }
                }
            }
            return list;
        }
    }

    /** All numbers of one contact; empty when it no longer exists. */
    public static List<Entry> withId(List<Entry> all, String contactId) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : all) if (String.valueOf(e.contactId).equals(contactId)) out.add(e);
        return out;
    }

    /** The number most recently called from this phone, or null when none is known. */
    public static Entry lastCalled(List<Entry> all) {
        Entry last = null;
        for (Entry e : all) if (e.lastDialed > 0 && (last == null || e.lastDialed > last.lastDialed)) last = e;
        return last;
    }

    /**
     * Matching people, one Match each, in index order. The shown number is the one the query typed,
     * else the last dialled, else the WhatsApp one.
     */
    public static List<Match> search(List<Entry> all, String query, List<String> qVariants) {
        String digits = stripDigitsAndSpaces(query);
        Map<Long, Entry> best = new LinkedHashMap<>();
        Map<Long, Entry> bestWa = new HashMap<>();
        Map<Long, Integer> scoreOf = new HashMap<>();
        Map<Long, Integer> count = new HashMap<>();
        Set<Long> typedNumber = new HashSet<>();
        for (Entry e : all) {
            int s = scoreMatchVariants(e.displayNameLower, e.initials, qVariants);
            boolean typed = false;
            if (s < 0 && !digits.isEmpty() && e.phoneDigits.contains(digits)) {
                s = e.phoneDigits.startsWith(digits) ? 1 : 2;
                typed = true;
            }
            if (s < 0) continue;
            long id = e.contactId;
            count.merge(id, 1, Integer::sum);
            scoreOf.merge(id, s, Math::min);
            Entry cur = best.get(id);
            if (cur == null || preferNumber(e, typed, cur, typedNumber.contains(id))) {
                best.put(id, e);
                if (typed) typedNumber.add(id);
            }
            Entry wa = bestWa.get(id);
            if (e.waNumber != null && (wa == null || e.lastDialed > wa.lastDialed)) bestWa.put(id, e);
        }
        List<Match> out = new ArrayList<>();
        for (Entry e : best.values()) {
            Entry wa = e.waNumber != null ? e : bestWa.get(e.contactId);
            out.add(new Match(e, wa, scoreOf.get(e.contactId), count.get(e.contactId)));
        }
        return out;
    }

    private static boolean preferNumber(Entry a, boolean aTyped, Entry b, boolean bTyped) {
        if (aTyped != bTyped) return aTyped;
        if (a.lastDialed != b.lastDialed) return a.lastDialed > b.lastDialed;
        return a.waNumber != null && b.waNumber == null;
    }

    private ContactBook() {}
}
