package com.ab.pocospotlight.ui;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.function.IntFunction;

/** Animated bar chart with tooltips; weekly mode selects a day on tap. */
public final class BarsView extends View {
    private final Look look;
    public String[] labels;
    public boolean tapSelects;
    public boolean touchable = true;
    public IntFunction<String> tip;
    public java.util.function.IntConsumer listener;
    public int barColor;
    public float full; // the value of a full bar; 0 = the highest bar is full
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float[] from = new float[0], to = new float[0];
    private float t = 1f;
    private int selectedBar = -1, touched = -1;
    private float avg = -1;
    private String avgLabel;
    private ValueAnimator anim;
    private final Runnable clearTip = () -> {
        touched = -1;
        invalidate();
    };

    public BarsView(Look look) {
        super(look.ctx);
        this.look = look;
        barColor = look.accent;
        txt.setTextAlign(Paint.Align.CENTER);
        txt.setTextSize(look.sp(11));
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(look.dp(1.2f));
        line.setPathEffect(new DashPathEffect(new float[]{look.dp(4), look.dp(4)}, 0));
    }

    public float target(int i) {
        return i >= 0 && i < to.length ? to[i] : 0;
    }

    public void setSelected(int i) {
        selectedBar = i;
        invalidate();
    }

    public void setAverage(float a, String label) {
        avg = a;
        avgLabel = label;
    }

    public void setValues(float[] v, boolean animate) {
        from = current(v.length);
        to = v;
        play(animate ? 650 : 0);
    }

    public void replay() {
        from = new float[to.length];
        play(650);
    }

    private void play(long ms) {
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(ms);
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
        int n = to.length;
        if (n == 0) return;
        float[] cur = current(n);
        float maxFrom = 0, maxTo = 0;
        for (float v : Look.fit(from, n)) maxFrom = Math.max(maxFrom, v);
        for (float v : to) maxTo = Math.max(maxTo, v);
        if (avg > 0) maxTo = Math.max(maxTo, avg);
        float max = full > 0 ? full : Look.lerp(maxFrom > 0 ? maxFrom : maxTo, maxTo, t);
        float topPad = tip != null ? look.dp(26) : look.dp(2);
        float bottomPad = labels != null ? look.dp(20) : 0;
        float chartH = getHeight() - topPad - bottomPad;
        float slot = getWidth() / (float) n;
        float bw = Math.min(slot * 0.58f, look.dp(26));
        for (int i = 0; i < n; i++) {
            float cx = slot * (i + 0.5f);
            r.set(cx - bw / 2, topPad, cx + bw / 2, topPad + chartH);
            p.setColor(look.track);
            canvas.drawRoundRect(r, bw / 2, bw / 2, p);
            float h = max > 0 ? cur[i] / max * chartH : 0;
            if (h > 0.5f) {
                h = Math.max(h, bw);
                r.set(cx - bw / 2, topPad + chartH - h, cx + bw / 2, topPad + chartH);
                boolean hi = i == touched || (i == selectedBar);
                boolean dim = (selectedBar >= 0 || touched >= 0) && !hi;
                p.setColor(dim ? Look.withAlpha(barColor, 0.45f) : barColor);
                canvas.drawRoundRect(r, bw / 2, bw / 2, p);
            }
            if (labels != null && i < labels.length && labels[i] != null) {
                txt.setColor(i == selectedBar ? look.text : look.text3);
                canvas.drawText(labels[i], labels.length == 24 ? cx - slot / 2 + txt.measureText(labels[i]) / 2 : cx,
                        getHeight() - look.dp(4), txt);
            }
        }
        if (avg > 0 && max > 0 && avgLabel != null) {
            float y = topPad + chartH - avg / max * chartH;
            line.setColor(look.text3);
            canvas.drawLine(0, y, getWidth(), y, line);
        }
        if (touched >= 0 && touched < n && tip != null) {
            String s = tip.apply(touched);
            txt.setTextSize(look.sp(12));
            float tw = txt.measureText(s) + look.dp(16);
            float cx = slot * (touched + 0.5f);
            float left = Math.max(0, Math.min(getWidth() - tw, cx - tw / 2));
            r.set(left, 0, left + tw, look.dp(22));
            p.setColor(look.text);
            canvas.drawRoundRect(r, look.dp(11), look.dp(11), p);
            txt.setColor(look.bg);
            canvas.drawText(s, left + tw / 2, look.dp(15.5f), txt);
            txt.setTextSize(look.sp(11));
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!touchable || to.length == 0) return false;
        int i = Math.max(0, Math.min(to.length - 1, (int) (e.getX() / (getWidth() / (float) to.length))));
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                removeCallbacks(clearTip);
                if (touched != i) {
                    touched = i;
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (tapSelects && listener != null) {
                    touched = -1;
                    invalidate();
                    listener.accept(i);
                } else {
                    postDelayed(clearTip, 2200);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                clearTip.run();
                return true;
            default:
                return true;
        }
    }
}
