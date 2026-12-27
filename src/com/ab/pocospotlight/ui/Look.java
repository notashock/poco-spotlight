package com.ab.pocospotlight.ui;

import com.ab.pocospotlight.R;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colors and building blocks of the dashboard screens. */
public final class Look {

    /** Material 3 motion curve. */
    public static final TimeInterpolator EMPHASIZED = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

    public final Context ctx;
    public final int bg, card, text, text2, text3, accent, onAccent, track, tonal, ripple, water;

    public Look(Context ctx) {
        this.ctx = ctx;
        bg = ctx.getColor(R.color.sp_bg);
        card = ctx.getColor(R.color.wb_card);
        text = ctx.getColor(R.color.sp_text);
        text2 = ctx.getColor(R.color.sp_text_secondary);
        text3 = ctx.getColor(R.color.sp_text_tertiary);
        accent = ctx.getColor(R.color.sp_accent);
        onAccent = ctx.getColor(R.color.wb_on_accent);
        track = ctx.getColor(R.color.wb_track);
        tonal = ctx.getColor(R.color.wb_tonal);
        ripple = ctx.getColor(R.color.sp_fg_22);
        water = ctx.getColor(R.color.sp_water);
    }

    public LinearLayout card() {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(20), dp(20), dp(20));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(card);
        bg.setCornerRadius(dp(26));
        c.setBackground(bg);
        return c;
    }

    public LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        return lp;
    }

    public TextView cardTitle(String s) {
        TextView t = text(18, text, true);
        t.setText(s);
        return t;
    }

    public TextView text(float sp, int color, boolean medium) {
        TextView t = new TextView(ctx);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    public TextView small(String s) {
        TextView t = text(12, text3, false);
        t.setText(s);
        t.setPadding(dp(2), dp(6), 0, 0);
        return t;
    }

    public TextView button(String label, View.OnClickListener click) {
        TextView b = text(14, accent, true);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(18), dp(11), dp(18), dp(11));
        b.setBackground(ripple(tonal, 22, false));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        b.setLayoutParams(lp);
        return b;
    }

    public RippleDrawable ripple(int fill, int radiusDp, boolean transparent) {
        GradientDrawable content = new GradientDrawable();
        content.setColor(transparent ? 0 : fill);
        content.setCornerRadius(dp(radiusDp));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(dp(radiusDp));
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    public int dp(float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, ctx.getResources().getDisplayMetrics());
    }

    public static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    public static float[] fit(float[] a, int n) {
        float[] out = new float[n];
        System.arraycopy(a, 0, out, 0, Math.min(a.length, n));
        return out;
    }

    public static int withAlpha(int color, float a) {
        return (Math.round(((color >>> 24) & 0xFF) * a) << 24) | (color & 0x00FFFFFF);
    }

    public static String hourLabel(int h, boolean longForm) {
        int h12 = h % 12 == 0 ? 12 : h % 12;
        String ap = h < 12 ? (longForm ? " AM" : "a") : (longForm ? " PM" : "p");
        return h12 + ap;
    }
}
