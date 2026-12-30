package com.ab.pocospotlight;

import com.ab.pocospotlight.usage.*;
import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.ui.IconCache;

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
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Home screen rows of the apps the user is likely to open next; refreshed when the home screen appears, on unlock and every half hour. */
public class TimeAppsWidgetProvider extends AppWidgetProvider {

    private static final int[] SLOTS = {R.id.tod_app_0, R.id.tod_app_1, R.id.tod_app_2, R.id.tod_app_3, R.id.tod_app_4,
            R.id.tod_app_5, R.id.tod_app_6, R.id.tod_app_7, R.id.tod_app_8, R.id.tod_app_9};
    private static final int PER_ROW = 5;
    /** Below this height (dp) only one row fits. */
    private static final int TWO_ROW_MIN_DP = 90;
    private static String sLastPushed = null;
    private static List<String> sShown = new ArrayList<>();

    @Override
    public void onUpdate(Context ctx, AppWidgetManager awm, int[] ids) {
        WidgetTimer.sync(ctx);
        sLastPushed = null;
        refresh(ctx);
    }

    @Override
    public void onDisabled(Context ctx) {
        WidgetTimer.sync(ctx); // last one removed: stop the timer unless the other widget needs it
    }

    @Override
    public void onAppWidgetOptionsChanged(Context ctx, AppWidgetManager awm, int id, Bundle options) {
        sLastPushed = null; // resized: the row count may change
        refresh(ctx);
    }

    /** Background thread. Draws the rows again when this app is in them; pkg null = redraw whatever it shows. */
    static synchronized void iconsChanged(Context ctx, String pkg) {
        if (pkg != null && !sShown.contains(pkg)) return;
        sLastPushed = null; // same apps, new pictures
        refresh(ctx);
    }

    /** Pushes new rows only when the apps or a widget's size class changed. Called from several threads. */
    public static synchronized void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, TimeAppsWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        boolean[] twoRows = new boolean[ids.length];
        StringBuilder sizes = new StringBuilder();
        for (int i = 0; i < ids.length; i++) {
            twoRows[i] = hasRoomForTwoRows(awm.getAppWidgetOptions(ids[i]));
            sizes.append(twoRows[i] ? '2' : '1');
        }
        List<String> ranked = rankedForNow(ctx, SLOTS.length * 2); // extra: some may be uninstalled
        List<String> apps = SwitchPredictor.keepPlaces(sShown, launchable(ctx, ranked, SLOTS.length), PER_ROW);
        String key = apps + "|" + sizes;
        if (key.equals(sLastPushed)) return;

        PackageManager pm = ctx.getPackageManager();
        // 56dp: what an icon gets at 5x2. Sent as PNG, because ten bitmaps would pass the 1 MB binder limit.
        int size = Math.round(56 * ctx.getResources().getDisplayMetrics().density);
        List<Icon> icons = new ArrayList<>();
        List<PendingIntent> taps = new ArrayList<>();
        for (int i = 0; i < apps.size(); i++) {
            Intent launch = pm.getLaunchIntentForPackage(apps.get(i));
            Icon icon = null;
            if (launch != null) {
                try {
                    icon = toIcon(IconCache.load(pm, apps.get(i), launch.getComponent()), size);
                } catch (Exception ignored) {
                }
            }
            if (icon == null) continue;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            icons.add(icon);
            taps.add(PendingIntent.getActivity(ctx, 700 + icons.size() - 1, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }
        RemoteViews one = null, two = null;
        try {
            for (int i = 0; i < ids.length; i++) {
                if (twoRows[i]) {
                    if (two == null) two = build(ctx, icons, taps, true);
                    awm.updateAppWidget(ids[i], two);
                } else {
                    if (one == null) one = build(ctx, icons, taps, false);
                    awm.updateAppWidget(ids[i], one);
                }
            }
            sLastPushed = key;
            sShown = apps;
        } catch (RuntimeException e) {
            DebugLog.e("widget", "apps widget update failed", e); // never crash the caller (search, a11y service)
        }
    }

    private static RemoteViews build(Context ctx, List<Icon> icons, List<PendingIntent> taps, boolean twoRows) {
        RemoteViews views = new RemoteViews(ctx.getPackageName(), R.layout.widget_time_apps);
        views.setInt(R.id.tod_root, "setBackgroundResource", 0); // a widget placed before this had a card, and the launcher reuses it
        int shown = twoRows ? SLOTS.length : PER_ROW;
        for (int i = 0; i < SLOTS.length; i++) {
            if (i >= shown || i >= icons.size()) {
                views.setViewVisibility(SLOTS[i], View.INVISIBLE);
                continue;
            }
            views.setImageViewIcon(SLOTS[i], icons.get(i));
            views.setViewVisibility(SLOTS[i], View.VISIBLE);
            views.setOnClickPendingIntent(SLOTS[i], taps.get(i));
        }
        // A second row with nothing in it would just leave a gap.
        views.setViewVisibility(R.id.tod_row_1, twoRows && icons.size() > PER_ROW ? View.VISIBLE : View.GONE);
        return views;
    }

    /** Portrait home screens report the real height as MAX_HEIGHT; 0 means not known yet. */
    private static boolean hasRoomForTwoRows(Bundle options) {
        int h = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        return h == 0 || h >= TWO_ROW_MIN_DP;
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

    /** The predicted next apps, then this hour's usual ones for any places left. */
    private static List<String> rankedForNow(Context ctx, int n) {
        List<String> out = new ArrayList<>(SwitchSuggestions.widgetApps(ctx));
        Map<String, Integer> usage = UsageHistory.load(ctx);
        Set<String> exclude = new HashSet<>(SwitchPredictor.HIDDEN);
        exclude.add(ctx.getPackageName());
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        exclude.addAll(out);
        out.addAll(TimeOfDayUsage.top(usage, java.time.LocalDate.now().toEpochDay(), hour, n, exclude));
        return out;
    }

    private static Icon toIcon(Drawable d, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, size, size);
        d.draw(c);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, png);
        return Icon.createWithData(png.toByteArray(), 0, png.size());
    }
}
