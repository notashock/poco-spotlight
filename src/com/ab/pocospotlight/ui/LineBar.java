package com.ab.pocospotlight.ui;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Thin rounded progress line that grows to its value. */
public final class LineBar extends View {
    private final Look look;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float value, shown;
    private int color;
    private ValueAnimator anim;

    public LineBar(Look look) {
        super(look.ctx);
        this.look = look;
        color = look.accent;
    }

    public void setColor(int c) {
        color = c;
        invalidate();
    }

    public void setFraction(float f) {
        value = f;
        if (anim != null) anim.cancel();
        float start = shown;
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(700);
        anim.setInterpolator(Look.EMPHASIZED);
        anim.addUpdateListener(a -> {
            shown = Look.lerp(start, value, (float) a.getAnimatedValue());
            invalidate();
        });
        anim.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float h = getHeight();
        r.set(0, 0, getWidth(), h);
        p.setColor(look.track);
        canvas.drawRoundRect(r, h / 2, h / 2, p);
        if (shown > 0.001f) {
            r.set(0, 0, Math.max(h, getWidth() * shown), h);
            p.setColor(color);
            canvas.drawRoundRect(r, h / 2, h / 2, p);
        }
    }
}
