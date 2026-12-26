package com.ab.pocospotlight;

import com.ab.pocospotlight.index.SearchIndex;

import android.content.Context;
import android.widget.RemoteViews;

/** Solid or see-through cards behind the home-screen widgets: one choice for all of them, made in App info. */
final class WidgetBackground {

    private static final String PREFS = "widgets", KEY_SOLID = "solid_background";

    static boolean isSolid(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SOLID, true);
    }

    /** Main thread. Saves the choice and redraws every widget. */
    static void setSolid(Context ctx, boolean solid) {
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SOLID, solid).apply();
        SpotlightWidgetProvider.refresh(app);
        ClockWidgetProvider.redraw(app);
        SearchIndex.IO.execute(() -> {
            TimeAppsWidgetProvider.iconsChanged(app, null);
            AwayTimeWidgetProvider.refresh(app);
            AwayCompareWidgetProvider.refresh(app);
        });
    }

    /** The clock, apps and search widgets: espresso in light and dark mode, because their text is always light. */
    static void espresso(Context ctx, RemoteViews views, int root) {
        set(views, root, isSolid(ctx) ? R.drawable.bg_widget_solid : R.drawable.bg_widget_pill);
    }

    /** Both away time widgets, which follow light and dark mode. */
    static void away(Context ctx, RemoteViews views, int root) {
        set(views, root, isSolid(ctx) ? R.drawable.bg_away_widget : R.drawable.bg_away_clear);
    }

    /** On every update: the launcher reuses the old views, with whatever background they had. */
    private static void set(RemoteViews views, int root, int drawable) {
        views.setInt(root, "setBackgroundResource", drawable);
    }

    private WidgetBackground() {}
}
