package com.ab.pocospotlight.usage;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToLongFunction;

/**
 * Digital-wellbeing numbers from a stream of foreground events: screen time, app opens, unlocks,
 * longest session and the hourly spread, per day and per app. Pure Java (unit tested); the
 * Android side (WellbeingData) only turns UsageEvents into Events.
 */
public final class WellbeingStats {

    public static final int FG = 1, BG = 2, SCREEN_OFF = 3, UNLOCK = 4;
    /** A lost "paused" event must not count as hours of use. */
    public static final long MAX_SESSION_MS = 3 * 3_600_000L;

    /** Night use runs from 11 PM to 5 AM and belongs to the day it ends on, so last night shows under today. */
    private static final long NIGHT_BEFORE_MS = 3_600_000L, NIGHT_AFTER_MS = 5 * 3_600_000L;
    /** An app opened and left with less use than this is a quick check. */
    public static final long QUICK_MS = 60_000L;
    /** Smaller differences from the usual are noise, not a change in behaviour. */
    private static final long MIN_CHANGE_MS = 10 * 60_000L;

    public static final class Event {
        final int type;
        final long ts;
        final String pkg;

        public Event(int type, long ts, String pkg) {
            this.type = type;
            this.ts = ts;
            this.pkg = pkg;
        }
    }

    public static final class App {
        public final String pkg;
        public long ms;
        public int opens;
        public int sessions;
        public long longestMs;
        public final long[] hourly = new long[24];

        App(String pkg) {
            this.pkg = pkg;
        }
    }

    public static final class Day {
        final long start;
        public long totalMs;
        public int unlocks;
        public int opens;
        public long longestMs;
        String longestPkg;
        /** Use from 11 PM the evening before to 5 AM. */
        public long nightMs;
        /** Apps opened and left within a minute of use. */
        public int quickChecks;
        /** Time from midnight to the first use after 5 AM, or -1. */
        public long firstUseMs = -1;
        public final long[] hourly = new long[24];
        public final Map<String, App> apps = new HashMap<>();

        Day(long start) {
            this.start = start;
        }

        App app(String pkg) {
            App a = apps.get(pkg);
            if (a == null) apps.put(pkg, a = new App(pkg));
            return a;
        }

        public List<App> byTime() {
            List<App> l = new ArrayList<>(apps.values());
            l.sort((a, b) -> a.ms != b.ms ? Long.compare(b.ms, a.ms) : Integer.compare(b.opens, a.opens));
            return l;
        }

        public List<App> byOpens() {
            List<App> l = new ArrayList<>(apps.values());
            l.sort((a, b) -> a.opens != b.opens ? Integer.compare(b.opens, a.opens) : Long.compare(b.ms, a.ms));
            return l;
        }

        /** Hour (0-23) with the most use, or -1 for an empty day. */
        public int peakHour() {
            int best = -1;
            for (int h = 0; h < 24; h++) if (hourly[h] > 0 && (best < 0 || hourly[h] > hourly[best])) best = h;
            return best;
        }

        /** Screen time per unlock, or -1 without unlocks. */
        public long perUnlockMs() {
            return unlocks > 0 ? totalMs / unlocks : -1;
        }
    }

    /** The app used most above its usual on one day. */
    public static final class Change {
        public final String pkg;
        public final long extraMs;

        Change(String pkg, long extraMs) {
            this.pkg = pkg;
            this.extraMs = extraMs;
        }
    }

    /**
     * dayStarts: n+1 ascending midnights (the last one ends the final day). Events must be in time
     * order; apps in skip (launcher, this app, system UI) end sessions but are not counted.
     */
    public static Day[] compute(List<Event> events, long[] dayStarts, long now, Set<String> skip, ZoneId zone) {
        int n = dayStarts.length - 1;
        Day[] days = new Day[n];
        for (int i = 0; i < n; i++) days[i] = new Day(dayStarts[i]);
        String fg = null;      // counted app in front
        long fgStart = 0;
        Day visitDay = null;   // day of the current app visit, null when no counted app is being visited
        long visitMs = 0;      // use in that visit; moving between screens of one app continues it
        String lastFront = null; // any app in front, to tell a new open from moving between screens of one app
        for (Event e : events) {
            switch (e.type) {
                case FG:
                    if (fg != null) {
                        addSession(days, dayStarts, fg, fgStart, e.ts, zone);
                        visitMs += e.ts - fgStart;
                    }
                    if (e.pkg == null || !e.pkg.equals(lastFront)) {
                        if (visitDay != null && visitMs < QUICK_MS) visitDay.quickChecks++;
                        visitDay = null;
                        visitMs = 0;
                    }
                    boolean counted = e.pkg != null && !skip.contains(e.pkg);
                    if (counted && !e.pkg.equals(lastFront)) {
                        Day d = dayOf(days, dayStarts, e.ts);
                        if (d != null) {
                            d.opens++;
                            d.app(e.pkg).opens++;
                        }
                        visitDay = d;
                    }
                    lastFront = e.pkg;
                    fg = counted ? e.pkg : null;
                    fgStart = e.ts;
                    break;
                case BG:
                    if (fg != null && fg.equals(e.pkg)) {
                        addSession(days, dayStarts, fg, fgStart, e.ts, zone);
                        visitMs += e.ts - fgStart;
                        fg = null;
                    }
                    break;
                case SCREEN_OFF:
                    if (fg != null) {
                        addSession(days, dayStarts, fg, fgStart, e.ts, zone);
                        visitMs += e.ts - fgStart;
                    }
                    if (visitDay != null && visitMs < QUICK_MS) visitDay.quickChecks++;
                    visitDay = null;
                    visitMs = 0;
                    fg = null;
                    lastFront = null;
                    break;
                case UNLOCK:
                    Day d = dayOf(days, dayStarts, e.ts);
                    if (d != null) d.unlocks++;
                    break;
                default:
                    break;
            }
        }
        if (fg != null) addSession(days, dayStarts, fg, fgStart, now, zone);
        return days;
    }

