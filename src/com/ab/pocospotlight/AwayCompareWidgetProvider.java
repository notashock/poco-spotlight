package com.ab.pocospotlight;

import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Today's away time against the usual by this time of day. The ring is the counted day (6 AM to midnight),
 * filled by time away; the mark on it is the usual. Tapping the ring swaps the difference for the total,
 * tapping a day bar shows that day, and tapping anywhere else opens the week. Refreshed together with the
 * away time widget.
 */
public class AwayCompareWidgetProvider extends AppWidgetProvider {

    private static final String ACTION_DAY = "com.ab.pocospotlight.AWAY_DAY";
    private static final String ACTION_FACE = "com.ab.pocospotlight.AWAY_FACE";
    /** A square or a short row smaller than this (dp) shows less. */
    private static final int TINY_BELOW_DP = 140;
    private static final int[] BARS = {R.id.cmp_bar_0, R.id.cmp_bar_1, R.id.cmp_bar_2, R.id.cmp_bar_3,
            R.id.cmp_bar_4, R.id.cmp_bar_5, R.id.cmp_bar_6};
    private static final int[] LETTERS = {R.id.cmp_day_0, R.id.cmp_day_1, R.id.cmp_day_2, R.id.cmp_day_3,
            R.id.cmp_day_4, R.id.cmp_day_5, R.id.cmp_day_6};
    private static final int[] BOXES = {R.id.cmp_box_0, R.id.cmp_box_1, R.id.cmp_box_2, R.id.cmp_box_3,
            R.id.cmp_box_4, R.id.cmp_box_5, R.id.cmp_box_6};

    /** What each widget was tapped to; gone at the next refresh, so an unlocked phone always shows today. */
    static final class Pick {
        int daysAgo;
        boolean total;
    }

    private static final Map<Integer, Pick> sPicks = new HashMap<>();   // guarded by the class lock
    private static AwayTimeHistory.Comparison sShown;                   // guarded by the class lock

    @Override
    public void onReceive(Context ctx, Intent intent) {
        super.onReceive(ctx, intent);
        String action = intent.getAction();
        if (!ACTION_DAY.equals(action) && !ACTION_FACE.equals(action)) return;
        int id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
        int daysAgo = intent.getIntExtra(ACTION_DAY, 0);
        Context app = ctx.getApplicationContext();
        inBackground(() -> tapped(app, id, ACTION_FACE.equals(action), daysAgo));
    }

    @Override
    public void onUpdate(Context ctx, AppWidgetManager awm, int[] ids) {
        WidgetTimer.sync(ctx);
        Context app = ctx.getApplicationContext();
        inBackground(() -> refresh(app));
    }

    @Override
    public void onDisabled(Context ctx) {
        WidgetTimer.sync(ctx); // last one removed: stop the timer unless another widget needs it
    }

    @Override
    public void onAppWidgetOptionsChanged(Context ctx, AppWidgetManager awm, int id, Bundle options) {
        Context app = ctx.getApplicationContext();
        inBackground(() -> refresh(app)); // resized: another layout may fit
    }

    private void inBackground(Runnable work) {
        PendingResult result = goAsync(); // reading the usage events is too slow for the main thread
        SearchIndex.IO.execute(() -> {
            try {
                work.run();
            } finally {
                result.finish();
            }
        });
    }

