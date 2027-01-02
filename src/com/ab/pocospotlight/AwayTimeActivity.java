package com.ab.pocospotlight;

import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** A card over the home screen, opened from the away time widget: this week, Monday to Sunday. */
public class AwayTimeActivity extends Activity {

    private static final int WHITE = 0xFFFFFFFF, SOFT = 0xD9FFFFFF;

    private static final int HEALTH_NIGHTS = 7;

    private TextView total, range, average, note, health;
    private WeekView week;
    private int loadSeq;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 31) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            getWindow().getAttributes().setBlurBehindRadius(dp(24));
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_away_week);
        card.setPadding(dp(16), dp(16), dp(16), dp(20));
        card.setClickable(true); // a tap on the card must not close it

        LinearLayout head = row();
        head.addView(text("Weekly away time", 15, WHITE, "monospace"), new LinearLayout.LayoutParams(0, -2, 1));
        head.addView(icon(R.drawable.ic_away), new LinearLayout.LayoutParams(dp(20), dp(20)));
        card.addView(head);
        total = text("", 30, WHITE, "serif");
        card.addView(total, below(14));
        range = text("", 13, SOFT, "sans-serif");
        card.addView(range, below(2));

        LinearLayout avg = row();
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0x2EFFFFFF);
        pill.setCornerRadius(dp(8));
        avg.setBackground(pill);
        avg.setPadding(dp(10), dp(7), dp(10), dp(7));
        avg.addView(text("Day average", 14, WHITE, "sans-serif"), new LinearLayout.LayoutParams(0, -2, 1));
        average = text("", 14, WHITE, "monospace");
        avg.addView(average);
        card.addView(avg, below(16));

        week = new WeekView(this);
        LinearLayout.LayoutParams chart = new LinearLayout.LayoutParams(-1, dp(210));
        chart.topMargin = dp(24);
        card.addView(week, chart);
        note = text("", 12, SOFT, "sans-serif");
        card.addView(note, below(12));
        health = text("", 12, WHITE, "sans-serif");
        health.setPadding(0, dp(8), 0, dp(8));
        health.setVisibility(View.GONE);
        card.addView(health, below(4));

        ImageView close = icon(R.drawable.ic_qb_close);
        close.setContentDescription("Close");
        close.setPadding(dp(14), dp(14), dp(14), dp(14));
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0x33FFFFFF);
        close.setBackground(circle);
        close.setOnClickListener(v -> finish());

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.addView(card, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(48), dp(48));
        clp.topMargin = dp(32);
        column.addView(close, clp);

        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        lp.setMargins(dp(24), 0, dp(24), 0);
        root.addView(column, lp);
        root.setOnClickListener(v -> finish());
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        LocalDate today = AwayTime.dateAt(System.currentTimeMillis(), ZoneId.systemDefault());
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault());
        range.setText(f.format(monday) + " – " + f.format(monday.plusDays(6)));
        week.set(monday, new AwayTime.Day[0]);
        if (!UsageHistory.hasAccess(this)) {
            health.setVisibility(View.GONE);
            total.setText("–");
            average.setText("–");
            note.setText("Away time comes from Android's screen and unlock history. Tap here to allow Usage access.");
            note.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));
            return;
        }
        note.setOnClickListener(null);
        note.setClickable(false);
        load(today, monday);
        // On this screen the phone always allows the read; the widgets need the background permission as well.
        Context app = getApplicationContext();
        HealthSleep.sync(this, true, () -> {
            runOnUiThread(() -> {
                if (!isFinishing()) load(today, monday);
            });
            WidgetTimer.redraw(app);
        });
    }

    private void load(LocalDate today, LocalDate monday) {
        int seq = ++loadSeq;
        Context app = getApplicationContext();
        SearchIndex.IO.execute(() -> {
            try {
                AwayTime.Day[] days = AwayTimeHistory.load(app, today.getDayOfWeek().getValue());
                SleepTime sleep = AwayTimeHistory.sleep(app);
                runOnUiThread(() -> {
                    if (seq != loadSeq || isFinishing()) return;
                    long avg = AwayTime.averageMs(days);
                    total.setText(hrMin(AwayTime.totalMs(days)));
                    average.setText(avg < 0 ? "–" : hrMin(avg));
                    week.set(monday, days);
                    note.setText("Counted all day, from screen off until you unlock or use the phone. Your sleep is left out.");
                    note.append(sleep.learned() ? " You usually sleep from " + clock(sleep.bed) + " to " + clock(sleep.wake) + "."
                            : " Until your usual hours are known, " + clock(sleep.bed) + " to " + clock(sleep.wake) + " is assumed.");
                    showHealth(sleep.recordedNights(today, HEALTH_NIGHTS, ZoneId.systemDefault()));
                });
            } catch (RuntimeException e) {
                DebugLog.e("wellbeing", "away time load failed", e);
            }
        });
    }

    /** Where the sleep comes from, and the next step towards recorded sleep. */
    private void showHealth(int nights) {
        health.setVisibility(HealthSleep.supported() ? View.VISIBLE : View.GONE);
        if (!HealthSleep.allowed(this)) {
            health.setText("Sleep is estimated from phone breaks. Tap to use the sleep your health app recorded.");
            health.setOnClickListener(v -> HealthSleep.ask(this));
        } else if (nights == 0) {
            health.setText("Health Connect has no recent nights, so sleep is estimated. Turn on sleep sharing in your health app. Tap to open Health Connect.");
            health.setOnClickListener(v -> HealthSleep.openSettings(this));
        } else {
            health.setText("Your health app recorded " + nights + " of the last " + HEALTH_NIGHTS + " nights. The others are estimated.");
            health.setOnClickListener(v -> HealthSleep.openSettings(this));
        }
    }

    /** Minutes after midnight, or before it if negative, as a time of day. */
    private String clock(int minutes) {
        int m = Math.floorMod(minutes, 24 * 60);
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, m / 60);
        c.set(java.util.Calendar.MINUTE, m % 60);
        return android.text.format.DateFormat.getTimeFormat(this).format(c.getTime());
    }

    private static String hrMin(long ms) {
        long min = ms / 60_000;
        return min < 60 ? min + " min" : min / 60 + " hr " + min % 60 + " min";
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private ImageView icon(int res) {
        ImageView v = new ImageView(this);
        v.setImageResource(res);
        v.setColorFilter(WHITE);
        return v;
    }

    private TextView text(String s, int sp, int color, String font) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(font, Typeface.NORMAL));
        return t;
    }

    private LinearLayout.LayoutParams below(int marginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(marginDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** A dot for each day so far, higher for more time away (the full height is 24 hours); today is bold. */
    private static final class WeekView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private LocalDate monday;
        private AwayTime.Day[] days = {};

        WeekView(Context ctx) {
            super(ctx);
            paint.setTextAlign(Paint.Align.CENTER);
        }

        void set(LocalDate firstDay, AwayTime.Day[] soFar) {
            monday = firstDay;
            days = soFar;
            StringBuilder said = new StringBuilder();
            DateTimeFormatter f = DateTimeFormatter.ofPattern("EEEE", Locale.getDefault());
            for (int i = 0; i < days.length; i++) {
                said.append(f.format(monday.plusDays(i))).append(' ').append(hrMin(days[i].awayMs)).append(". ");
            }
            setContentDescription(said);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (monday == null) return;
            float d = getResources().getDisplayMetrics().density;
            float step = getWidth() / 7f, top = 8 * d, bottom = getHeight() - 30 * d;
            paint.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
            for (int i = 0; i < 7; i++) {
                float x = step * i + step / 2f;
                if (i > 0) {
                    paint.setColor(0x66FFFFFF);
                    for (float y = top; y <= bottom; y += 4 * d) c.drawCircle(step * i, y, 0.6f * d, paint);
                }
                boolean today = i == days.length - 1;
                if (i < days.length && days[i].awayMs > 0) {
                    paint.setColor(WHITE);
                    float y = bottom - (bottom - top) * Math.min(1f, days[i].awayShare());
                    c.drawCircle(x, y, (today ? 4 : 3) * d, paint);
                }
                paint.setColor(today ? WHITE : SOFT);
                paint.setFakeBoldText(today);
                c.drawText(String.valueOf(monday.plusDays(i).getDayOfMonth()), x, getHeight() - 8 * d, paint);
            }
        }
    }
}
