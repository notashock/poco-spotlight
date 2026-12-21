package com.ab.pocospotlight.usage;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Reads the system's screen and unlock events for AwayTime. Needs Usage access and Android 9 (API 28). */
public final class AwayTimeHistory {

    /** Read this much before the first day, to see whether a break was already running when it starts. */
    private static final long LEAD_MS = 24 * 3_600_000L;

    /** The last n counted days, the current one last. Off the main thread. */
    public static AwayTime.Day[] load(Context ctx, int n) {
        ZoneId zone = ZoneId.systemDefault();
        long now = System.currentTimeMillis();
        LocalDate last = AwayTime.dateAt(now, zone);
        AwayTime.Day[] days = new AwayTime.Day[n];
        for (int i = 0; i < n; i++) days[i] = AwayTime.dayOf(last.minusDays(n - 1 - i), zone);
        List<WellbeingStats.Event> out = new ArrayList<>();
        UsageStatsManager usm = ctx.getSystemService(UsageStatsManager.class);
        UsageEvents events = usm == null ? null : usm.queryEvents(days[0].start - LEAD_MS, now);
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
        AwayTime.fill(days, out, now);
        return days;
    }

    private AwayTimeHistory() {}
}
