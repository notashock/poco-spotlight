package com.ab.pocospotlight;

import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;
import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.update.AppUpdater;
import com.ab.pocospotlight.water.WaterGate;
import com.ab.pocospotlight.water.WaterLog;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.LongFunction;
import java.util.function.ToLongFunction;

/**
 * Digital Wellbeing dashboard: screen time, unlocks, app opens and longest session for each of the
 * last 7 days, with an app breakdown ring, hourly and weekly charts and a sortable app list.
 * Numbers come from WellbeingStats; this class only loads events and draws.
 */
public class WellbeingActivity extends Activity {

    private static final int DAYS = 7;
    private static final int TOP_SEGMENTS = 5;
    private static final int LIST_PREVIEW = 8;
    // Material 3 motion curves.
    private static final TimeInterpolator EMPHASIZED = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    private static final TimeInterpolator EMPHASIZED_ACCEL = new PathInterpolator(0.3f, 0f, 0.8f, 0.15f);
    private static final TimeInterpolator STANDARD = new PathInterpolator(0.2f, 0f, 0f, 1f);

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> labels = new HashMap<>();
    private final Map<String, Drawable> icons = new HashMap<>();
    private final Map<String, AppRow> rows = new HashMap<>();

    private WellbeingStats.Day[] days;
    private int selected = DAYS - 1;
    private boolean sortByOpens;
    private boolean showAll;
    private String expandedPkg;
    private boolean firstBind = true;
    private int loadSeq;

    private int cBg, cCard, cText, cText2, cText3, cAccent, cOnAccent, cTrack, cTonal, cRipple, cOther;
    private int[] palette;

