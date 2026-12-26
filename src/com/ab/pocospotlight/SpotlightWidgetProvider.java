package com.ab.pocospotlight;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.RemoteViews;

/** The search bar; from two rows up it also has shortcuts to voice search, Digital Wellbeing and away time. */
public class SpotlightWidgetProvider extends AppWidgetProvider {

    static void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        draw(ctx, awm, awm.getAppWidgetIds(new ComponentName(ctx, SpotlightWidgetProvider.class)));
    }

    @Override
    public void onUpdate(Context ctx, AppWidgetManager awm, int[] ids) {
        draw(ctx, awm, ids);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context ctx, AppWidgetManager awm, int id, Bundle options) {
        draw(ctx, awm, new int[]{id}); // resized: another layout may fit
    }

    private static void draw(Context ctx, AppWidgetManager awm, int[] ids) {
        for (int id : ids) awm.updateAppWidget(id, build(ctx, awm.getAppWidgetOptions(id)));
    }

    static RemoteViews build(Context ctx, Bundle options) {
        boolean tall = WidgetSize.of(options, WidgetSize.WIDE) == WidgetSize.WIDE_TALL;
        RemoteViews views = new RemoteViews(ctx.getPackageName(),
                tall ? R.layout.widget_spotlight_tall : R.layout.widget_spotlight);
        WidgetBackground.apply(ctx, views, R.id.spotlight_widget_root);
        views.setOnClickPendingIntent(R.id.spotlight_widget_root, open(ctx, 0, new Intent(ctx, SpotlightActivity.class)));
        if (!tall) return views;
        views.setOnClickPendingIntent(R.id.spotlight_voice, ClockWidgetProvider.searchIntent(ctx, true, 1));
        views.setOnClickPendingIntent(R.id.spotlight_wellbeing, open(ctx, 60, new Intent(ctx, WellbeingActivity.class)));
        views.setOnClickPendingIntent(R.id.spotlight_away, open(ctx, 61, new Intent(ctx, AwayTimeActivity.class)));
        return views;
    }

    private static PendingIntent open(Context ctx, int requestCode, Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
