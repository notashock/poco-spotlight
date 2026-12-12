package com.ab.pocospotlight;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.util.Calendar;

public class ClockWidgetProvider extends AppWidgetProvider {

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, ClockWidgetProvider.class));
            onUpdate(context, manager, ids);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        String greeting = getGreetingForHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY));

        for (int appWidgetId : appWidgetIds) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_clock);
            views.setTextViewText(R.id.clock_greeting, greeting);

            Intent spotlightIntent = new Intent(context, SpotlightActivity.class);
            spotlightIntent.setAction("com.ab.pocospotlight.OPEN_SEARCH");
            spotlightIntent.putExtra(SpotlightActivity.EXTRA_START_MIC, false);
            spotlightIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

            PendingIntent pendingIntent = PendingIntent.getActivity(
                    context,
                    0,
                    spotlightIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent);

            Intent voiceIntent = new Intent(context, SpotlightActivity.class);
            voiceIntent.setAction("com.ab.pocospotlight.OPEN_VOICE");
            voiceIntent.putExtra(SpotlightActivity.EXTRA_START_MIC, true);
            voiceIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

            PendingIntent voicePendingIntent = PendingIntent.getActivity(
                    context,
                    1,
                    voiceIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            views.setOnClickPendingIntent(R.id.widget_btn_mic, voicePendingIntent);

            appWidgetManager.updateAppWidget(appWidgetId, views);
        }
    }

    private String getGreetingForHour(int hour) {
        if (hour >= 5 && hour < 12) {
            return "Good Morning";
        } else if (hour >= 12 && hour < 17) {
            return "Good Afternoon";
        } else if (hour >= 17 && hour < 21) {
            return "Good Evening";
        } else {
            return "Good Night";
        }
    }
}
