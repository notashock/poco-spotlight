package com.ab.pocospotlight.usage;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.SharedPreferences;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Reads the system's screen and unlock events for AwayTime. Needs Usage access and Android 9 (API 28). */
public final class AwayTimeHistory {

    /** Read this much before the first day, to see whether a break was already running when it starts. */
    private static final long LEAD_MS = 24 * 3_600_000L;

    private static final String PREFS = "away_usual";
    /** Android keeps about ten days of events. */
    private static final int LOOK_BACK = 10;

    /** The last n days, today last. Off the main thread. */
    public static AwayTime.Day[] load(Context ctx, int n) {
        ZoneId zone = ZoneId.systemDefault();
        long now = System.currentTimeMillis();
        LocalDate last = AwayTime.dateAt(now, zone);
        AwayTime.Day[] days = new AwayTime.Day[n];
        for (int i = 0; i < n; i++) days[i] = AwayTime.dayOf(last.minusDays(n - 1 - i), zone);
        AwayTime.fill(days, read(ctx, days[0].start - LEAD_MS, now), now, sleep(ctx), zone);
        return days;
    }

    /** The usual sleeping hours, worked out once a day from the nights before today. Off the main thread. */
    public static synchronized SleepTime sleep(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        ZoneId zone = ZoneId.systemDefault();
        long now = System.currentTimeMillis();
        LocalDate today = AwayTime.dateAt(now, zone);
        if (prefs.getLong("slept_on", -1) == today.toEpochDay()) {
            return new SleepTime(prefs.getInt("bed", 0), prefs.getInt("wake", 0), prefs.getInt("nights", 0), HealthSleep.saved(ctx));
        }
        LocalDate first = today.minusDays(LOOK_BACK);
        long from = AwayTime.dayOf(first, zone).start - LEAD_MS;
        SleepTime s = SleepTime.learn(AwayTime.breaks(read(ctx, from, now), now), HealthSleep.saved(ctx), first, today.minusDays(1), zone);
        prefs.edit().putInt("bed", s.bed).putInt("wake", s.wake).putInt("nights", s.nights)
                .putLong("slept_on", today.toEpochDay()).apply();
        return s;
    }

    /** A health app recorded another night, or corrected one: work out the last days again at the next load. */
    static synchronized void forget(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("slept_on").remove("added24_on").apply();
    }

    private static List<WellbeingStats.Event> read(Context ctx, long from, long now) {
        List<WellbeingStats.Event> out = new ArrayList<>();
        UsageStatsManager usm = ctx.getSystemService(UsageStatsManager.class);
        UsageEvents events = usm == null ? null : usm.queryEvents(from, now);
        UsageEvents.Event e = new UsageEvents.Event();
        while (events != null && events.hasNextEvent()) {
            events.getNextEvent(e);
            int type;
            switch (e.getEventType()) {
                case UsageEvents.Event.ACTIVITY_RESUMED:
                    if ("com.android.systemui".equals(e.getPackageName())) continue; // lock screen, not use
                    type = WellbeingStats.FG;
                    break;
                case UsageEvents.Event.SCREEN_INTERACTIVE: type = AwayTime.SCREEN_ON; break;
                case UsageEvents.Event.SCREEN_NON_INTERACTIVE: type = WellbeingStats.SCREEN_OFF; break;
                case UsageEvents.Event.KEYGUARD_HIDDEN: type = WellbeingStats.UNLOCK; break;
                default: continue;
            }
            out.add(new WellbeingStats.Event(type, e.getTimeStamp(), e.getPackageName()));
        }
        return out;
    }

    /** Today so far with the usual to hold it against. */
    public static final class Comparison {
        public AwayTime.Day today;
        public long epochDay;
        public AwayUsual usual;

        /** Time away on that day; -1 when unknown, such as before the history starts. */
        public long awayMs(long day) {
            return day == epochDay ? today.awayMs : usual.totalMs(day);
        }

        /** The usual to hold that day against: by this time of day for today, else for a whole day. -1 = none yet. */
        public long usualMs(long day, long now) {
            return usual.averageMs(day == epochDay ? today.nowShare(now) : 1f);
        }
    }

    /** Reads only today's events, except the first time each day, when the days finished since are added. */
    public static synchronized Comparison compare(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Comparison c = new Comparison();
        c.epochDay = AwayTime.dateAt(System.currentTimeMillis(), ZoneId.systemDefault()).toEpochDay();
        c.usual = AwayUsual.parse(prefs.getString("days24", ""));
        boolean due = prefs.getLong("added24_on", -1) != c.epochDay;
        AwayTime.Day[] days = load(ctx, due ? LOOK_BACK : 1);
        c.today = days[days.length - 1];
        if (due) {
            for (int i = 0; i < days.length - 1; i++) c.usual.add(c.epochDay - (days.length - 1 - i), days[i]);
        }
        c.usual.trim(c.epochDay);
        if (due) {
            prefs.edit().putString("days24", c.usual.serialize()).putLong("added24_on", c.epochDay)
                    .remove("days").remove("added_on").apply(); // up to 1.9.2, counted from 6 AM: not comparable
        }
        return c;
    }

    private AwayTimeHistory() {}
}