    public static final String EXTRA_TAB = "tab";
    private static final int TAB_USAGE = 0, TAB_INFO = 1, TAB_WATER = 2; // values of EXTRA_TAB; Water sits in the middle
    private int tab;
    private int infoSeq;
    private final Set<String> openSections = new HashSet<>(); // App info cards the user expanded
    private ScrollView scroll;
    private TextView titleView, tabUsage, tabWater, tabInfo;
    private LinearLayout usagePane, waterPane, infoPane;
    private TextView subtitle;
    private LinearLayout chipRow;
    private final TextView[][] chips = new TextView[DAYS][2];
    private final LinearLayout[] chipBoxes = new LinearLayout[DAYS];
    private View permissionCard;
    private LinearLayout dashboard;
    private RingView ring;
    private LinearLayout legend;
    private TextView averageValue, averageSub;
    private TextView unlocksValue, opensValue, longestValue;
    private long shownAverage, shownUnlocks, shownOpens, shownLongest;
    private HabitRow nightRow, quickRow, perUnlockRow, firstUseRow;
    private TextView changeText;
    private BarsView hourly, weekly;
    private TextView hourlySub, weeklySub;
    private LinearLayout list;
    private TextView sortTime, sortOpens, showAllBtn, emptyList;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Restart-skipped notices need this on Android 13+; asked here, where the restart log lives.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        resolveColors();
        getWindow().setStatusBarColor(cBg);
        getWindow().setNavigationBarColor(cBg);
        if (!isNight()) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        setContentView(buildUi());
        enterAnimation();
        selectTab(getIntent().getIntExtra(EXTRA_TAB, TAB_USAGE));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        selectTab(intent.getIntExtra(EXTRA_TAB, 0)); // opened again from search while still in the background
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
        if (tab == TAB_INFO) loadInfo();
        if (tab == TAB_WATER) bindWater();
    }

    private boolean isNight() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private void resolveColors() {
        cBg = getColor(R.color.sp_bg);
        cCard = getColor(R.color.wb_card);
        cText = getColor(R.color.sp_text);
        cText2 = getColor(R.color.sp_text_secondary);
        cText3 = getColor(R.color.sp_text_tertiary);
        cAccent = getColor(R.color.sp_accent);
        cOnAccent = getColor(R.color.wb_on_accent);
        cTrack = getColor(R.color.wb_track);
        cTonal = getColor(R.color.wb_tonal);
        cRipple = getColor(R.color.sp_fg_22);
        cOther = getColor(R.color.wb_other);
        palette = new int[]{getColor(R.color.wb_c1), getColor(R.color.wb_c2), getColor(R.color.wb_c3),
                getColor(R.color.wb_c4), getColor(R.color.wb_c5)};
    }

    // ---------------------------------------------------------------- data

    private void load() {
        if (!UsageHistory.hasAccess(this)) {
            permissionCard.setVisibility(View.VISIBLE);
            dashboard.setVisibility(View.GONE);
            chipRow.setVisibility(View.GONE);
            return;
        }
        permissionCard.setVisibility(View.GONE);
        dashboard.setVisibility(View.VISIBLE);
        chipRow.setVisibility(View.VISIBLE);
        final int seq = ++loadSeq;
        final Context app = getApplicationContext();
        SearchIndex.IO.execute(() -> {
            WellbeingStats.Day[] d;
            try {
                d = loadDays(app);
            } catch (Throwable t) {
                DebugLog.e("wellbeing", "load failed", t);
                return;
            }
            Map<String, String> l = new HashMap<>();
            Map<String, Drawable> ic = new HashMap<>();
            PackageManager pm = app.getPackageManager();
            for (WellbeingStats.Day day : d) {
                for (String pkg : day.apps.keySet()) {
                    if (l.containsKey(pkg) || labels.containsKey(pkg)) continue;
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        l.put(pkg, pm.getApplicationLabel(ai).toString());
                        ic.put(pkg, pm.getApplicationIcon(ai));
                    } catch (Exception e) {
                        l.put(pkg, pkg); // uninstalled since
                    }
                }
            }
            main.post(() -> {
                if (seq != loadSeq || isFinishing()) return;
                labels.putAll(l);
                icons.putAll(ic);
                days = d;
                bind(0);
            });
        });
    }

    /** The last 7 days (today last) from the system's usage events. */
    private static WellbeingStats.Day[] loadDays(Context ctx) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        long[] starts = new long[DAYS + 1];
        for (int i = 0; i <= DAYS; i++) {
            starts[i] = today.minusDays(DAYS - 1 - i).atStartOfDay(zone).toInstant().toEpochMilli();
        }
        long now = System.currentTimeMillis();
        Set<String> skip = new HashSet<>();
        skip.add(ctx.getPackageName());
        skip.add("com.android.systemui");
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        for (ResolveInfo ri : ctx.getPackageManager().queryIntentActivities(home, 0)) {
            skip.add(ri.activityInfo.packageName); // the home screen is not an app the user picks
        }
        List<WellbeingStats.Event> events = new ArrayList<>();
        UsageStatsManager usm = ctx.getSystemService(UsageStatsManager.class);
        if (usm != null) {
            // Start early so an app already open at the first midnight still counts.
            UsageEvents ue = usm.queryEvents(starts[0] - WellbeingStats.MAX_SESSION_MS, now);
            UsageEvents.Event e = new UsageEvents.Event();
            while (ue != null && ue.hasNextEvent()) {
                ue.getNextEvent(e);
                int type;
                switch (e.getEventType()) {
                    case UsageEvents.Event.MOVE_TO_FOREGROUND: type = WellbeingStats.FG; break;  // ACTIVITY_RESUMED
                    case UsageEvents.Event.MOVE_TO_BACKGROUND: type = WellbeingStats.BG; break;  // ACTIVITY_PAUSED
                    case 16: type = WellbeingStats.SCREEN_OFF; break;                            // SCREEN_NON_INTERACTIVE
                    case 18: type = WellbeingStats.UNLOCK; break;                                // KEYGUARD_HIDDEN
                    default: continue;
                }
                events.add(new WellbeingStats.Event(type, e.getTimeStamp(), e.getPackageName()));
            }
        }
        return WellbeingStats.compute(events, starts, now, skip, zone);
    }

    // ---------------------------------------------------------------- binding

    /** dir: 0 first load / refresh, -1 moved to an earlier day, +1 to a later one. */
    private void bind(int dir) {
        if (days == null) return;
        if (dir == 0 || firstBind) {
            bindNow(!firstBind);
            firstBind = false;
            return;
        }
        // Shared-axis X: old content slides out, new content slides in from the other side.
        float shift = dp(28) * dir;
        dashboard.animate().cancel();
        dashboard.animate().alpha(0f).translationX(-shift).setDuration(110).setInterpolator(EMPHASIZED_ACCEL)
                .withEndAction(() -> {
                    bindNow(true);
                    dashboard.setTranslationX(shift);
                    dashboard.animate().alpha(1f).translationX(0f).setDuration(320).setInterpolator(EMPHASIZED).start();
                }).start();
    }

    private void bindNow(boolean morph) {
        WellbeingStats.Day day = days[selected];
        if (tab == TAB_USAGE) subtitle.setText(dayTitle(selected));
        updateChips();

        // Ring: top apps by time, the rest as "Other".
        List<WellbeingStats.App> byTime = day.byTime();
        int seg = Math.min(TOP_SEGMENTS, byTime.size());
        float[] fr = new float[TOP_SEGMENTS + 1];
        int[] cols = new int[TOP_SEGMENTS + 1];
        long rest = day.totalMs;
        for (int i = 0; i < TOP_SEGMENTS; i++) {
            cols[i] = palette[i];
            if (i < seg && day.totalMs > 0) {
                fr[i] = byTime.get(i).ms / (float) day.totalMs;
                rest -= byTime.get(i).ms;
            }
        }
        cols[TOP_SEGMENTS] = cOther;
        fr[TOP_SEGMENTS] = day.totalMs > 0 ? Math.max(0, rest) / (float) day.totalMs : 0;
        ring.setCenter(WellbeingStats.formatDuration(day.totalMs), "Screen time", comparison(day));
        ring.setData(fr, cols, true);
        ring.setContentDescription("Screen time " + WellbeingStats.formatDuration(day.totalMs));

        legend.removeAllViews();
        for (int i = 0; i < seg; i++) legend.addView(legendRow(palette[i], label(byTime.get(i).pkg), byTime.get(i).ms));
        if (rest > 0 && byTime.size() > seg) legend.addView(legendRow(cOther, "Other apps", rest));
        if (seg == 0) {
            TextView t = text(14, cText3, false);
            t.setText(selected == DAYS - 1 ? "No app use yet today" : "No app use recorded");
            t.setGravity(Gravity.CENTER);
            legend.addView(t);
        }

        int fullDays = WellbeingStats.fullDaysUsed(days);
        long avg = WellbeingStats.averageMs(days);
        if (fullDays > 0) countUp(averageValue, shownAverage, avg, true);
        else averageValue.setText("–");
        averageSub.setText(fullDays == 0 ? "Ready after one full day"
                : fullDays == 1 ? "From 1 full day" : "Per day, over " + fullDays + " full days");
        shownAverage = avg;
        countUp(unlocksValue, shownUnlocks, day.unlocks, false);
        countUp(opensValue, shownOpens, day.opens, false);
        countUp(longestValue, shownLongest, day.longestMs, true);
        shownUnlocks = day.unlocks;
        shownOpens = day.opens;
        shownLongest = day.longestMs;
        bindHabits();

        float[] hv = new float[24];
        for (int h = 0; h < 24; h++) hv[h] = day.hourly[h];
        hourly.setValues(hv, true);
        int peak = day.peakHour();
        hourlySub.setText(peak < 0 ? "No activity" : "Most active around " + hourLabel(peak, true));

        float[] wv = new float[DAYS];
        for (int i = 0; i < DAYS; i++) wv[i] = days[i].totalMs;
        weekly.setSelected(selected);
        weekly.setAverage(avg, fullDays > 0 ? "avg" : null);
        weekly.setValues(wv, true);
        weeklySub.setText(fullDays > 0 ? "Daily average " + WellbeingStats.formatDuration(avg) : "No full day yet");

        bindList(morph);
    }

    private String comparison(WellbeingStats.Day day) {
        long avg = WellbeingStats.averageMs(days);
        if (avg == 0 || day.totalMs == 0) return "";
        int pct = Math.round((day.totalMs - avg) * 100f / avg);
        if (Math.abs(pct) < 3) return "About your usual";
        return Math.abs(pct) + (pct > 0 ? "% above" : "% below") + " your average";
    }

    private void bindHabits() {
        nightRow.bind("11 PM to 5 AM", d -> d.nightMs, WellbeingStats::formatDuration);
        quickRow.bind("Apps left within 1 min", d -> d.quickChecks, String::valueOf);
        perUnlockRow.bind("Screen time ÷ unlocks", WellbeingStats.Day::perUnlockMs, WellbeingStats::formatDuration);
        firstUseRow.bind("After 5 AM", d -> d.firstUseMs, this::clockTime);
        WellbeingStats.Change c = WellbeingStats.biggestIncrease(days, selected);
        changeText.setText(c == null ? "No app is well above its usual time"
                : label(c.pkg) + ": " + WellbeingStats.formatDuration(c.extraMs) + " more than usual");
    }

    /** Time since midnight in the phone's 12 or 24 hour style. */
    private String clockTime(long sinceMidnight) {
        LocalTime t = LocalTime.ofSecondOfDay(Math.min(86_399, sinceMidnight / 1000));
        return t.format(DateTimeFormatter.ofPattern(
                android.text.format.DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm a", Locale.getDefault()));
    }

    private void bindList(boolean animate) {
        WellbeingStats.Day day = days[selected];
        List<WellbeingStats.App> apps = sortByOpens ? day.byOpens() : day.byTime();
        if (animate) TransitionManager.beginDelayedTransition(list, transition());
        list.removeAllViews();
        long maxMs = 1;
        int maxOpens = 1;
        for (WellbeingStats.App a : apps) {
            maxMs = Math.max(maxMs, a.ms);
            maxOpens = Math.max(maxOpens, a.opens);
        }
        int shown = showAll ? apps.size() : Math.min(LIST_PREVIEW, apps.size());
        for (int i = 0; i < shown; i++) {
            WellbeingStats.App a = apps.get(i);
            AppRow r = rows.get(a.pkg);
            if (r == null) rows.put(a.pkg, r = new AppRow(a.pkg));
            r.bind(a, sortByOpens ? a.opens / (float) maxOpens : a.ms / (float) maxMs, i < TOP_SEGMENTS && !sortByOpens
                    ? palette[i] : cAccent);
            list.addView(r.root);
        }
        emptyList.setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
        if (apps.size() > LIST_PREVIEW) {
            showAllBtn.setVisibility(View.VISIBLE);
            showAllBtn.setText(showAll ? "Show less" : "Show all " + apps.size() + " apps");
        } else {
            showAllBtn.setVisibility(View.GONE);
        }
    }

    private void selectDay(int i) {
        if (i == selected || days == null) return;
        int dir = i > selected ? 1 : -1;
        selected = i;
        expandedPkg = null;
        bind(dir);
    }

    private void updateChips() {
        for (int i = 0; i < DAYS; i++) {
            boolean sel = i == selected;
            LinearLayout box = chipBoxes[i];
            GradientDrawable bg = (GradientDrawable) ((RippleDrawable) box.getBackground()).getDrawable(0);
            Object prev = box.getTag();
            int from = prev instanceof Integer ? (Integer) prev : (sel ? cAccent : cCard);
            int to = sel ? cAccent : cCard;
            box.setTag(to);
            animateColor(from, to, bg::setColor);
            chips[i][0].setTextColor(sel ? cOnAccent : cText3);
            chips[i][1].setTextColor(sel ? cOnAccent : cText);
            box.animate().scaleX(sel ? 1f : 0.94f).scaleY(sel ? 1f : 0.94f).setDuration(260).setInterpolator(EMPHASIZED).start();
        }
    }

    // ---------------------------------------------------------------- UI construction

    private View buildUi() {
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(cBg);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(8), dp(16), dp(28));
        scroll.addView(col, new ScrollView.LayoutParams(-1, -2));

        // Top app bar.
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = new ImageView(this);
        back.setImageResource(R.drawable.ic_arrow_back);
        back.setImageTintList(ColorStateList.valueOf(cText));
        back.setPadding(dp(10), dp(10), dp(10), dp(10));
        back.setBackground(ripple(0, 999, true));
        back.setContentDescription("Back");
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        col.addView(bar);

        titleView = text(30, cText, true);
        titleView.setText("Digital Wellbeing");
        titleView.setPadding(dp(4), dp(10), 0, 0);
        col.addView(titleView);
        subtitle = text(15, cText2, false);
        subtitle.setPadding(dp(4), dp(2), 0, dp(14));
        col.addView(subtitle);
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(-1, -2);
        tabsLp.bottomMargin = dp(14);
        col.addView(buildTabs(), tabsLp);

        usagePane = new LinearLayout(this);
        usagePane.setOrientation(LinearLayout.VERTICAL);
        col.addView(usagePane, new LinearLayout.LayoutParams(-1, -2));
        waterPane = new LinearLayout(this);
        waterPane.setOrientation(LinearLayout.VERTICAL);
        waterPane.setVisibility(View.GONE);
        col.addView(waterPane, new LinearLayout.LayoutParams(-1, -2));
        infoPane = new LinearLayout(this);
        infoPane.setOrientation(LinearLayout.VERTICAL);
        infoPane.setVisibility(View.GONE);
        col.addView(infoPane, new LinearLayout.LayoutParams(-1, -2));

        // Day selector.
        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        LocalDate today = LocalDate.now();
        DateTimeFormatter wd = DateTimeFormatter.ofPattern("EEE", Locale.getDefault());
        for (int i = 0; i < DAYS; i++) {
            LocalDate d = today.minusDays(DAYS - 1 - i);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.setPadding(dp(2), dp(10), dp(2), dp(10));
            box.setBackground(ripple(cCard, 18, false));
            TextView w = text(12, cText3, false);
            w.setText(d.format(wd));
            TextView n = text(17, cText, true);
            n.setText(String.valueOf(d.getDayOfMonth()));
            // Full-width children in a vertical box: the text itself must be centered, or it hugs the left edge.
            w.setGravity(Gravity.CENTER_HORIZONTAL);
            n.setGravity(Gravity.CENTER_HORIZONTAL);
            w.setSingleLine(true);
            box.addView(w);
            box.addView(n);
            chips[i][0] = w;
            chips[i][1] = n;
            chipBoxes[i] = box;
            final int idx = i;
            box.setOnClickListener(v -> selectDay(idx));
            box.setContentDescription(d.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(i == 0 ? 0 : dp(3), 0, i == DAYS - 1 ? 0 : dp(3), 0);
            chipRow.addView(box, lp);
        }
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-1, -2);
        chipLp.bottomMargin = dp(14);
        usagePane.addView(chipRow, chipLp);

        permissionCard = buildPermissionCard();
        usagePane.addView(permissionCard);

        dashboard = new LinearLayout(this);
        dashboard.setOrientation(LinearLayout.VERTICAL);
        usagePane.addView(dashboard, new LinearLayout.LayoutParams(-1, -2));

        // Hero: app breakdown ring.
        LinearLayout hero = card();
        ring = new RingView(this);
        hero.addView(ring, new LinearLayout.LayoutParams(-1, dp(236)));
        legend = new LinearLayout(this);
        legend.setOrientation(LinearLayout.VERTICAL);
        legend.setPadding(0, dp(10), 0, 0);
        hero.addView(legend);
        dashboard.addView(hero, cardLp());

        dashboard.addView(buildAverageCard(), cardLp());

        // Stat tiles.
        LinearLayout tiles = new LinearLayout(this);
        unlocksValue = new TextView(this);
        opensValue = new TextView(this);
        longestValue = new TextView(this);
        tiles.addView(tile(R.drawable.ic_lock_open, "Unlocks", unlocksValue), tileLp(0));
        tiles.addView(tile(R.drawable.ic_launch, "App opens", opensValue), tileLp(1));
        tiles.addView(tile(R.drawable.ic_timer, "Longest session", longestValue), tileLp(2));
        dashboard.addView(tiles, cardLp());

        // Habits: each stat for the selected day against the usual, with the 7-day pattern.
        LinearLayout habits = card();
        habits.addView(cardTitle("Your habits"));
        nightRow = new HabitRow(habits, "Night use", true);
        quickRow = new HabitRow(habits, "Quick checks", true);
        perUnlockRow = new HabitRow(habits, "Time per unlock", true);
        firstUseRow = new HabitRow(habits, "First use", false); // a clock time has no meaningful bar height
        changeText = text(14, cText, true);
        changeText.setPadding(0, dp(16), 0, 0);
        habits.addView(changeText);
        dashboard.addView(habits, cardLp());

        // Hourly chart.
        LinearLayout hourCard = card();
        hourCard.addView(cardTitle("Hourly activity"));
        hourlySub = text(13, cText2, false);
        hourCard.addView(hourlySub);
        hourly = new BarsView(this);
        String[] hl = new String[24];
        for (int h = 0; h < 24; h += 6) hl[h] = hourLabel(h, false);
        hourly.labels = hl;
        hourly.tip = h -> hourLabel(h, true) + "  " + WellbeingStats.formatDuration((long) hourly.target(h));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, dp(150));
        hlp.topMargin = dp(12);
        hourCard.addView(hourly, hlp);
        dashboard.addView(hourCard, cardLp());

        // Weekly chart.
        LinearLayout weekCard = card();
        weekCard.addView(cardTitle("This week"));
        weeklySub = text(13, cText2, false);
        weekCard.addView(weeklySub);
        weekly = new BarsView(this);
        String[] wl = new String[DAYS];
        DateTimeFormatter one = DateTimeFormatter.ofPattern("EEEEE", Locale.getDefault());
        for (int i = 0; i < DAYS; i++) wl[i] = today.minusDays(DAYS - 1 - i).format(one);
        weekly.labels = wl;
        weekly.tapSelects = true;
        weekly.tip = i -> WellbeingStats.formatDuration((long) weekly.target(i));
        weekly.listener = this::selectDay;
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, dp(170));
        wlp.topMargin = dp(12);
        weekCard.addView(weekly, wlp);
        dashboard.addView(weekCard, cardLp());

        // App list.
        LinearLayout appsCard = card();
        appsCard.setPadding(dp(8), dp(18), dp(8), dp(10));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(12), 0, dp(8), dp(8));
        TextView appsTitle = cardTitle("Apps");
        head.addView(appsTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(buildSortToggle());
        appsCard.addView(head);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        appsCard.addView(list);
        emptyList = text(14, cText3, false);
        emptyList.setText("No app use recorded");
        emptyList.setGravity(Gravity.CENTER);
        emptyList.setPadding(0, dp(18), 0, dp(18));
        emptyList.setVisibility(View.GONE);
        appsCard.addView(emptyList);
        showAllBtn = text(14, cAccent, true);
        showAllBtn.setGravity(Gravity.CENTER);
        showAllBtn.setPadding(0, dp(14), 0, dp(14));
        showAllBtn.setBackground(ripple(0, 16, true));
        showAllBtn.setOnClickListener(v -> {
            showAll = !showAll;
            bindList(true);
        });
        appsCard.addView(showAllBtn);
        dashboard.addView(appsCard, cardLp());

        return scroll;
    }

    private View buildPermissionCard() {
        LinearLayout c = card();
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(24), dp(28), dp(24), dp(24));
        FrameLayout badge = new FrameLayout(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(cTonal);
        badge.setBackground(circle);
        ImageView lock = new ImageView(this);
        lock.setImageResource(R.drawable.ic_lock);
        lock.setImageTintList(ColorStateList.valueOf(cAccent));
        badge.addView(lock, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
        c.addView(badge, new LinearLayout.LayoutParams(dp(64), dp(64)));
        TextView t = text(20, cText, true);
        t.setText("Usage access needed");
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(16), 0, dp(6));
        c.addView(t);
        TextView b = text(14, cText2, false);
        b.setText("Allow Spotlight to read app usage to see screen time, unlocks and app opens. The data stays on this phone.");
        b.setGravity(Gravity.CENTER);
        b.setLineSpacing(0, 1.15f);
        c.addView(b);
        TextView btn = text(15, cOnAccent, true);
        btn.setText("Grant access");
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(28), dp(13), dp(28), dp(13));
        btn.setBackground(ripple(cAccent, 999, false));
        btn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Exception ignored) {
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(20);
        c.addView(btn, lp);
        c.setVisibility(View.GONE);
        LinearLayout.LayoutParams clp = cardLp();
        c.setLayoutParams(clp);
        return c;
    }

    private View buildSortToggle() {
        LinearLayout seg = new LinearLayout(this);
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cTrack);
        bg.setCornerRadius(dp(18));
        seg.setBackground(bg);
        sortTime = text(13, cText, true);
        sortOpens = text(13, cText2, true);
        sortTime.setText("Time");
        sortOpens.setText("Opens");
        for (TextView t : new TextView[]{sortTime, sortOpens}) {
            t.setPadding(dp(14), dp(6), dp(14), dp(6));
            t.setGravity(Gravity.CENTER);
            seg.addView(t);
        }
        sortTime.setOnClickListener(v -> setSort(false));
        sortOpens.setOnClickListener(v -> setSort(true));
        styleSort();
        return seg;
    }

    private void setSort(boolean opens) {
        if (sortByOpens == opens) return;
        sortByOpens = opens;
        styleSort();
        if (days != null) bindList(true);
    }

    private void styleSort() {
        TextView on = sortByOpens ? sortOpens : sortTime;
        TextView off = sortByOpens ? sortTime : sortOpens;
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(cCard);
        pill.setCornerRadius(dp(15));
        on.setBackground(pill);
        on.setTextColor(cText);
        off.setBackground(null);
        off.setTextColor(cText2);
    }

    // ---------------------------------------------------------------- App info tab

    private View buildTabs() {
        LinearLayout seg = new LinearLayout(this);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cTrack);
        bg.setCornerRadius(dp(22));
        seg.setBackground(bg);
        tabUsage = text(14, cText, true);
        tabWater = text(14, cText2, true);
        tabInfo = text(14, cText2, true);
        tabUsage.setText("Usage");
        tabWater.setText("Water");
        tabInfo.setText("App info");
        TextView[] all = {tabUsage, tabWater, tabInfo};
        int[] ids = {TAB_USAGE, TAB_WATER, TAB_INFO};
        for (int i = 0; i < all.length; i++) {
            final int id = ids[i];
            all[i].setGravity(Gravity.CENTER);
            all[i].setPadding(0, dp(9), 0, dp(9));
            all[i].setOnClickListener(v -> selectTab(id));
            seg.addView(all[i], new LinearLayout.LayoutParams(0, -2, 1f));
        }
        styleTabs();
        return seg;
    }

    private void styleTabs() {
        TextView on = tab == TAB_USAGE ? tabUsage : tab == TAB_WATER ? tabWater : tabInfo;
        for (TextView off : new TextView[]{tabUsage, tabWater, tabInfo}) {
            off.setBackground(null);
            off.setTextColor(cText2);
        }
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(cCard);
        pill.setCornerRadius(dp(18));
        on.setBackground(pill);
        on.setTextColor(cText);
    }

    private void selectTab(int t) {
        if (t == tab) return;
        boolean toRight = t != TAB_USAGE && (t == TAB_INFO || tab == TAB_USAGE);
        View out = pane(tab), in = pane(t);
        tab = t;
        styleTabs();
        titleView.setText(t == TAB_USAGE ? "Digital Wellbeing" : t == TAB_WATER ? "Water" : "App info");
        subtitle.setText(t == TAB_INFO ? "Version, prediction model, health and logs"
                : dayTitle(t == TAB_USAGE ? selected : DAYS - 1));
        out.animate().cancel();
        in.animate().cancel();
        out.setVisibility(View.GONE);
        in.setVisibility(View.VISIBLE);
        in.setAlpha(0f);
        in.setTranslationX(dp(toRight ? 28 : -28));
        in.animate().alpha(1f).translationX(0f).setDuration(340).setInterpolator(EMPHASIZED).start();
        scroll.smoothScrollTo(0, 0);
        if (t == TAB_INFO) loadInfo();
        if (t == TAB_WATER) bindWater();
    }

    private View pane(int t) {
        return t == TAB_USAGE ? usagePane : t == TAB_WATER ? waterPane : infoPane;
    }

    // ---------------------------------------------------------------- Water tab

    private static final int[] GOALS = {1500, 2000, 2500, 3000, 3500, 4000};

    /** Changes the saved log and shows the result. */
    private void editWater(java.util.function.Consumer<WaterLog> change) {
        WaterLog w = WaterGate.load(this);
        change.accept(w);
        WaterGate.save(this, w);
        bindWater();
    }

    private void bindWater() {
        WaterLog w = WaterGate.load(this);
        int water = palette[1];
        long today = LocalDate.now().toEpochDay();
        waterPane.removeAllViews();

        LinearLayout hero = card();
        RingView progress = new RingView(this);
        int ml = w.ml(today);
        progress.setCenter(WaterLog.amount(ml), "of " + WaterLog.amount(w.goalMl), "");
        progress.setData(new float[]{Math.min(1f, ml / (float) w.goalMl)}, new int[]{water}, false);
        progress.setContentDescription(WaterLog.amount(ml) + " of " + WaterLog.amount(w.goalMl) + " today");
        hero.addView(progress, new LinearLayout.LayoutParams(-1, dp(216)));
        LinearLayout actions = new LinearLayout(this);
        TextView drank = button("I drank", v -> editWater(l -> l.drink(System.currentTimeMillis(), LocalDate.now().toEpochDay())));
        drank.setTextColor(cOnAccent);
        drank.setBackground(ripple(water, 22, false));
        TextView refilled = button("I refilled it", v -> editWater(WaterLog::refill));
        refilled.setTextColor(cText);
        refilled.setBackground(ripple(cTrack, 22, false));
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1f), right = new LinearLayout.LayoutParams(0, -2, 1f);
        left.topMargin = right.topMargin = dp(14);
        left.rightMargin = dp(10);
        actions.addView(drank, left);
        actions.addView(refilled, right);
        hero.addView(actions);
        hero.addView(button("Daily goal: " + WaterLog.amount(w.goalMl), v -> pickGoal(w.goalMl)));
        waterPane.addView(hero, cardLp());

        LinearLayout bottle = card();
        bottle.addView(cardTitle(w.needsRefill() ? "Time to refill the bottle" : "About " + WaterLog.amount(w.leftMl()) + " left in the bottle"));
        LineBar level = new LineBar(this);
        level.setColor(water);
        level.setFraction(Math.min(1f, w.leftMl() / (float) w.bottleMl()));
        LinearLayout.LayoutParams levelLp = new LinearLayout.LayoutParams(-1, dp(8));
        levelLp.topMargin = dp(14);
        bottle.addView(level, levelLp);
        int more = w.drinksLeft(), learnedFrom = w.bottlesLearned();
        bottle.addView(small((more == 0 ? "" : more == 1 ? "Refill after 1 more drink. " : "Refill after " + more + " more drinks. ")
                + "You drink about " + WaterLog.amount(w.drinkMl()) + " at a time"
                + (learnedFrom == 0 ? ". That is a first guess, until you have emptied one bottle from full."
                : ", learnt from your last " + (learnedFrom == 1 ? "bottle." : learnedFrom + " bottles."))));
        bottle.addView(button("Bottle size: " + WaterLog.amount(w.bottleMl()), v -> askBottle(WaterLog::setBottle)));
        waterPane.addView(bottle, cardLp());

        waterPane.addView(reminderCard(w), cardLp());

        LinearLayout week = card();
        week.addView(cardTitle("This week"));
        week.addView(small("The dashed line is your goal. Tap a day for its amount."));
        BarsView bars = new BarsView(this);
        bars.barColor = water;
        bars.labels = new String[DAYS];
        float[] amounts = new float[DAYS];
        for (int i = 0; i < DAYS; i++) {
            LocalDate d = LocalDate.now().minusDays(DAYS - 1 - i);
            bars.labels[i] = d.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault()));
            amounts[i] = w.ml(d.toEpochDay());
        }
        bars.tip = i -> WaterLog.amount((int) amounts[i]);
        bars.setSelected(DAYS - 1);
        bars.setAverage(w.goalMl, "");
        bars.setValues(amounts, false);
        bars.setContentDescription("Water per day for the last 7 days");
        week.addView(bars, new LinearLayout.LayoutParams(-1, dp(170)));
        waterPane.addView(week, cardLp());

        LinearLayout learned = card();
        learned.addView(cardTitle("When you are near your bottle"));
        int answers = w.answers();
        learned.addView(small(answers == 0 ? "Every hour starts at 50% and learns from your answers to the reminder."
                : "Chance for each hour, learnt from " + answers + (answers == 1 ? " answer. " : " answers. ")
                + "Reminders favour hours at the dashed line, " + WaterLog.REMIND_PERCENT + "%, or above."));
        BarsView hours = new BarsView(this);
        int n = WaterLog.END_HOUR - WaterLog.FIRST_HOUR;
        hours.barColor = water;
        hours.full = 100;
        hours.labels = new String[n];
        float[] chance = new float[n];
        for (int i = 0; i < n; i++) {
            chance[i] = w.nearPercent(WaterLog.FIRST_HOUR + i);
            if (i % 4 == 0) hours.labels[i] = hourLabel(WaterLog.FIRST_HOUR + i, false);
        }
        hours.tip = i -> hourLabel(WaterLog.FIRST_HOUR + i, true) + "  " + Math.round(chance[i]) + "%";
        hours.setAverage(WaterLog.REMIND_PERCENT, "");
        hours.setValues(chance, false);
        hours.setContentDescription("Chance of being near the bottle for each hour");
        learned.addView(hours, new LinearLayout.LayoutParams(-1, dp(150)));
        int[] recent = w.recent();
        if (recent[1] > 0) learned.addView(table(new String[]{"Latest reminders", "Result"}, new float[]{0.6f, 0.4f},
                java.util.Collections.singletonList(new String[]{"Near the bottle", recent[0] + " of last " + recent[1]}), ""));
        waterPane.addView(learned, cardLp());

    }

    private View reminderCard(WaterLog w) {
        LinearLayout c = card();
        boolean service = SpotlightAccessibilityService.isEnabled(), calls = WaterGate.canSeeCalls(this);
        boolean works = w.enabled && service && calls;
        c.addView(cardTitle(works ? "Strict reminder is on" : w.enabled ? "Strict reminder can't run" : "Strict reminder is off"));
        c.addView(small("When a drink is due, the phone is blocked after you unlock it until you answer. Calls, ringing alarms "
                + "and the emergency dialer still work. It asks from " + hourLabel(WaterLog.FIRST_HOUR, true) + " to "
                + hourLabel(WaterLog.END_HOUR, true) + "."));
        if (!service) {
            c.addView(button("Turn on Spotlight accessibility", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        } else if (!calls) {
            c.addView(button("Allow phone access, so calls come through", v -> {
                if (askedPhone && !shouldShowRequestPermissionRationale(android.Manifest.permission.READ_PHONE_STATE)) {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName())));
                    return;
                }
                askedPhone = true;
                requestPermissions(new String[]{android.Manifest.permission.READ_PHONE_STATE}, 2); // onResume follows the answer
            }));
        } else if (!w.enabled) {
            c.addView(button("Turn on", v -> {
                if (w.bottleKnown()) editWater(l -> l.enabled = true);
                else askBottle((l, ml) -> {
                    l.setBottle(ml);
                    l.enabled = true;
                });
            }));
        }
        if (w.enabled) c.addView(button("Turn off", v -> editWater(l -> l.enabled = false)));
        return c;
    }

    private boolean askedPhone; // a second refusal makes Android stop showing the question

    private void pickGoal(int now) {
        String[] names = new String[GOALS.length];
        int at = -1;
        for (int i = 0; i < GOALS.length; i++) {
            names[i] = WaterLog.amount(GOALS[i]);
            if (GOALS[i] == now) at = i;
        }
        new android.app.AlertDialog.Builder(this).setTitle("Daily goal")
                .setSingleChoiceItems(names, at, (d, i) -> {
                    editWater(l -> l.goalMl = GOALS[i]);
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void askBottle(java.util.function.ObjIntConsumer<WaterLog> set) {
        android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setHint("For example 1000");
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(22), dp(4), dp(22), 0);
        box.addView(in);
        new android.app.AlertDialog.Builder(this).setTitle("How much does your bottle hold, in ml?")
                .setMessage("It is printed on most bottles. 1 litre is 1000 ml.")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, which) -> {
                    int ml;
                    try {
                        ml = Integer.parseInt(in.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        ml = 0;
                    }
                    if (ml < WaterLog.MIN_BOTTLE_ML || ml > WaterLog.MAX_BOTTLE_ML) {
                        Toast.makeText(this, "Enter " + WaterLog.MIN_BOTTLE_ML + " to " + WaterLog.MAX_BOTTLE_ML + " ml",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    int size = ml;
                    editWater(l -> set.accept(l, size));
                }).show();
    }

    /** Everything the App info tab shows, read off the main thread. */
    private static final class Info {
        String apps, contacts, files, version, updated = "";
        final List<String[]> index = new ArrayList<>();
        final List<String[]> health = new ArrayList<>();
        final List<String[]> update = new ArrayList<>();
        String newRelease; // null when up to date
        boolean autoUpdate, canInstall;
        final List<String[]> access = new ArrayList<>();
        final List<String[]> accuracy = new ArrayList<>();
        final List<String[]> learned = new ArrayList<>();
        int measured;
        final float[] daily = new float[PredictionScore.KEEP_DAYS]; // hit rate in %, oldest day first; -1 = none
        final int[] dailyOpenings = new int[PredictionScore.KEEP_DAYS];
        LearningCurve curve;
        boolean curveDue, usageAccess;
        boolean predicted; // suggested holds the model's ranking, not just this hour's usual apps
        final List<String[]> suggested = new ArrayList<>();
        List<String> restarts, changes, optimizer, diag;
    }

    private void loadInfo() {
        final int seq = ++infoSeq;
        final Context app = getApplicationContext();
        SearchIndex.IO.execute(() -> {
            final Info in;
            try {
                in = gatherInfo(app);
            } catch (Throwable t) {
                DebugLog.e("appinfo", "load failed", t);
                return;
            }
            main.post(() -> {
                if (seq != infoSeq || isFinishing()) return;
                bindInfo(in, infoPane.getChildCount() == 0);
                if (in.curveDue) SwitchSuggestions.refreshCurve(app, () -> main.post(() -> {
                    if (!isFinishing() && !isDestroyed() && tab == TAB_INFO) loadInfo();
                }));
            });
        });
    }

    private static Info gatherInfo(Context ctx) {
        Info in = new Info();
        IndexSnapshot s = SearchIndex.snap();
        in.apps = s.apps == null ? "-" : String.valueOf(s.apps.size());
        in.contacts = s.contacts == null ? "-" : String.valueOf(s.contacts.size());
        in.files = s.files != null ? String.valueOf(s.files.size())
                : String.valueOf(IndexDatabase.get(ctx).count(IndexDatabase.TYPE_FILE));
        for (String line : IndexSync.status(ctx).split("\n")) {
            if (line.trim().isEmpty()) continue;
            int c = line.indexOf(':');
            if (c <= 0 || c >= 24) { // "active true, enabled pref true, off after crash false, file access true"
                String status = line.contains("active true") ? "On" : line.contains("off after crash true")
                        ? "Off (turned off after a crash)" : "Off";
                in.index.add(new String[]{"Status", status + (line.contains("file access true") ? "" : ", no file access")});
                continue;
            }
            String key = line.substring(0, c);
            key = key.equals("memory") ? "Loaded now" : key.equals("db") ? "Database"
                    : key.equals("last hydrate") ? "Loaded from disk" : capitalize(key);
            in.index.add(new String[]{key, readableTimes(line.substring(c + 1).trim())});
        }
        in.index.add(new String[]{"Settings, actions", (s.settings == null ? 0 : s.settings.size()) + " settings, "
                + (s.actions == null ? 0 : s.actions.size()) + " actions"});

        PackageManager pm = ctx.getPackageManager();
        try {
            android.content.pm.PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(), 0);
            in.version = "Version " + pi.versionName + " (build " + pi.versionCode + ")";
            in.updated = "Installed " + new java.text.SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
                    .format(new java.util.Date(pi.lastUpdateTime));
        } catch (Exception e) {
            in.version = "Version unknown";
        }
        in.newRelease = AppUpdater.available(ctx);
        in.autoUpdate = AppUpdater.isAuto(ctx);
        in.canInstall = AppUpdater.canInstall(ctx);
        long checked = AppUpdater.checkedAt(ctx);
        in.update.add(new String[]{"Status", AppUpdater.status(ctx)});
        in.update.add(new String[]{"Last checked", checked == 0 ? "Never" : AppHealth.ago(checked) + " ago"});
        in.update.add(new String[]{"Automatic updates", !in.autoUpdate ? "Off"
                : in.canInstall ? "On, once a day while idle" : "On, but installing isn't allowed yet"});
        long last = AppHealth.lastRestartAt(ctx);
        long[] mem = AppHealth.phoneMemory(ctx);
        String listeners = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
        long now = System.currentTimeMillis();
        in.health.add(new String[]{"Phone memory free", mem[0] + " of " + mem[1] + " MB"});
        in.health.add(new String[]{"Phone running for", AppHealth.ago(now - AppHealth.phoneUptimeMs())});
        in.health.add(new String[]{"Auto restart when", "free memory < " + AppHealth.FREE_MEM_MIN_PCT + "% or up "
                + AppHealth.MAX_UPTIME_DAYS + " days, only while idle"});
        in.health.add(new String[]{"Last phone restart", last == 0 ? "Never" : AppHealth.ago(last) + " ago"});
        in.health.add(new String[]{"App memory", AppHealth.pssMb() + " MB"});
        in.health.add(new String[]{"App running for", AppHealth.ago(now - AppHealth.appUptimeMs())});
        in.access.add(new String[]{"Accessibility", SpotlightAccessibilityService.isEnabled() ? "On" : "Off"});
        in.access.add(new String[]{"Notification access",
                listeners != null && listeners.contains(ctx.getPackageName() + "/") ? "On" : "Off"});
        in.access.add(new String[]{"Usage access", UsageHistory.hasAccess(ctx) ? "On" : "Off"});
        in.access.add(new String[]{"Display over apps", Settings.canDrawOverlays(ctx) ? "On" : "Off"});

        long today = LocalDate.now().toEpochDay();
        SwitchSuggestions.Metrics model = SwitchSuggestions.metrics(ctx);
        for (PredictionScore.Place p : PredictionScore.Place.values()) {
            int[] t = PredictionScore.total(model.scores, today, p);
            in.measured = Math.max(in.measured, t[1]);
            in.accuracy.add(new String[]{p.label, t[1] == 0 ? "-" : Math.round(100f * t[0] / t[1]) + "%",
                    Math.round(p.tested) + "%", Math.round(p.before) + "%"});
        }
        for (int i = 0; i < in.daily.length; i++) {
            long day = today - in.daily.length + 1 + i;
            in.daily[i] = PredictionScore.average(model.scores, day);
            in.dailyOpenings[i] = PredictionScore.openings(model.scores, day);
        }
        in.curve = model.curve;
        in.curveDue = model.curveDue;
        in.usageAccess = UsageHistory.hasAccess(ctx);
        in.learned.add(new String[]{"App pairs learned", String.valueOf(model.pairs)});
        in.learned.add(new String[]{"Trained from history", model.trained ? "Yes" : "Not yet"});
        in.learned.add(new String[]{"Last prediction took", model.lastMs < 0 ? "-" : model.lastMs + " ms, in the background"});

        in.predicted = !model.next.isEmpty();
        java.util.Set<String> hidden = new java.util.HashSet<>(SwitchPredictor.HIDDEN); // as in the widget
        hidden.add(ctx.getPackageName());
        Map<String, Integer> next = in.predicted ? model.next : TimeOfDayUsage.scored(UsageHistory.load(ctx), today,
                java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), 10, hidden);
        for (Map.Entry<String, Integer> e : next.entrySet()) {
            if (in.suggested.size() == 10) break;
            String label = e.getKey();
            try {
                label = pm.getApplicationLabel(pm.getApplicationInfo(e.getKey(), 0)).toString();
            } catch (Exception ignored) {
            }
            in.suggested.add(new String[]{label, !in.predicted && e.getValue() == 0 ? "all-day pick" : String.valueOf(e.getValue())});
        }

        in.restarts = tail(DebugLog.readFile(AppHealth.LOG_FILE), 12);
        in.changes = tail(DebugLog.readFile(AppChanges.LOG_FILE), 30);
        in.optimizer = tail(IdleIndexOptimizerService.readLogs(ctx), 8);
        in.diag = tail(DebugLog.readFile("diag.log"), 40);
        return in;
    }

    /** The last n lines, newest first. readFile's "(none)" style notes count as empty. */
    private static List<String> tail(String text, int n) {
        List<String> out = new ArrayList<>();
        if (text == null || text.startsWith("(") || text.startsWith("No idle")) return out;
        String[] lines = text.split("\n");
        for (int i = lines.length - 1; i >= 0 && out.size() < n; i--) {
            if (!lines[i].trim().isEmpty()) out.add(lines[i]);
        }
        return out;
    }

    // "at Fri Dec 18 19:40:51 GMT+05:30 2026" -> "at Dec 18, 19:40"; "full scan at 1797579804303" -> a date.
    private static String readableTimes(String v) {
        v = v.replaceAll("at \\w{3} (\\w{3} \\d{1,2}) (\\d\\d:\\d\\d):\\d\\d \\S+ \\d{4}", "at $1, $2");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("at (\\d{12,13})").matcher(v);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String when = new java.text.SimpleDateFormat("MMM d, HH:mm", Locale.US).format(new java.util.Date(Long.parseLong(m.group(1))));
            m.appendReplacement(sb, "at " + when);
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private void bindInfo(Info in, boolean animate) {
        infoPane.removeAllViews();

        infoPane.addView(versionCard(in), cardLp());
        infoPane.addView(updateCard(in), cardLp());

        LinearLayout tiles = new LinearLayout(this);
        String[][] t = {{"Apps indexed", in.apps}, {"Contacts", in.contacts}, {"Files", in.files}};
        int[] ic = {R.drawable.ic_launch, R.drawable.ic_contact, R.drawable.ic_folder};
        for (int i = 0; i < 3; i++) {
            TextView v = new TextView(this);
            tiles.addView(tile(ic[i], t[i][0], v), tileLp(i));
            v.setText(t[i][1]);
        }
        infoPane.addView(tiles, cardLp());

        infoPane.addView(modelCard(in), cardLp());

        LinearLayout sug = card();
        sug.addView(cardTitle("Likely next apps"));
        TextView note = text(13, cText2, false);
        note.setText(in.predicted ? "The model's ranking for the home screen. 100 is its strongest pick."
                : "Your usual apps at this hour, until the first prediction is ready");
        note.setPadding(0, dp(2), 0, dp(4));
        sug.addView(note);
        List<String[]> sRows = new ArrayList<>();
        for (int i = 0; i < in.suggested.size(); i++) {
            sRows.add(new String[]{String.valueOf(i + 1), in.suggested.get(i)[0], in.suggested.get(i)[1]});
        }
        sug.addView(table(new String[]{"#", "App", "Score"}, new float[]{0.1f, 0.6f, 0.3f}, sRows,
                "Not enough app use recorded yet"));
        infoPane.addView(sug, cardLp());

        LinearLayout health = card();
        health.addView(cardTitle("Health"));
        health.addView(table(new String[]{"Check", "Value"}, new float[]{0.42f, 0.58f}, in.health, ""));
        health.addView(button("Restart phone now", v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Restart phone?")
                .setMessage("Spotlight opens the power menu and taps Restart. Unsaved work in other apps may be lost.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restart", (d, w) -> {
                    final Context app = getApplicationContext();
                    SearchIndex.IO.execute(() -> {
                        if (!AppHealth.restartPhone(app, "manual", null)) {
                            main.post(() -> Toast.makeText(app, "Turn on Spotlight accessibility first",
                                    Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .show()));
        infoPane.addView(health, cardLp());

        LinearLayout access = card();
        access.addView(cardTitle("Permissions"));
        access.addView(table(new String[]{"Access", "Status"}, new float[]{0.7f, 0.3f}, in.access, ""));
        infoPane.addView(access, cardLp());

        infoPane.addView(section("Search index", table(new String[]{"Item", "Value"}, new float[]{0.36f, 0.64f},
                in.index, "Nothing indexed yet")), cardLp());
        infoPane.addView(section("Restart log", table(new String[]{"Time", "Event"}, new float[]{0.3f, 0.7f},
                splitLog(in.restarts, "  "), "No restarts yet")), cardLp());

        List<String[]> hRows = new ArrayList<>();
        for (String line : in.changes) {
            String[] f = line.split("\t", -1);
            if (f.length < 4) continue;
            String when = f[0].length() > 5 ? f[0].substring(5) : f[0]; // drop the year
            hRows.add(new String[]{when, f[1], f[3].isEmpty() ? f[2] : f[2] + "\n" + f[3]});
        }
        infoPane.addView(section("App history", table(new String[]{"Date", "Change", "App"},
                new float[]{0.3f, 0.24f, 0.46f}, hRows, "No installs or removals recorded yet")), cardLp());

        List<String[]> oRows = new ArrayList<>();
        for (String l : in.optimizer) { // "[2026-12-18 03:12:01] (idle/night) hits:..."
            int close = l.indexOf(']');
            oRows.add(l.startsWith("[") && close > 0
                    ? new String[]{l.substring(6, Math.min(close, 17)), l.substring(close + 1).trim()}
                    : new String[]{"", l});
        }
        infoPane.addView(section("Idle optimizer", table(new String[]{"Time", "Result"}, new float[]{0.3f, 0.7f},
                oRows, "No idle runs yet")), cardLp());

        LinearLayout diag = new LinearLayout(this);
        diag.setOrientation(LinearLayout.VERTICAL);
        diag.addView(table(new String[]{"Time", "Event"}, new float[]{0.3f, 0.7f}, splitLog(in.diag, " "), "Empty"));
        diag.addView(button("Export full log", v -> {
            final Context app = getApplicationContext();
            Toast.makeText(app, "Saving debug log…", Toast.LENGTH_SHORT).show();
            SearchIndex.IO.execute(() -> {
                String where = DebugLog.export(app);
                main.post(() -> Toast.makeText(app, where.startsWith("failed")
                        ? "Debug log " + where : "Debug log saved: " + where, Toast.LENGTH_LONG).show());
            });
        }));
        infoPane.addView(section("Debug log", diag), cardLp());

        if (!animate) return;
        for (int i = 0; i < infoPane.getChildCount(); i++) {
            View v = infoPane.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(dp(20));
            v.animate().alpha(1f).translationY(0f).setStartDelay(35L * i).setDuration(380)
                    .setInterpolator(EMPHASIZED).start();
        }
    }

    private View versionCard(Info in) {
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(52), dp(52));
        ilp.rightMargin = dp(16);
        c.addView(icon, ilp);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(cardTitle(getString(R.string.app_name)));
        TextView v = text(14, cText2, false);
        v.setText(in.version);
        v.setPadding(0, dp(2), 0, 0);
        words.addView(v);
        if (!in.updated.isEmpty()) {
            TextView u = text(12.5f, cText3, false);
            u.setText(in.updated);
            u.setPadding(0, dp(2), 0, 0);
            words.addView(u);
        }
        c.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
        return c;
    }

    private View updateCard(Info in) {
        LinearLayout c = card();
        c.addView(cardTitle("Updates"));
        c.addView(table(new String[]{"Item", "Value"}, new float[]{0.42f, 0.58f}, in.update, ""));
        if (!in.canInstall) {
            c.addView(button("Allow Spotlight to install updates", v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    Toast.makeText(this, "Open Settings and allow Spotlight under Install unknown apps",
                            Toast.LENGTH_LONG).show();
                }
            }));
        }
        if (in.newRelease != null && in.canInstall) {
            c.addView(button("Update to " + in.newRelease, v -> runUpdater("Updating. Spotlight closes to finish.",
                    app -> AppUpdater.update(app, true, () -> false))));
        } else {
            c.addView(button("Check for updates", v -> runUpdater("Checking…", AppUpdater::check)));
        }
        c.addView(button(in.autoUpdate ? "Turn off automatic updates" : "Turn on automatic updates", v -> {
            AppUpdater.setAuto(getApplicationContext(), !in.autoUpdate);
            loadInfo();
        }));
        return c;
    }

    /** Network work gets its own thread: SearchIndex.IO also serves search. */
    private void runUpdater(String message, java.util.function.Consumer<Context> work) {
        final Context app = getApplicationContext();
        Toast.makeText(app, message, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            work.accept(app);
            main.post(() -> {
                if (!isFinishing() && !isDestroyed()) loadInfo();
            });
        }, "spotlight-update").start();
    }

    /** How well the next-app prediction does, what it has learned, and the weights it uses. */
    private View modelCard(Info in) {
        LinearLayout c = card();
        c.addView(cardTitle("Prediction model"));
        TextView note = text(13, cText2, false);
        note.setText("How often the app you opened was already among those predicted. "
                + (in.measured == 0 ? "Live results appear as you switch apps."
                : "Live: up to " + in.measured + " openings on this phone in the last " + PredictionScore.KEEP_DAYS + " days."));
        note.setPadding(0, dp(2), 0, dp(4));
        c.addView(note);
        c.addView(table(new String[]{"Place", "Live", "Test", "Before"}, new float[]{0.38f, 0.17f, 0.22f, 0.23f},
                in.accuracy, ""));
        c.addView(small("Test: the model on 9.6 days of past use. Before: the old rule on the same days."));

        addDaily(c, in);
        addCurve(c, in);

        c.addView(sectionLabel("What it has learned"));
        c.addView(table(new String[]{"Item", "Value"}, new float[]{0.5f, 0.5f}, in.learned, ""));

        c.addView(sectionLabel("Weights"));
        String[] signals = {"Recently used", "Follows last app", "Time of day", "Overall use"};
        double[] base = SwitchPredictor.baseWeights();
        double[][] places = {SwitchPredictor.QUICKBALL, SwitchPredictor.EMPTY_SEARCH, SwitchPredictor.WIDGET};
        List<String[]> rows = new ArrayList<>();
        for (int i = 0; i < signals.length; i++) {
            String[] row = new String[places.length + 1];
            row[0] = signals[i];
            for (int k = 0; k < places.length; k++) {
                row[k + 1] = String.format(Locale.US, "%.2f", SwitchPredictor.weightsFor(base, places[k])[i]);
            }
            rows.add(row);
        }
        c.addView(table(new String[]{"Signal", "Ball", "Search", "Widget"}, new float[]{0.38f, 0.17f, 0.22f, 0.23f}, rows, ""));
        c.addView(small("Fixed. Only the counts behind the signals keep learning."));
        return c;
    }

    private TextView small(String s) {
        TextView t = text(12, cText3, false);
        t.setText(s);
        t.setPadding(dp(2), dp(6), 0, 0);
        return t;
    }

    /** Live hit rate per day, averaged over the four places. */
    private void addDaily(LinearLayout c, Info in) {
        int latest = -1;
        for (int i = 0; i < in.daily.length; i++) if (in.daily[i] >= 0) latest = i;
        if (latest < 0) return; // the note above already says that live results are still to come
        c.addView(sectionLabel("Live, day by day"));
        BarsView bars = new BarsView(this);
        LocalDate first = LocalDate.now().minusDays(in.daily.length - 1);
        bars.labels = new String[in.daily.length];
        float[] shown = new float[in.daily.length];
        for (int i = 0; i < shown.length; i++) {
            bars.labels[i] = String.valueOf(first.plusDays(i).getDayOfMonth());
            shown[i] = Math.max(0, in.daily[i]);
        }
        DateTimeFormatter date = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault());
        bars.tip = i -> first.plusDays(i).format(date) + (in.daily[i] < 0 ? "  not measured"
                : "  " + Math.round(in.daily[i]) + "% of " + in.dailyOpenings[i] + " openings");
        float before = PredictionScore.averageBefore();
        bars.full = 100;
        bars.setAverage(before, "");
        bars.setValues(shown, false);
        bars.setContentDescription("Live hit rate per day. Latest: " + Math.round(in.daily[latest]) + "%");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(140));
        lp.topMargin = dp(4);
        c.addView(bars, lp);
        c.addView(small("Average of the four places; a full bar is 100%. Dashed: the old rule in the test, " + Math.round(before) + "%. Tap a day for its number."));
    }

    /** The replay of this phone's own history by a model that starts from zero. */
    private void addCurve(LinearLayout c, Info in) {
        c.addView(sectionLabel("Learning curve"));
        LearningCurve k = in.curve;
        if (k == null || k.openings == 0) {
            c.addView(small(!in.usageAccess ? "Needs Usage access, to read past app openings."
                    : in.curveDue ? "Measuring from this phone's usage history. This can take half a minute."
                    : "Not enough history yet: it needs more than " + LearningCurve.MIN_OPENINGS + " app openings."));
            return;
        }
        float start = k.model[0], now = LearningCurve.settled(k.model), plain = LearningCurve.settled(k.recentsOnly);
        CurveView v = new CurveView(this, k);
        v.setContentDescription("Learning curve. First openings " + Math.round(start) + "%, later half " + Math.round(now)
                + "%, recent apps only " + Math.round(plain) + "%");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(180));
        lp.topMargin = dp(4);
        c.addView(v, lp);
        LinearLayout key = new LinearLayout(this);
        key.setPadding(dp(2), dp(4), 0, 0);
        key.addView(keyItem("With learning", cAccent));
        key.addView(keyItem("Recent apps only", cText3));
        c.addView(key);
        c.addView(table(new String[]{"Hit rate", "Value"}, new float[]{0.7f, 0.3f}, java.util.Arrays.asList(
                new String[]{"First " + k.openingsAt(0) + " openings", percent(start)},
                new String[]{"Later half of them", percent(now)},
                new String[]{"Later half, recent apps only", percent(plain)}), ""));
        c.addView(small("A copy of the model starts from zero and goes through your last " + k.openings
                + " app openings in order, guessing each one before it learns from it. Average of the four places."));
    }

    private static String percent(float v) {
        return v < 0 ? "-" : Math.round(v) + "%";
    }

    private View keyItem(String s, int color) {
        TextView t = text(12, cText2, false);
        t.setText(s);
        GradientDrawable dot = new GradientDrawable();
        dot.setColor(color);
        dot.setCornerRadius(dp(2));
        dot.setSize(dp(14), dp(4));
        t.setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null);
        t.setCompoundDrawablePadding(dp(6));
        t.setPadding(0, 0, dp(16), 0);
        return t;
    }

    /** A card that opens and closes on a tap on its title. Closed at first; stays as left when the tab refreshes. */
    private View section(String title, View body) {
        LinearLayout c = card();
        c.setPadding(0, 0, 0, 0);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(20), dp(16), dp(16), dp(16));
        head.setBackground(ripple(0, 26, true));
        head.addView(cardTitle(title), new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView arrow = new ImageView(this);
        arrow.setImageResource(R.drawable.ic_expand_more);
        arrow.setImageTintList(ColorStateList.valueOf(cText2));
        head.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        c.addView(head);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(20), dp(20));
        box.addView(body);
        c.addView(box);
        boolean open = openSections.contains(title);
        box.setVisibility(open ? View.VISIBLE : View.GONE);
        arrow.setRotation(open ? 180 : 0);
        head.setContentDescription(title + (open ? ", expanded" : ", collapsed"));
        head.setOnClickListener(v -> {
            boolean show = !openSections.remove(title);
            if (show) openSections.add(title);
            box.setVisibility(show ? View.VISIBLE : View.GONE);
            arrow.animate().rotation(show ? 180 : 0).setDuration(220).setInterpolator(EMPHASIZED).start();
            head.setContentDescription(title + (show ? ", expanded" : ", collapsed"));
        });
        return c;
    }

    /**
     * Log lines into (time, event) rows. Restart log: "2026-12-18 19:40:12  event" (split on two spaces);
     * debug log: "12-18 19:40:53.808 I area: event" (time is the first two fields).
     */
    private static List<String[]> splitLog(List<String> lines, String sep) {
        List<String[]> rows = new ArrayList<>();
        for (String l : lines) {
            if (sep.equals("  ")) {
                int i = l.indexOf("  ");
                rows.add(i > 0 ? new String[]{l.substring(5, Math.min(i, 16)), l.substring(i + 2)} : new String[]{"", l});
            } else {
                String[] f = l.split(" ", 4);
                if (f.length == 4 && f[1].length() >= 5 && Character.isDigit(f[0].charAt(0))) {
                    rows.add(new String[]{f[0] + " " + f[1].substring(0, 5), (f[2].equals("E") ? "Error: " : "") + f[3]});
                } else {
                    rows.add(new String[]{"", l.trim()}); // stack trace line under an error
                }
            }
        }
        return rows;
    }

    /** A plain table: header row, then rows with hairline dividers; columns share the width by weight. */
    private View table(String[] header, float[] weights, List<String[]> rows, String empty) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(0, dp(8), 0, 0);
        t.addView(tableRow(header, weights, true));
        if (rows.isEmpty() && !empty.isEmpty()) {
            TextView e = text(13, cText3, false);
            e.setText(empty);
            e.setPadding(dp(4), dp(12), dp(4), dp(6));
            t.addView(e);
        }
        for (String[] r : rows) {
            View line = new View(this);
            line.setBackgroundColor(cTrack);
            t.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.6f))));
            t.addView(tableRow(r, weights, false));
        }
        return t;
    }

    private View tableRow(String[] cells, float[] weights, boolean header) {
        LinearLayout r = new LinearLayout(this);
        r.setPadding(0, dp(header ? 4 : 9), 0, dp(header ? 8 : 9));
        for (int i = 0; i < weights.length; i++) {
            boolean lastCol = i == weights.length - 1;
            TextView c = header ? text(11.5f, cText3, true) : text(13.5f, i == 0 ? cText2 : cText, i == 1 && weights.length == 3);
            String v = i < cells.length ? cells[i] : "";
            c.setText(header ? v.toUpperCase(Locale.getDefault()) : v);
            if (header) c.setLetterSpacing(0.06f);
            if (!header && (v.equals("On") || v.equals("Off"))) c.setTextColor(v.equals("On") ? cAccent : cText3);
            boolean numbers = weights.length == 4 && i > 0;
            if (numbers) {
                c.setSingleLine(true);
                c.setLetterSpacing(0); // short columns: room for large font sizes
            }
            c.setGravity(numbers || lastCol && weights.length == 3 ? Gravity.END : Gravity.START);
            c.setPadding(i == 0 ? dp(2) : dp(numbers ? 2 : 6), 0, lastCol ? dp(2) : dp(6), 0);
            r.addView(c, new LinearLayout.LayoutParams(0, -2, weights[i]));
        }
        return r;
    }

    private TextView sectionLabel(String s) {
        TextView t = text(13, cAccent, true);
        t.setText(s);
        t.setPadding(0, dp(18), 0, 0);
        return t;
    }

    private TextView button(String label, View.OnClickListener click) {
        TextView b = text(14, cAccent, true);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(18), dp(11), dp(18), dp(11));
        b.setBackground(ripple(cTonal, 22, false));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        b.setLayoutParams(lp);
        return b;
    }


    /** The phone's average screen time per day; the same for every selected day. */
    private View buildAverageCard() {
        LinearLayout c = card();
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(dp(14), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        badgeLp.rightMargin = dp(14);
        c.addView(badge(R.drawable.ic_insights), badgeLp);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView l = text(15, cText, true);
        l.setText("Average screen time");
        labels.addView(l);
        averageSub = text(12, cText2, false);
        labels.addView(averageSub);
        c.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));
        averageValue = text(22, cText, true);
        averageValue.setSingleLine(true);
        averageValue.setPadding(dp(12), 0, 0, 0);
        c.addView(averageValue);
        return c;
    }

    private View badge(int icon) {
        FrameLayout badge = new FrameLayout(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(cTonal);
        badge.setBackground(circle);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(cAccent));
        badge.addView(iv, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        return badge;
    }

    private View tile(int icon, String label, TextView value) {
        LinearLayout c = card();
        c.setPadding(dp(14), dp(16), dp(14), dp(16));
        c.addView(badge(icon), new LinearLayout.LayoutParams(dp(38), dp(38)));
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        value.setTextColor(cText);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setText("0");
        value.setSingleLine(true);
        value.setPadding(0, dp(12), 0, 0);
        c.addView(value);
        TextView l = text(12, cText2, false);
        l.setText(label);
        l.setSingleLine(true);
        c.addView(l);
        return c;
    }

    private LinearLayout.LayoutParams tileLp(int i) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = i == 0 ? 0 : dp(6);
        lp.rightMargin = i == 2 ? 0 : dp(6);
        return lp;
    }

    /** One habit: name and usual on the left, last 7 days as small bars, the selected day's value on the right. */
    private final class HabitRow {
        final TextView sub, value;
        final MiniBars bars;

        HabitRow(LinearLayout parent, String name, boolean withBars) {
            LinearLayout r = new LinearLayout(WellbeingActivity.this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(14), 0, 0);
            LinearLayout left = new LinearLayout(WellbeingActivity.this);
            left.setOrientation(LinearLayout.VERTICAL);
            TextView n = text(15, cText, false);
            n.setText(name);
            left.addView(n);
            sub = text(12, cText2, false);
            left.addView(sub);
            r.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
            bars = withBars ? new MiniBars(WellbeingActivity.this) : null;
            if (withBars) r.addView(bars, new LinearLayout.LayoutParams(dp(60), dp(28)));
            value = text(16, cText, true);
            value.setSingleLine(true);
            value.setGravity(Gravity.END);
            value.setMinWidth(dp(72));
            r.addView(value);
            parent.addView(r);
        }

        /** Values below 0 mean "none that day". */
        void bind(String what, ToLongFunction<WellbeingStats.Day> stat, LongFunction<String> format) {
            long v = stat.applyAsLong(days[selected]);
            long usual = WellbeingStats.usual(days, stat);
            value.setText(v < 0 ? "–" : format.apply(v));
            sub.setText(usual < 0 ? what : what + "\nUsual " + format.apply(usual));
            if (bars == null) return;
            long[] all = new long[DAYS];
            for (int i = 0; i < DAYS; i++) all[i] = Math.max(0, stat.applyAsLong(days[i]));
            bars.set(all, selected);
        }
    }

    private final class MiniBars extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private long[] values = new long[0];
        private int highlight;

        MiniBars(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); // the row's text says the numbers
        }

        void set(long[] v, int selectedIndex) {
            values = v;
            highlight = selectedIndex;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            long max = 1;
            for (long v : values) max = Math.max(max, v);
            float slot = getWidth() / (float) Math.max(1, values.length);
            float w = slot * 0.6f;
            for (int i = 0; i < values.length; i++) {
                float h = Math.max(dp(2), getHeight() * (values[i] / (float) max));
                float x = i * slot + (slot - w) / 2;
                rect.set(x, getHeight() - h, x + w, getHeight());
                paint.setColor(i == highlight ? cAccent : cOther);
                canvas.drawRoundRect(rect, dp(2), dp(2), paint);
            }
        }
    }

    private View legendRow(int color, String name, long ms) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(4), dp(7), dp(4), dp(7));
        View dot = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        dot.setBackground(d);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dlp.rightMargin = dp(12);
        r.addView(dot, dlp);
        TextView n = text(14, cText, false);
        n.setText(name);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView t = text(14, cText2, false);
        t.setText(WellbeingStats.formatDuration(ms));
        r.addView(t);
        return r;
    }

    /** One app in the list; kept per package so reorders and day switches animate instead of jumping. */
    private final class AppRow {
        final String pkg;
        final LinearLayout root;
        final TextView name, sub, value;
        final LineBar bar;
        final LinearLayout detail;
        final BarsView mini;
        final TextView detailText;
        final ImageView chevron;

        AppRow(String pkg) {
            this.pkg = pkg;
            root = new LinearLayout(WellbeingActivity.this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(12), dp(10), dp(12), dp(10));
            root.setBackground(ripple(0, 18, true));

            LinearLayout top = new LinearLayout(WellbeingActivity.this);
            top.setGravity(Gravity.CENTER_VERTICAL);
            ImageView icon = new ImageView(WellbeingActivity.this);
            Drawable d = icons.get(pkg);
            if (d != null) {
                icon.setImageDrawable(d);
            } else {
                icon.setImageResource(R.drawable.ic_insights);
                icon.setImageTintList(ColorStateList.valueOf(cText3));
                icon.setPadding(dp(8), dp(8), dp(8), dp(8));
            }
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(40), dp(40));
            ilp.rightMargin = dp(14);
            top.addView(icon, ilp);

            LinearLayout mid = new LinearLayout(WellbeingActivity.this);
            mid.setOrientation(LinearLayout.VERTICAL);
            name = text(15, cText, true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setText(label(pkg));
            sub = text(12, cText2, false);
            mid.addView(name);
            mid.addView(sub);
            bar = new LineBar(WellbeingActivity.this);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(6));
            blp.topMargin = dp(7);
            mid.addView(bar, blp);
            top.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

            value = text(14, cText, true);
            value.setPadding(dp(12), 0, dp(4), 0);
            top.addView(value);
            chevron = new ImageView(WellbeingActivity.this);
            chevron.setImageResource(R.drawable.ic_expand_more);
            chevron.setImageTintList(ColorStateList.valueOf(cText3));
            top.addView(chevron, new LinearLayout.LayoutParams(dp(22), dp(22)));
            root.addView(top);

            detail = new LinearLayout(WellbeingActivity.this);
            detail.setOrientation(LinearLayout.VERTICAL);
            detail.setPadding(dp(54), dp(10), 0, dp(4));
            detail.setVisibility(View.GONE);
            mini = new BarsView(WellbeingActivity.this);
            mini.touchable = false;
            detail.addView(mini, new LinearLayout.LayoutParams(-1, dp(56)));
            detailText = text(12, cText2, false);
            detailText.setPadding(0, dp(8), 0, 0);
            detailText.setLineSpacing(0, 1.2f);
            detail.addView(detailText);
            TextView open = text(14, cAccent, true);
            open.setText("Open app");
            open.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_launch, 0, 0, 0);
            open.setCompoundDrawableTintList(ColorStateList.valueOf(cAccent));
            open.setCompoundDrawablePadding(dp(8));
            open.setGravity(Gravity.CENTER_VERTICAL);
            open.setPadding(dp(12), dp(8), dp(14), dp(8));
            open.setBackground(ripple(cTonal, 999, false));
            open.setOnClickListener(v -> {
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                }
            });
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-2, -2);
            olp.topMargin = dp(10);
            detail.addView(open, olp);
            root.addView(detail);

            root.setOnClickListener(v -> {
                expandedPkg = pkg.equals(expandedPkg) ? null : pkg;
                TransitionManager.beginDelayedTransition(list, transition());
                for (AppRow r : rows.values()) r.setExpanded(r.pkg.equals(expandedPkg));
            });
        }

        void bind(WellbeingStats.App a, float fraction, int color) {
            sub.setText(a.opens + (a.opens == 1 ? " open" : " opens"));
            value.setText(sortByOpens ? String.valueOf(a.opens) : WellbeingStats.formatDuration(a.ms));
            bar.setColor(color);
            bar.setFraction(fraction);
            float[] hv = new float[24];
            for (int h = 0; h < 24; h++) hv[h] = a.hourly[h];
            mini.barColor = color;
            mini.setValues(hv, detail.getVisibility() == View.VISIBLE);
            long avg = a.sessions > 0 ? a.ms / a.sessions : 0;
            detailText.setText(WellbeingStats.formatDuration(a.ms) + " total   "
                    + a.opens + (a.opens == 1 ? " open" : " opens") + "\nAverage session "
                    + WellbeingStats.formatDuration(avg) + "   Longest " + WellbeingStats.formatDuration(a.longestMs));
            root.setContentDescription(label(pkg) + ", " + WellbeingStats.formatDuration(a.ms) + ", " + a.opens + " opens");
            setExpanded(pkg.equals(expandedPkg));
        }

        void setExpanded(boolean on) {
            boolean was = detail.getVisibility() == View.VISIBLE;
            detail.setVisibility(on ? View.VISIBLE : View.GONE);
            chevron.animate().rotation(on ? 180f : 0f).setDuration(280).setInterpolator(EMPHASIZED).start();
            if (on && !was) mini.replay();
        }
    }

    // ---------------------------------------------------------------- helpers

    private void enterAnimation() {
        ViewGroup col = (ViewGroup) ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        col = (ViewGroup) ((ScrollView) col).getChildAt(0);
        for (int i = 0; i < col.getChildCount(); i++) {
            View v = col.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(dp(24));
            v.animate().alpha(1f).translationY(0f).setStartDelay(40L * i).setDuration(420)
                    .setInterpolator(EMPHASIZED).start();
        }
    }

    private AutoTransition transition() {
        AutoTransition t = new AutoTransition();
        t.setOrdering(AutoTransition.ORDERING_TOGETHER);
        t.setDuration(300);
        t.setInterpolator(STANDARD);
        return t;
    }

    private void countUp(TextView tv, long from, long to, boolean duration) {
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(700);
        a.setInterpolator(EMPHASIZED);
        a.addUpdateListener(an -> {
            long v = from + Math.round((to - from) * (float) an.getAnimatedValue());
            tv.setText(duration ? WellbeingStats.formatDuration(v) : String.valueOf(v));
        });
        a.start();
    }

    private interface IntSink {
        void set(int v);
    }

    private static void animateColor(int from, int to, IntSink sink) {
        if (from == to) {
            sink.set(to);
            return;
        }
        ValueAnimator a = ValueAnimator.ofArgb(from, to);
        a.setDuration(260);
        a.setInterpolator(STANDARD);
        a.addUpdateListener(an -> sink.set((Integer) an.getAnimatedValue()));
        a.start();
    }

    private String label(String pkg) {
        String l = labels.get(pkg);
        return l != null ? l : pkg;
    }

    private String dayTitle(int i) {
        LocalDate d = LocalDate.now().minusDays(DAYS - 1 - i);
        String date = d.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()));
        if (i == DAYS - 1) return "Today, " + date;
        if (i == DAYS - 2) return "Yesterday, " + date;
        return date;
    }

    private static String hourLabel(int h, boolean longForm) {
        int h12 = h % 12 == 0 ? 12 : h % 12;
        String ap = h < 12 ? (longForm ? " AM" : "a") : (longForm ? " PM" : "p");
        return h12 + ap;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(20), dp(20), dp(20));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cCard);
        bg.setCornerRadius(dp(26));
        c.setBackground(bg);
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        return lp;
    }

    private TextView cardTitle(String s) {
        TextView t = text(18, cText, true);
        t.setText(s);
        return t;
    }

    private TextView text(float sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** Rounded surface with a ripple; fill 0 = transparent until pressed. */
    private RippleDrawable ripple(int fill, int radiusDp, boolean transparent) {
        GradientDrawable content = new GradientDrawable();
        content.setColor(transparent ? 0 : fill);
        content.setCornerRadius(dp(radiusDp));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(dp(radiusDp));
        return new RippleDrawable(ColorStateList.valueOf(cRipple), content, mask);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float[] fit(float[] a, int n) {
        float[] out = new float[n];
        System.arraycopy(a, 0, out, 0, Math.min(a.length, n));
        return out;
    }

    // ---------------------------------------------------------------- custom views

    /** Donut of app shares; segments morph between days. */
    private final class RingView extends View {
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

        RingView(Context c) {
            super(c);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeCap(Paint.Cap.BUTT);
            big.setTextAlign(Paint.Align.CENTER);
            big.setColor(cText);
            big.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            big.setTextSize(sp(34));
            small.setTextAlign(Paint.Align.CENTER);
            small.setColor(cText2);
            small.setTextSize(sp(14));
            note.setTextAlign(Paint.Align.CENTER);
            note.setColor(cAccent);
            note.setTextSize(sp(12));
        }

        void setCenter(String a, String b, String c) {
            c1 = a;
            c2 = b;
            c3 = c;
            invalidate();
        }

        void setData(float[] fr, int[] cols, boolean animate) {
            float[] cur = current(fr.length);
            from = cur;
            to = fr;
            colors = cols;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(animate ? 900 : 0);
            anim.setInterpolator(EMPHASIZED);
            anim.addUpdateListener(a -> {
                t = (float) a.getAnimatedValue();
                invalidate();
            });
            t = 0f;
            anim.start();
        }

        private float[] current(int n) {
            float[] f = fit(from, n), g = fit(to, n), out = new float[n];
            for (int i = 0; i < n; i++) out[i] = lerp(f[i], g[i], t);
            return out;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float stroke = dp(20);
            float size = Math.min(getWidth(), getHeight()) - dp(8);
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = size / 2f - stroke / 2f;
            box.set(cx - r, cy - r, cx + r, cy + r);
            arc.setStrokeWidth(stroke);
            arc.setColor(cTrack);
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
            canvas.drawText(c2, cx, y + sp(22), small);
            if (!c3.isEmpty()) canvas.drawText(c3, cx, y + sp(40), note);
        }
    }

    /** Animated bar chart with tooltips; weekly mode selects a day on tap. */
    private final class BarsView extends View {
        String[] labels;
        boolean tapSelects;
        boolean touchable = true;
        IntFunction<String> tip;
        java.util.function.IntConsumer listener;
        int barColor = cAccent;
        float full; // the value of a full bar; 0 = the highest bar is full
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

        BarsView(Context c) {
            super(c);
            txt.setTextAlign(Paint.Align.CENTER);
            txt.setTextSize(sp(11));
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(1.2f));
            line.setPathEffect(new DashPathEffect(new float[]{dp(4), dp(4)}, 0));
        }

        float target(int i) {
            return i >= 0 && i < to.length ? to[i] : 0;
        }

        void setSelected(int i) {
            selectedBar = i;
            invalidate();
        }

        void setAverage(float a, String label) {
            avg = a;
            avgLabel = label;
        }

        void setValues(float[] v, boolean animate) {
            from = current(v.length);
            to = v;
            play(animate ? 650 : 0);
        }

        void replay() {
            from = new float[to.length];
            play(650);
        }

        private void play(long ms) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(ms);
            anim.setInterpolator(EMPHASIZED);
            anim.addUpdateListener(a -> {
                t = (float) a.getAnimatedValue();
                invalidate();
            });
            t = 0f;
            anim.start();
        }

        private float[] current(int n) {
            float[] f = fit(from, n), g = fit(to, n), out = new float[n];
            for (int i = 0; i < n; i++) out[i] = lerp(f[i], g[i], t);
            return out;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int n = to.length;
            if (n == 0) return;
            float[] cur = current(n);
            float maxFrom = 0, maxTo = 0;
            for (float v : fit(from, n)) maxFrom = Math.max(maxFrom, v);
            for (float v : to) maxTo = Math.max(maxTo, v);
            if (avg > 0) maxTo = Math.max(maxTo, avg);
            float max = full > 0 ? full : lerp(maxFrom > 0 ? maxFrom : maxTo, maxTo, t);
            float topPad = tip != null ? dp(26) : dp(2);
            float bottomPad = labels != null ? dp(20) : 0;
            float chartH = getHeight() - topPad - bottomPad;
            float slot = getWidth() / (float) n;
            float bw = Math.min(slot * 0.58f, dp(26));
            for (int i = 0; i < n; i++) {
                float cx = slot * (i + 0.5f);
                r.set(cx - bw / 2, topPad, cx + bw / 2, topPad + chartH);
                p.setColor(cTrack);
                canvas.drawRoundRect(r, bw / 2, bw / 2, p);
                float h = max > 0 ? cur[i] / max * chartH : 0;
                if (h > 0.5f) {
                    h = Math.max(h, bw);
                    r.set(cx - bw / 2, topPad + chartH - h, cx + bw / 2, topPad + chartH);
                    boolean hi = i == touched || (i == selectedBar);
                    boolean dim = (selectedBar >= 0 || touched >= 0) && !hi;
                    p.setColor(dim ? withAlpha(barColor, 0.45f) : barColor);
                    canvas.drawRoundRect(r, bw / 2, bw / 2, p);
                }
                if (labels != null && i < labels.length && labels[i] != null) {
                    txt.setColor(i == selectedBar ? cText : cText3);
                    canvas.drawText(labels[i], labels.length == 24 ? cx - slot / 2 + txt.measureText(labels[i]) / 2 : cx,
                            getHeight() - dp(4), txt);
                }
            }
            if (avg > 0 && max > 0 && avgLabel != null) {
                float y = topPad + chartH - avg / max * chartH;
                line.setColor(cText3);
                canvas.drawLine(0, y, getWidth(), y, line);
            }
            if (touched >= 0 && touched < n && tip != null) {
                String s = tip.apply(touched);
                txt.setTextSize(sp(12));
                float tw = txt.measureText(s) + dp(16);
                float cx = slot * (touched + 0.5f);
                float left = Math.max(0, Math.min(getWidth() - tw, cx - tw / 2));
                r.set(left, 0, left + tw, dp(22));
                p.setColor(cText);
                canvas.drawRoundRect(r, dp(11), dp(11), p);
                txt.setColor(cBg);
                canvas.drawText(s, left + tw / 2, dp(15.5f), txt);
                txt.setTextSize(sp(11));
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

    /** The learning curve on a 0 to 100% scale: the model as a solid line, recent apps only dashed. Touch shows a point. */
    private final class CurveView extends View {
        private final LearningCurve k;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final DashPathEffect dash = new DashPathEffect(new float[]{dp(5), dp(4)}, 0);
        private final android.graphics.Path path = new android.graphics.Path();
        private final RectF r = new RectF();
        private int touched = -1;
        private final Runnable clearTip = () -> {
            touched = -1;
            invalidate();
        };

        CurveView(Context c, LearningCurve k) {
            super(c);
            this.k = k;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            txt.setTextSize(sp(11));
        }

        private float left() { return txt.measureText("100%") + dp(8); }

        /** A point stands at the number of openings the model had seen by then; 0 openings is the left edge. */
        private float x(int i) {
            return left() + (getWidth() - left() - dp(6)) * k.openingsAt(i) / k.openings;
        }

        private float y(float percent) {
            float top = dp(30), bottom = getHeight() - dp(20);
            return bottom - (bottom - top) * percent / 100f;
        }

        private void draw(Canvas canvas, float[] v, int color, boolean dashed) {
            path.rewind();
            boolean on = false;
            for (int i = 0; i < v.length; i++) {
                if (v[i] < 0) continue;
                if (on) path.lineTo(x(i), y(v[i]));
                else path.moveTo(x(i), y(v[i]));
                on = true;
            }
            line.setColor(color);
            line.setStrokeWidth(dp(dashed ? 1.6f : 2.6f));
            line.setPathEffect(dashed ? dash : null);
            canvas.drawPath(path, line);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            txt.setTextSize(sp(11));
            txt.setColor(cText3);
            txt.setTextAlign(Paint.Align.LEFT);
            p.setColor(cTrack);
            for (int g = 0; g <= 100; g += 25) {
                canvas.drawRect(left(), y(g), getWidth(), y(g) + Math.max(1, dp(0.8f)), p);
                if (g % 50 == 0) canvas.drawText(g + "%", 0, y(g) + sp(4), txt);
            }
            canvas.drawText("0", left(), getHeight() - dp(4), txt);
            txt.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(k.openings + " openings", getWidth(), getHeight() - dp(4), txt);
            if (touched >= 0) canvas.drawRect(x(touched) - dp(0.5f), y(100), x(touched) + dp(0.5f), y(0), p);
            draw(canvas, k.recentsOnly, cText3, true);
            draw(canvas, k.model, cAccent, false);
            for (int i = 0; i < k.model.length; i++) {
                if (k.model[i] < 0) continue;
                p.setColor(cCard); // a ring, so the dot stands off the line
                canvas.drawCircle(x(i), y(k.model[i]), dp(i == touched ? 6.5f : 4.5f), p);
                p.setColor(cAccent);
                canvas.drawCircle(x(i), y(k.model[i]), dp(i == touched ? 5 : 3), p);
            }
            if (touched < 0) return;
            String s = "At " + k.openingsAt(touched) + ": " + percent(k.model[touched]) + ", recent only " + percent(k.recentsOnly[touched]);
            txt.setTextSize(sp(12));
            txt.setTextAlign(Paint.Align.CENTER);
            float tw = txt.measureText(s) + dp(16);
            float at = Math.max(0, Math.min(getWidth() - tw, x(touched) - tw / 2));
            r.set(at, 0, at + tw, dp(22));
            p.setColor(cText);
            canvas.drawRoundRect(r, dp(11), dp(11), p);
            txt.setColor(cBg);
            canvas.drawText(s, at + tw / 2, dp(15.5f), txt);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_UP) postDelayed(clearTip, 2200);
            else if (action == MotionEvent.ACTION_CANCEL) clearTip.run();
            else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                removeCallbacks(clearTip);
                int near = 0;
                for (int i = 1; i < k.model.length; i++) if (Math.abs(x(i) - e.getX()) < Math.abs(x(near) - e.getX())) near = i;
                if (near != touched) {
                    touched = near;
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                    invalidate();
                }
            }
            return true;
        }
    }

    /** Thin rounded progress line that grows to its value. */
    private final class LineBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float value, shown;
        private int color = cAccent;
        private ValueAnimator anim;

        LineBar(Context c) {
            super(c);
        }

        void setColor(int c) {
            color = c;
            invalidate();
        }

        void setFraction(float f) {
            value = f;
            if (anim != null) anim.cancel();
            float start = shown;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(700);
            anim.setInterpolator(EMPHASIZED);
            anim.addUpdateListener(a -> {
                shown = lerp(start, value, (float) a.getAnimatedValue());
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight();
            r.set(0, 0, getWidth(), h);
            p.setColor(cTrack);
            canvas.drawRoundRect(r, h / 2, h / 2, p);
            if (shown > 0.001f) {
                r.set(0, 0, Math.max(h, getWidth() * shown), h);
                p.setColor(color);
                canvas.drawRoundRect(r, h / 2, h / 2, p);
            }
        }
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    private static int withAlpha(int color, float a) {
        return (Math.round(((color >>> 24) & 0xFF) * a) << 24) | (color & 0x00FFFFFF);
    }
}