    /** Redraws every one of these widgets with today; does nothing when there are none. Off the main thread. */
    public static synchronized void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, AwayCompareWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        sPicks.clear();
        try {
            sShown = UsageHistory.hasAccess(ctx) ? AwayTimeHistory.compare(ctx) : null;
            for (int id : ids) draw(ctx, awm, id);
        } catch (RuntimeException e) {
            DebugLog.e("widget", "away comparison widget update failed", e); // never crash the caller
        }
    }

    /** Redraws one widget from the numbers it already shows, so a tap answers at once. */
    private static synchronized void tapped(Context ctx, int id, boolean face, int daysAgo) {
        if (sShown == null) refresh(ctx); // the process was restarted since the last refresh
        Pick pick = sPicks.computeIfAbsent(id, k -> new Pick());
        if (face) pick.total = !pick.total;
        else pick.daysAgo = daysAgo;
        try {
            draw(ctx, AppWidgetManager.getInstance(ctx), id);
        } catch (RuntimeException e) {
            DebugLog.e("widget", "away comparison widget update failed", e);
        }
    }

    private static void draw(Context ctx, AppWidgetManager awm, int id) {
        Pick pick = sPicks.get(id);
        awm.updateAppWidget(id, build(ctx, id, awm.getAppWidgetOptions(id), sShown, pick == null ? new Pick() : pick));
    }

    /** c is null without Usage access. */
    static RemoteViews build(Context ctx, int id, Bundle options, AwayTimeHistory.Comparison c, Pick pick) {
        WidgetSize size = WidgetSize.of(options, WidgetSize.WIDE_TALL);
        int[] dp = WidgetSize.dp(options);
        boolean tiny = dp[0] > 0 && Math.min(dp[0], dp[1] >= WidgetSize.TALL_MIN_DP ? dp[1] : dp[0]) < TINY_BELOW_DP;
        RemoteViews v = new RemoteViews(ctx.getPackageName(), size == WidgetSize.WIDE_TALL ? R.layout.widget_away_compare
                : size == WidgetSize.SQUARE ? R.layout.widget_away_compare_square : R.layout.widget_away_compare_row);
        WidgetBackground.apply(ctx, v, R.id.cmp_root);
        Intent week = new Intent(ctx, AwayTimeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        v.setOnClickPendingIntent(R.id.cmp_root, PendingIntent.getActivity(ctx, 41, week,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        // The smallest sizes have room for one thing: the ring in a square, the words in a row. A low wide one
        // leaves the words out, because the ring already says them, so the day bars stay readable.
        // Everything is set every time, because the launcher reuses the old views.
        boolean low = size == WidgetSize.WIDE_TALL && dp[1] > 0 && dp[1] < WidgetSize.FULL_HEIGHT_MIN_DP;
        v.setViewVisibility(R.id.cmp_verdict, c != null && (low || size == WidgetSize.SQUARE && tiny) ? View.GONE : View.VISIBLE);
        if (size == WidgetSize.WIDE_TALL) keepInsideRing(ctx, v, dp);
        v.setViewVisibility(R.id.cmp_ring_box, size == WidgetSize.SMALL && tiny ? View.GONE : View.VISIBLE);
        v.setViewVisibility(R.id.cmp_week, c == null ? View.GONE : View.VISIBLE);
        if (c == null) {
            ring(v, 0f, -1f);
            v.setTextViewText(R.id.cmp_center, "–");
            v.setTextViewText(R.id.cmp_center_label, "");
            v.setTextViewText(R.id.cmp_total, "–");
            v.setTextViewText(R.id.cmp_verdict, "Allow Usage access");
            return v;
        }
        boolean today = pick.daysAgo == 0;
        long length = c.today.end - c.today.start;
        long away = today ? c.today.awayMs : Math.max(0, c.usual.totalMs(c.epochDay - pick.daysAgo));
        long usual = c.usual.averageMs(today ? c.today.nowShare(System.currentTimeMillis()) : 1f);
        String total = WellbeingStats.formatDuration(away);
        ring(v, away / (float) length, usual < 0 ? -1f : usual / (float) length);
        boolean showTotal = pick.total || usual < 0;
        v.setTextViewText(R.id.cmp_center, showTotal ? total : AwayUsual.signed(away, usual));
        v.setTextViewText(R.id.cmp_center_label, showTotal ? "away" : "vs usual");
        String day = today ? "" : LocalDate.ofEpochDay(c.epochDay - pick.daysAgo).getDayOfWeek()
                .getDisplayName(TextStyle.SHORT, Locale.getDefault()) + " · ";
        v.setTextViewText(R.id.cmp_total, day + total);
        v.setTextViewText(R.id.cmp_verdict, usual < 0 ? "Learning your usual"
                : size == WidgetSize.SMALL ? AwayUsual.signed(away, usual) + " vs usual" : AwayUsual.compare(away, usual));
        if (size == WidgetSize.SQUARE || size == WidgetSize.WIDE_TALL) { // in a row the ring has no text to swap
            v.setContentDescription(R.id.cmp_ring_box, total + " away, "
                    + (usual < 0 ? "usual not known yet" : AwayUsual.compare(away, usual)) + ". Tap to switch");
            v.setOnClickPendingIntent(R.id.cmp_ring_box, tap(ctx, id, ACTION_FACE, 0));
        }
        if (size == WidgetSize.WIDE_TALL) week(ctx, v, id, c, pick.daysAgo, length);
        return v;
    }

    /** Pads the text in the ring to the ring's width; the ring is as tall as the widget or two fifths as wide. */
    private static void keepInsideRing(Context ctx, RemoteViews v, int[] dp) {
        float box = (dp[0] - 36) * 2 / 5f, ring = Math.min(box, dp[1] - 24); // 24 is the padding, 36 adds the gap
        int pad = dp[0] == 0 ? 0 : Math.round(Math.max(0, (box - 0.7f * ring) / 2)
                * ctx.getResources().getDisplayMetrics().density);
        v.setViewPadding(R.id.cmp_center, pad, 0, pad, 0);
    }

    private static void ring(RemoteViews v, float away, float usual) {
        v.setInt(R.id.cmp_ring, "setImageLevel", Math.round(10_000 * Math.min(1f, away)));
        v.setInt(R.id.cmp_mark, "setImageLevel", Math.round(10_000 * Math.max(0f, Math.min(1f, usual))));
        v.setViewVisibility(R.id.cmp_mark, usual < 0 ? View.INVISIBLE : View.VISIBLE);
    }

    /** A bar for each of the last seven days, today last; the picked one is marked. */
    private static void week(Context ctx, RemoteViews v, int id, AwayTimeHistory.Comparison c, int picked, long length) {
        for (int i = 0; i < BARS.length; i++) {
            int daysAgo = BARS.length - 1 - i;
            long day = c.epochDay - daysAgo;
            long ms = daysAgo == 0 ? c.today.awayMs : c.usual.totalMs(day);
            java.time.DayOfWeek dow = LocalDate.ofEpochDay(day).getDayOfWeek();
            v.setInt(BARS[i], "setImageLevel", Math.round(10_000 * Math.max(0, ms) / (float) length));
            v.setTextViewText(LETTERS[i], dow.getDisplayName(TextStyle.NARROW, Locale.getDefault()));
            v.setInt(BOXES[i], "setBackgroundResource", daysAgo == picked ? R.drawable.bg_away_picked : 0);
            v.setContentDescription(BOXES[i], dow.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " "
                    + (ms < 0 ? "not known" : WellbeingStats.formatDuration(ms)));
            if (ms >= 0) v.setOnClickPendingIntent(BOXES[i], tap(ctx, id, ACTION_DAY, daysAgo));
        }
    }

    private static PendingIntent tap(Context ctx, int id, String action, int daysAgo) {
        Intent i = new Intent(ctx, AwayCompareWidgetProvider.class).setAction(action)
                .setData(Uri.parse("away:" + id + "/" + daysAgo)) // extras alone don't tell two intents apart
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(ACTION_DAY, daysAgo);
        return PendingIntent.getBroadcast(ctx, 42, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
