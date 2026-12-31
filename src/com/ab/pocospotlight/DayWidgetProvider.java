package com.ab.pocospotlight;

import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;
import com.ab.pocospotlight.water.WaterAlarm;
import com.ab.pocospotlight.water.WaterGate;
import com.ab.pocospotlight.water.WaterLog;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.RemoteViews;

import java.time.ZoneId;
import java.util.Date;

/**
 * Today at a glance: water, time away and screen time over a strip of the whole day, midnight to midnight. On the
 * strip time away is strong, estimated sleep is pale, and what is left before the needle is time on the phone; the
 * faint part at the end is the usual bedtime. Each figure opens its own page. Refreshed together with the away time
 * widgets, and whenever a drink is logged.
 */
public class DayWidgetProvider extends AppWidgetProvider {

    private static final int SLEEP_ALPHA = 110, PLANNED_ALPHA = 45; // of 255; time away is solid
    /** Room (dp) for the line under each figure, for the names in a single row, and for the next reminder. */
    private static final int SUB_MIN_DP = 122, LABEL_MIN_DP = 64, NEXT_MIN_DP = 320;
    /** A square narrower than this (dp) shows the icons without their names. */
    private static final int NAMES_MIN_DP = 150;

    /** Everything the widget shows, read once for all its copies. away and screen are null without Usage access. */
    static final class Today {
        long now;
        AwayTime.Day away;
        SleepTime sleep;
        WellbeingStats.Day screen;
        WaterLog water;
        long nextWater = -1;
    }

    @Override
    public void onUpdate(Context ctx, AppWidgetManager awm, int[] ids) {
        WidgetTimer.sync(ctx);
        refreshFromReceiver(ctx);
    }

    @Override
    public void onDisabled(Context ctx) {
        WidgetTimer.sync(ctx); // last one removed: stop the timer unless another widget needs it
    }

    @Override
    public void onAppWidgetOptionsChanged(Context ctx, AppWidgetManager awm, int id, Bundle options) {
        refreshFromReceiver(ctx); // resized: another layout may fit
    }

    private void refreshFromReceiver(Context ctx) {
        PendingResult result = goAsync(); // reading the usage events is too slow for the main thread
        Context app = ctx.getApplicationContext();
        SearchIndex.IO.execute(() -> {
            try {
                refresh(app);
            } finally {
                result.finish();
            }
        });
    }

