package com.ab.pocospotlight.ui;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Donut of app shares; segments morph between days. */
public final class RingView extends View {
    private final Look look;
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint note = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private float[] from = new float[0], to = new float[0];
    private int[] colors = new int[0];
    private float t = 1f;
    private String c1 = "", c2 = "", c3 = "";
    private ValueAnimator anim;

    public RingView(Look look) {
        super(look.ctx);
        this.look = look;
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.BUTT);
        big.setTextAlign(Paint.Align.CENTER);
        big.setColor(look.text);
        big.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        big.setTextSize(look.sp(34));
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(look.text2);
        small.setTextSize(look.sp(14));
        note.setTextAlign(Paint.Align.CENTER);
        note.setColor(look.accent);
        note.setTextSize(look.sp(12));
    }

    public void setCenter(String a, String b, String c) {
        c1 = a;
        c2 = b;
        c3 = c;
        invalidate();
    }

    public void setData(float[] fr, int[] cols, boolean animate) {
        float[] cur = current(fr.length);
        from = cur;
        to = fr;
        colors = cols;
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(animate ? 900 : 0);
        anim.setInterpolator(Look.EMPHASIZED);
        anim.addUpdateListener(a -> {
            t = (float) a.getAnimatedValue();
            invalidate();
        });
        t = 0f;
        anim.start();
    }

    private float[] current(int n) {
        float[] f = Look.fit(from, n), g = Look.fit(to, n), out = new float[n];
        for (int i = 0; i < n; i++) out[i] = Look.lerp(f[i], g[i], t);
        return out;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float stroke = look.dp(20);
        float size = Math.min(getWidth(), getHeight()) - look.dp(8);
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = size / 2f - stroke / 2f;
        box.set(cx - r, cy - r, cx + r, cy + r);
        arc.setStrokeWidth(stroke);
        arc.setColor(look.track);
        canvas.drawArc(box, 0, 360, false, arc);
        float[] cur = current(colors.length);
        int nonZero = 0;
        for (float v : cur) if (v > 0.002f) nonZero++;
        float gap = nonZero > 1 ? 2.4f : 0f;
        float start = -90f;
        for (int i = 0; i < cur.length; i++) {
            float sweep = cur[i] * 360f;
            if (sweep > gap + 0.3f) {
                arc.setColor(colors[i]);
                canvas.drawArc(box, start + gap / 2f, sweep - gap, false, arc);
            }
            start += sweep;
        }
        float y = cy + big.getTextSize() * 0.18f;
        canvas.drawText(c1, cx, y, big);
        canvas.drawText(c2, cx, y + look.sp(22), small);
        if (!c3.isEmpty()) canvas.drawText(c3, cx, y + look.sp(40), note);
    }
}
