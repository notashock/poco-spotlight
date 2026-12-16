package com.ab.pocospotlight;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Home screen row of the apps the user usually opens at this hour; refreshed as habits and the hour change. */
public class TimeAppsWidgetProvider extends AppWidgetProvider {

    private static final int[] SLOTS = {R.id.tod_app_0, R.id.tod_app_1, R.id.tod_app_2, R.id.tod_app_3, R.id.tod_app_4};
    private static String sLastPushed = null;

    @Override
    public void onUpdate(Context ctx, AppWidgetManager awm, int[] ids) {
        sLastPushed = null;
        refresh(ctx);
    }

    /** Pushes a new row only when the app list actually changed, so app switches stay cheap. */
    static void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, TimeAppsWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        List<String> ranked = rankedForNow(ctx, SLOTS.length * 2); // extra: some may be uninstalled
        String key = ranked.toString();
        if (key.equals(sLastPushed)) return; // checked before any package-manager calls
        List<String> apps = launchable(ctx, ranked, SLOTS.length);

        PackageManager pm = ctx.getPackageManager();
        RemoteViews views = new RemoteViews(ctx.getPackageName(), R.layout.widget_time_apps);
        int size = Math.round(48 * ctx.getResources().getDisplayMetrics().density);
        for (int i = 0; i < SLOTS.length; i++) {
            if (i >= apps.size()) {
                views.setViewVisibility(SLOTS[i], View.INVISIBLE);
                continue;
            }
            String pkg = apps.get(i);
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) {
                views.setViewVisibility(SLOTS[i], View.INVISIBLE);
                continue;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                views.setImageViewBitmap(SLOTS[i], toBitmap(pm.getApplicationIcon(pkg), size));
            } catch (Exception e) {
                continue;
            }
            views.setViewVisibility(SLOTS[i], View.VISIBLE);
            views.setOnClickPendingIntent(SLOTS[i], PendingIntent.getActivity(ctx, 700 + i, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }
        awm.updateAppWidget(ids, views);
        sLastPushed = key;
    }

    static List<String> appsForNow(Context ctx, int n) {
        return launchable(ctx, rankedForNow(ctx, n * 2), n);
    }

    private static List<String> launchable(Context ctx, List<String> ranked, int n) {
        List<String> out = new ArrayList<>();
        PackageManager pm = ctx.getPackageManager();
        for (String pkg : ranked) {
            if (pm.getLaunchIntentForPackage(pkg) != null) out.add(pkg);
            if (out.size() >= n) break;
        }
        return out;
    }

    private static List<String> rankedForNow(Context ctx, int n) {
        Map<String, Integer> usage = TimeOfDayUsage.parse(ctx.getSharedPreferences("spotlight_prefs", Context.MODE_PRIVATE)
                .getString(TimeOfDayUsage.PREF_KEY, ""));
        Set<String> exclude = new HashSet<>();
        exclude.add(ctx.getPackageName());
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return TimeOfDayUsage.top(usage, hour, n, exclude);
    }

    private static Bitmap toBitmap(Drawable d, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, size, size);
        d.draw(c);
        return b;
    }
}
