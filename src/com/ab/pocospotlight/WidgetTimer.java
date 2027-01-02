package com.ab.pocospotlight;

import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.HealthSleep;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * Half-hourly refresh of the apps, away time and day widgets that never wakes the phone. The system's own timer
 * (updatePeriodMillis) does wake it, day and night, so they keep that at 0. Unlocking refreshes them too.
 */
public class WidgetTimer extends BroadcastReceiver {

    /** Any thread. Runs the timer while one of these widgets is on the home screen, and stops it otherwise. */
    static void sync(Context ctx) {
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am == null) return;
        PendingIntent tick = PendingIntent.getBroadcast(ctx, 50, new Intent(ctx, WidgetTimer.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (!placed(ctx, TimeAppsWidgetProvider.class) && !placed(ctx, AwayTimeWidgetProvider.class)
                && !placed(ctx, AwayCompareWidgetProvider.class) && !placed(ctx, DayWidgetProvider.class)) {
            am.cancel(tick);
            return;
        }
        // ELAPSED_REALTIME, not _WAKEUP: a tick due while the phone sleeps waits until something else wakes it.
        am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_HALF_HOUR, AlarmManager.INTERVAL_HALF_HOUR, tick);
    }

    /** Off the main thread. Draws what is known now, and once more if a health app has recorded new sleep. */
    static void refreshWidgets(Context ctx) {
        redraw(ctx);
        HealthSleep.sync(ctx, false, () -> redraw(ctx));
    }

    /** Off the main thread. */
    static void redraw(Context ctx) {
        TimeAppsWidgetProvider.refresh(ctx);
        AwayTimeWidgetProvider.refresh(ctx);
        AwayCompareWidgetProvider.refresh(ctx);
        DayWidgetProvider.refresh(ctx);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        PowerManager pm = context.getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) return; // nobody is looking; unlocking refreshes them
        PendingResult result = goAsync();
        Context app = context.getApplicationContext();
        SearchIndex.IO.execute(() -> {
            try {
                refreshWidgets(app);
            } finally {
                result.finish();
            }
        });
    }

    private static boolean placed(Context ctx, Class<?> provider) {
        int[] ids = AppWidgetManager.getInstance(ctx).getAppWidgetIds(new ComponentName(ctx, provider));
        return ids != null && ids.length > 0;
    }
}