    private static Day dayOf(Day[] days, long[] dayStarts, long ts) {
        for (int i = 0; i < days.length; i++) if (ts >= dayStarts[i] && ts < dayStarts[i + 1]) return days[i];
        return null;
    }

    private static void addSession(Day[] days, long[] dayStarts, String pkg, long start, long end, ZoneId zone) {
        end = Math.min(end, start + MAX_SESSION_MS);
        if (end <= start) return;
        for (int i = 0; i < days.length; i++) {
            long night = Math.min(end, dayStarts[i] + NIGHT_AFTER_MS) - Math.max(start, dayStarts[i] - NIGHT_BEFORE_MS);
            if (night > 0) days[i].nightMs += night;
            long first = Math.max(start, dayStarts[i] + NIGHT_AFTER_MS);
            if (days[i].firstUseMs < 0 && first < Math.min(end, dayStarts[i + 1])) days[i].firstUseMs = first - dayStarts[i];
            long s = Math.max(start, dayStarts[i]);
            long e = Math.min(end, dayStarts[i + 1]);
            if (e <= s) continue;
            Day d = days[i];
            App a = d.app(pkg);
            long len = e - s;
            d.totalMs += len;
            a.ms += len;
            a.sessions++;
            if (len > a.longestMs) a.longestMs = len;
            if (len > d.longestMs) {
                d.longestMs = len;
                d.longestPkg = pkg;
            }
            // Spread over clock hours.
            long t = s;
            while (t < e) {
                ZonedDateTime z = Instant.ofEpochMilli(t).atZone(zone);
                long next = z.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli();
                long chunk = Math.min(e, next) - t;
                d.hourly[z.getHour()] += chunk;
                a.hourly[z.getHour()] += chunk;
                t += chunk;
            }
        }
    }

    /** Days that count towards the average: they had use and are over, so not today (always last). */
    public static int fullDaysUsed(Day[] days) {
        int n = 0;
        for (int i = 0; i < days.length - 1; i++) if (days[i].totalMs > 0) n++;
        return n;
    }

    /** Average screen time per full day with use, or 0 before the first one. */
    public static long averageMs(Day[] days) {
        long sum = 0;
        for (int i = 0; i < days.length - 1; i++) sum += days[i].totalMs;
        int n = fullDaysUsed(days);
        return n > 0 ? sum / n : 0;
    }

    /** Usual value of one stat: its average over the full days with use; values below 0 mean "none" and are left out. */
    public static long usual(Day[] days, ToLongFunction<Day> stat) {
        long sum = 0;
        int n = 0;
        for (int i = 0; i < days.length - 1; i++) {
            long v = days[i].totalMs > 0 ? stat.applyAsLong(days[i]) : -1;
            if (v < 0) continue;
            sum += v;
            n++;
        }
        return n > 0 ? Math.round(sum / (double) n) : -1;
    }

    /** The app furthest above its own average over the full days, or null when nothing stands out. */
    public static Change biggestIncrease(Day[] days, int day) {
        int n = fullDaysUsed(days);
        if (n == 0) return null;
        Change best = null;
        for (App a : days[day].apps.values()) {
            long sum = 0;
            for (int i = 0; i < days.length - 1; i++) {
                App o = days[i].apps.get(a.pkg);
                if (o != null) sum += o.ms;
            }
            long extra = a.ms - sum / n;
            if (extra >= MIN_CHANGE_MS && (best == null || extra > best.extraMs)) best = new Change(a.pkg, extra);
        }
        return best;
    }

    /** "<1m", "42m", "3h", "3h 5m". */
    public static String formatDuration(long ms) {
        long min = ms / 60_000;
        if (min < 1) return ms > 0 ? "<1m" : "0m";
        if (min < 60) return min + "m";
        long h = min / 60, m = min % 60;
        return m == 0 ? h + "h" : h + "h " + m + "m";
    }

    private WellbeingStats() {}
}
