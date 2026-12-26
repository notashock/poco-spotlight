package com.ab.pocospotlight;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

public class SpotlightWidgetProvider extends AppWidgetProvider {

    static void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        draw(ctx, awm, awm.getAppWidgetIds(new ComponentName(ctx, SpotlightWidgetProvider.class)));
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        draw(context, appWidgetManager, appWidgetIds);
    }

    private static void draw(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_spotlight);
            WidgetBackground.espresso(context, views, R.id.spotlight_widget_root);

            Intent intent = new Intent(context, SpotlightActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pendingIntent = PendingIntent.getActivity(
                    context,
                    0,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            views.setOnClickPendingIntent(R.id.spotlight_widget_root, pendingIntent);

            appWidgetManager.updateAppWidget(appWidgetId, views);
        }
    }
}
