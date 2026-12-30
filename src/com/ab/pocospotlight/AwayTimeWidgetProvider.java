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
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;

/**
 * Time spent away from the phone today, after the Nothing OS 5 widget. The bar is the whole day, filled
 * by the time away and then, paler, by the estimated sleep; the needle under it is now, so the gap up to it is time
 * on the phone. Redrawn on unlock, when the home screen appears and every half hour (WidgetTimer). Tapping opens the week.
 */
public class AwayTimeWidgetProvider extends AppWidgetProvider {

    /** From this width (dp) quarter marks are drawn under the bar; below it the widget is about 2x2. */
    private static final int WIDE_MIN_DP = 220;
    private static final int SCALE_W = 1000, SCALE_H = 100; // the needle picture, stretched to the bar's width

    @Override
    public void onUpdate(Context ctx, AppWidgetManager awm, int[] ids) {
        WidgetTimer.sync(ctx);
        refreshFromReceiver(ctx);
    }

    @Override
    public void onDisabled(Context ctx) {
        WidgetTimer.sync(ctx); // last one removed: stop the timer unless the other widget needs it
    }

    @Override
    public void onAppWidgetOptionsChanged(Context ctx, AppWidgetManager awm, int id, Bundle options) {
        refreshFromReceiver(ctx); // resized: the layout may change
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

    /** Redraws every away time widget; does nothing when there are none. Off the main thread. */
    public static synchronized void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, AwayTimeWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        try {
            AwayTime.Day day = UsageHistory.hasAccess(ctx) ? AwayTimeHistory.load(ctx, 1)[0] : null;
            for (int id : ids) {
                // Portrait home screens report the real width as MIN_WIDTH; 0 means not known yet.
                Bundle options = awm.getAppWidgetOptions(id);
                int width = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                awm.updateAppWidget(id, build(ctx, day, width == 0 || width >= WIDE_MIN_DP));
            }
        } catch (RuntimeException e) {
            DebugLog.e("widget", "away time widget update failed", e); // never crash the caller
        }
    }

    /** day is null without Usage access. */
    static RemoteViews build(Context ctx, AwayTime.Day day, boolean wide) {
        RemoteViews views = new RemoteViews(ctx.getPackageName(), R.layout.widget_away_time);
        WidgetBackground.apply(ctx, views, R.id.away_root);
        views.setTextViewText(R.id.away_label, day == null ? "Allow Usage access" : "Away");
        views.setTextViewText(R.id.away_total, day == null ? "–" : WellbeingStats.formatDuration(day.awayMs));
        views.setProgressBar(R.id.away_bar, 1000, day == null ? 0 : Math.round(1000 * day.awayShare()), false);
        views.setInt(R.id.away_bar, "setSecondaryProgress", day == null ? 0 : Math.round(1000 * (day.awayShare() + day.sleepShare())));
        views.setImageViewBitmap(R.id.away_needle,
                needle(day == null ? -1f : day.nowShare(System.currentTimeMillis()), wide));
        Intent open = new Intent(ctx, AwayTimeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        views.setOnClickPendingIntent(R.id.away_root, PendingIntent.getActivity(ctx, 40, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return views;
    }

    /** Needle at now (0 to 1, none when negative) and, on a wide widget, marks at each quarter. The layout tints it. */
    private static Bitmap needle(float now, boolean wide) {
        Bitmap bmp = Bitmap.createBitmap(SCALE_W, SCALE_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float line = wide ? 3f : 7f; // the narrow widget squeezes the picture more
        float room = SCALE_W - line;
        if (wide) {
            p.setColor(0x66000000);
            for (int i = 0; i <= 4; i++) c.drawRect(room * i / 4f, 12, room * i / 4f + line, 28, p);
        }
        if (now >= 0) {
            p.setColor(0xFF000000);
            c.drawRect(room * now, wide ? 42 : 18, room * now + line, wide ? 96 : 72, p);
        }
        return bmp;
    }
}
