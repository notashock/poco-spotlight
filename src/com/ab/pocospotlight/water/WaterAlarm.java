package com.ab.pocospotlight.water;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.time.ZoneId;

/**
 * Brings up a reminder at the moment a drink is due, and wakes the phone for it if it is asleep. There is at most one alarm, for the next question,
 * and none while a question is waiting: a sleeping phone is woken once per reminder and never just to look.
 */
public final class WaterAlarm extends BroadcastReceiver {

    /** Sets the alarm for the next question of today, or removes it. */
    static void plan(Context ctx, WaterLog w) {
        long at = WaterGate.running() && WaterGate.canSeeCalls(ctx) ? w.nextAsk(System.currentTimeMillis(), ZoneId.systemDefault()) : -1;
        if (at < 0) cancel(ctx);
        else set(ctx, at);
    }

    static void set(Context ctx, long at) {
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(ctx));
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(ctx)); // up to an hour late
    }

    static void cancel(Context ctx) {
        ctx.getSystemService(AlarmManager.class).cancel(intent(ctx));
    }

    private static PendingIntent intent(Context ctx) {
        return PendingIntent.getBroadcast(ctx, 0, new Intent(ctx, WaterAlarm.class), PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        WaterGate.onAlarm();
    }
}