    /** Redraws every one of these widgets; does nothing when there are none. Off the main thread. */
    public static synchronized void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, DayWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        try {
            Today t = new Today();
            t.now = System.currentTimeMillis();
            t.water = WaterGate.load(ctx);
            t.nextWater = WaterAlarm.next();
            if (UsageHistory.hasAccess(ctx)) {
                t.away = AwayTimeHistory.load(ctx, 1)[0];
                t.sleep = AwayTimeHistory.sleep(ctx);
                t.screen = ScreenTime.load(ctx, 1)[0];
            }
            for (int id : ids) awm.updateAppWidget(id, build(ctx, awm.getAppWidgetOptions(id), t));
        } catch (RuntimeException e) {
            DebugLog.e("widget", "day widget update failed", e); // never crash the caller
        }
    }

    /** Everything is set every time, because the launcher reuses the old views. */
    static RemoteViews build(Context ctx, Bundle options, Today t) {
        WidgetSize size = WidgetSize.of(options, WidgetSize.WIDE_TALL);
        int[] dp = WidgetSize.dp(options);
        boolean square = size == WidgetSize.SQUARE, tall = square || size == WidgetSize.WIDE_TALL;
        RemoteViews v = new RemoteViews(ctx.getPackageName(), square ? R.layout.widget_day_square : R.layout.widget_day);
        WidgetBackground.apply(ctx, v, R.id.day_root);

        boolean usage = t.away != null;
        boolean waterOn = t.water.enabled || t.water.ml(day(t)) > 0;
        v.setTextViewText(R.id.day_water, waterOn ? WaterLog.amount(t.water.ml(day(t))) : "–");
        v.setTextViewText(R.id.day_away, usage ? WellbeingStats.formatDuration(t.away.awayMs) : "–");
        v.setTextViewText(R.id.day_screen, usage ? WellbeingStats.formatDuration(t.screen.totalMs) : "–");

        boolean names = square ? dp[0] >= NAMES_MIN_DP
                : size == WidgetSize.WIDE_TALL || size == WidgetSize.WIDE && dp[1] >= LABEL_MIN_DP;
        show(v, names, R.id.day_water_label, R.id.day_away_label, R.id.day_screen_label);
        if (!square) {
            v.setTextViewText(R.id.day_water_sub, waterOn ? "of " + WaterLog.amount(t.water.goalMl) : "Tap to set up");
            v.setTextViewText(R.id.day_away_sub, usage ? "awake" : "");
            v.setTextViewText(R.id.day_screen_sub, !usage ? "" : t.screen.unlocks == 1 ? "1 unlock" : t.screen.unlocks + " unlocks");
            show(v, tall && (dp[1] == 0 || dp[1] >= SUB_MIN_DP), R.id.day_water_sub, R.id.day_away_sub, R.id.day_screen_sub);
            show(v, tall, R.id.day_foot, R.id.day_gap_top, R.id.day_gap_bottom);
            float density = ctx.getResources().getDisplayMetrics().density;
            int side = Math.round(16 * density), edge = Math.round((tall ? 12 : 6) * density); // a single row has no room to spare
            v.setViewPadding(R.id.day_root, side, edge, side, edge);
            boolean next = t.nextWater >= t.now && (dp[0] == 0 || dp[0] >= NEXT_MIN_DP);
            v.setTextViewText(R.id.day_next_water, next ? "Next water " + time(ctx, t.nextWater) : "");
            show(v, next, R.id.day_next_water);
        }
        show(v, tall && usage, R.id.day_strip_box, R.id.day_sleep_key);
        v.setTextViewText(R.id.day_sleep, usage ? sleepLine(ctx, t, square) : "Allow Usage access");
        if (tall && usage) {
            float density = ctx.getResources().getDisplayMetrics().density;
            int width = Math.min(1200, Math.round((dp[0] == 0 ? 345 : dp[0]) * density));
            v.setImageViewBitmap(R.id.day_strip, strip(t, width, Math.round(stripDp(square, dp[1]) * density)));
            v.setImageViewBitmap(R.id.day_needle, needle(t.away.nowShare(t.now), width, Math.round(2 * density)));
            v.setContentDescription(R.id.day_strip_box, "Today: asleep " + WellbeingStats.formatDuration(t.away.sleepMs)
                    + ", away " + WellbeingStats.formatDuration(t.away.awayMs));
        }

        Intent away = new Intent(ctx, usage ? AwayTimeActivity.class : WellbeingActivity.class);
        PendingIntent awayPage = open(ctx, 43, away);
        v.setOnClickPendingIntent(R.id.day_root, awayPage);
        v.setOnClickPendingIntent(R.id.day_away_box, awayPage);
        v.setOnClickPendingIntent(R.id.day_water_box, open(ctx, 44, new Intent(ctx, WellbeingActivity.class)
                .putExtra(WellbeingActivity.EXTRA_TAB, WellbeingActivity.TAB_WATER)));
        v.setOnClickPendingIntent(R.id.day_screen_box, open(ctx, 45, new Intent(ctx, WellbeingActivity.class)
                .putExtra(WellbeingActivity.EXTRA_TAB, WellbeingActivity.TAB_USAGE)));
        return v;
    }

    private static long day(Today t) {
        return AwayTime.dateAt(t.now, ZoneId.systemDefault()).toEpochDay();
    }

    /** "Slept 7h 12m · bed about 11:40 PM"; the bedtime only once it is learned and where it fits. */
    private static String sleepLine(Context ctx, Today t, boolean shortOnly) {
        String slept = "Slept " + WellbeingStats.formatDuration(t.away.sleepMs);
        if (shortOnly || !t.sleep.learned()) return slept;
        return slept + " · bed about " + time(ctx, t.sleep.nextBed(t.now, ZoneId.systemDefault()));
    }

    private static String time(Context ctx, long at) {
        return DateFormat.getTimeFormat(ctx).format(new Date(at));
    }

    /** About how tall the layout makes the strip, so that its round corners are not stretched much. */
    private static int stripDp(boolean square, int height) {
        return square ? 12 : Math.max(8, ((height == 0 ? 130 : height) - (height == 0 || height >= SUB_MIN_DP ? 94 : 81)) / 2 - 4);
    }

    /** The day from left to right. The layout tints it, so only the strength is drawn here. */
    private static Bitmap strip(Today t, int width, int height) {
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float corner = Math.min(height / 3f, width / 60f);
        android.graphics.Path round = new android.graphics.Path();
        round.addRoundRect(0, 0, width, height, corner, corner, android.graphics.Path.Direction.CW);
        c.clipPath(round);
        Paint p = new Paint();
        float perMs = width / (float) (t.away.end - t.away.start);
        for (long[] part : t.away.parts) {
            p.setAlpha(part[2] == 1 ? SLEEP_ALPHA : 255);
            c.drawRect((part[0] - t.away.start) * perMs, 0, (part[1] - t.away.start) * perMs, height, p);
        }
        long bed = t.sleep.nextBed(t.now, ZoneId.systemDefault());
        if (bed < t.away.end) {
            p.setAlpha(PLANNED_ALPHA);
            c.drawRect((bed - t.away.start) * perMs, 0, width, height, p);
        }
        return bmp;
    }

    private static Bitmap needle(float now, int width, int line) {
        Bitmap bmp = Bitmap.createBitmap(width, 1, Bitmap.Config.ARGB_8888);
        float x = (width - line) * now;
        new Canvas(bmp).drawRect(Math.round(x), 0, Math.round(x) + line, 1, new Paint());
        return bmp;
    }

    private static void show(RemoteViews v, boolean on, int... views) {
        for (int id : views) v.setViewVisibility(id, on ? View.VISIBLE : View.GONE);
    }

    private static PendingIntent open(Context ctx, int code, Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
