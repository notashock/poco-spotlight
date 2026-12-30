package com.ab.pocospotlight;

import com.ab.pocospotlight.index.SearchIndex;

import android.content.Context;
import android.widget.RemoteViews;

/**
 * Solid or see-through cards behind the home-screen widgets: one choice for all of them, made in App info.
 * The apps widget is left out: it never has a card. The colours are the device's own (widget_colors.xml),
 * so the launcher picks them and no redraw is needed when they change.
 */
final class WidgetBackground {

    private static final String PREFS = "widgets", KEY_SOLID = "solid_background";

    static boolean isSolid(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SOLID, true);
    }

    /** Main thread. Saves the choice and redraws every widget with a card. */
    static void setSolid(Context ctx, boolean solid) {
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SOLID, solid).apply();
        SpotlightWidgetProvider.refresh(app);
        ClockWidgetProvider.redraw(app);
        SearchIndex.IO.execute(() -> {
            AwayTimeWidgetProvider.refresh(app);
            AwayCompareWidgetProvider.refresh(app);
            DayWidgetProvider.refresh(app);
        });
    }

    /** On every update: the launcher reuses the old views, with whatever background they had. */
    static void apply(Context ctx, RemoteViews views, int root) {
        views.setInt(root, "setBackgroundResource", isSolid(ctx) ? R.drawable.bg_widget_solid : R.drawable.bg_widget_clear);
    }

    private WidgetBackground() {}
}
