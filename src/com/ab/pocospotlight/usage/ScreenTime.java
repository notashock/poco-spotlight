package com.ab.pocospotlight.usage;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reads the system's usage events for WellbeingStats. Needs Usage access. */
public final class ScreenTime {

    /** The last n days, today last. Off the main thread. */
    public static WellbeingStats.Day[] load(Context ctx, int n) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        long[] starts = new long[n + 1];
        for (int i = 0; i <= n; i++) {
            starts[i] = today.minusDays(n - 1 - i).atStartOfDay(zone).toInstant().toEpochMilli();
        }
        long now = System.currentTimeMillis();
        Set<String> skip = new HashSet<>();
        skip.add(ctx.getPackageName());
        skip.add("com.android.systemui");
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        for (ResolveInfo ri : ctx.getPackageManager().queryIntentActivities(home, 0)) {
            skip.add(ri.activityInfo.packageName); // the home screen is not an app the user picks
        }
        List<WellbeingStats.Event> events = new ArrayList<>();
        UsageStatsManager usm = ctx.getSystemService(UsageStatsManager.class);
        if (usm != null) {
            // Start early so an app already open at the first midnight still counts.
            UsageEvents ue = usm.queryEvents(starts[0] - WellbeingStats.MAX_SESSION_MS, now);
            UsageEvents.Event e = new UsageEvents.Event();
            while (ue != null && ue.hasNextEvent()) {
                ue.getNextEvent(e);
                int type;
                switch (e.getEventType()) {
                    case UsageEvents.Event.MOVE_TO_FOREGROUND: type = WellbeingStats.FG; break;  // ACTIVITY_RESUMED
                    case UsageEvents.Event.MOVE_TO_BACKGROUND: type = WellbeingStats.BG; break;  // ACTIVITY_PAUSED
                    case 16: type = WellbeingStats.SCREEN_OFF; break;                            // SCREEN_NON_INTERACTIVE
                    case 18: type = WellbeingStats.UNLOCK; break;                                // KEYGUARD_HIDDEN
                    default: continue;
                }
                events.add(new WellbeingStats.Event(type, e.getTimeStamp(), e.getPackageName()));
            }
        }
        return WellbeingStats.compute(events, starts, now, skip, zone);
    }

    private ScreenTime() {}
}
