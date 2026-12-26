package com.ab.pocospotlight;

import android.appwidget.AppWidgetManager;
import android.os.Bundle;

/** The four shapes a resizable widget is laid out for. */
enum WidgetSize {
    /** One row, about 2 or 3 cells wide. */ SMALL,
    /** One row, wide. */ WIDE,
    /** Two or more rows, about 2 or 3 cells wide. */ SQUARE,
    /** Two or more rows, wide. */ WIDE_TALL;

    static final int WIDE_MIN_DP = 230, TALL_MIN_DP = 100;

    /** Below this height (dp) a WIDE_TALL widget has to leave something out; 5x2 is about this tall on some phones. */
    static final int FULL_HEIGHT_MIN_DP = 140;

    static WidgetSize of(Bundle options, WidgetSize unknown) {
        int[] dp = dp(options);
        return dp[0] == 0 || dp[1] == 0 ? unknown : of(dp[0], dp[1]);
    }

    static WidgetSize of(int widthDp, int heightDp) {
        boolean wide = widthDp >= WIDE_MIN_DP, tall = heightDp >= TALL_MIN_DP;
        return tall ? (wide ? WIDE_TALL : SQUARE) : (wide ? WIDE : SMALL);
    }

    /** {width, height}. Portrait home screens report them as MIN_WIDTH and MAX_HEIGHT; 0 means not known yet. */
    static int[] dp(Bundle options) {
        if (options == null) return new int[2];
        return new int[]{options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0),
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)};
    }
}
