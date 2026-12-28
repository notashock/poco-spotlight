package com.ab.pocospotlight.water;

import com.ab.pocospotlight.ui.BarsView;
import com.ab.pocospotlight.ui.LineBar;
import com.ab.pocospotlight.ui.Look;
import com.ab.pocospotlight.ui.RingView;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;

/** Progress, bottle, reminder switch and what was learned. Shown by Spotlight's Water tab and by the Water app. */
public final class WaterPane extends LinearLayout {

    private static final int DAYS = 7;
    private static final int[] GOALS = {1500, 2000, 2500, 3000, 3500, 4000};

    private final Activity host;
    private final Look look;
    private DayOfWeek routineDay; // picked in the routine card; null = today

    public WaterPane(Activity host, Look look) {
        super(host);
        this.host = host;
        this.look = look;
        setOrientation(VERTICAL);
    }

    // Also follows an answer given on the block while this screen is open behind it.
    private final SharedPreferences.OnSharedPreferenceChangeListener onChange = (p, key) -> {
        if (WaterGate.KEY.equals(key)) refresh();
    };

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        WaterGate.prefs(host).registerOnSharedPreferenceChangeListener(onChange);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        WaterGate.prefs(host).unregisterOnSharedPreferenceChangeListener(onChange);
    }

    /** Changes the saved log; onChange then shows the result. */
    private void editWater(java.util.function.Consumer<WaterLog> change) {
        WaterLog w = WaterGate.load(host);
        change.accept(w);
        WaterGate.save(host, w);
    }

    private void logDrink(int bottle, boolean notEmpty) {
        WaterLog w = WaterGate.load(host);
        String before = w.encode();
        w.use(bottle);
        WaterLog.Logged result = w.logDrink(System.currentTimeMillis(), LocalDate.now().toEpochDay(), LocalTime.now().getHour(), notEmpty);
        if (result == WaterLog.Logged.COUNTED) WaterGate.saveLogged(host, before, w);
        else Toast.makeText(host, WaterGate.refusal(w, result), Toast.LENGTH_SHORT).show();
    }

    /** Reads the log again and rebuilds the cards. */
    public void refresh() {
        WaterLog w = WaterGate.load(host);
        int water = look.water;
        long today = LocalDate.now().toEpochDay();
        removeAllViews();
        boolean works = w.enabled && WaterGate.running() && WaterGate.canSeeCalls(host);
        if (!works) addView(reminderCard(w), look.cardLp()); // setting up comes first

        LinearLayout hero = look.card();
        RingView progress = new RingView(look);
        int ml = w.ml(today);
        progress.setCenter(WaterLog.amount(ml), "of " + WaterLog.amount(w.goalMl), "");
        progress.setData(new float[]{Math.min(1f, ml / (float) w.goalMl)}, new int[]{water}, false);
        progress.setContentDescription(WaterLog.amount(ml) + " of " + WaterLog.amount(w.goalMl) + " today");
        hero.addView(progress, new LinearLayout.LayoutParams(-1, look.dp(216)));
        LinearLayout actions = new LinearLayout(host);
        int using = w.using();
        boolean empty = w.needsRefill();
        TextView drank = look.button("I drank", v -> logDrink(using, false));
        drank.setTextColor(empty ? look.text2 : look.onAccent); // still tappable: it says why nothing is logged
        drank.setBackground(look.ripple(empty ? look.track : water, 22, false));
        if (w.bottles() < 2) {
            actions.addView(drank, half(false));
            actions.addView(refillButton("I refilled it", 0), half(true));
        } else {
            hero.addView(drank);
            for (int i = 0; i < w.bottles(); i++) {
                actions.addView(refillButton("Refilled " + WaterLog.amount(w.bottleMl(i)), i), half(i > 0));
            }
        }
        hero.addView(actions);
        if (WaterGate.canUndo(host)) hero.addView(look.button("Undo last log", v -> WaterGate.undo(host)));
        hero.addView(look.button("Daily goal: " + WaterLog.amount(w.goalMl), v -> pickGoal(w.goalMl)));
        addView(hero, look.cardLp());

        LinearLayout bottle = look.card();
        bottle.addView(look.cardTitle(w.needsRefill() ? "Time to refill " + WaterGate.bottleName(w, using)
                : "About " + WaterLog.amount(w.leftMl()) + " left in " + WaterGate.bottleName(w, using)));
        LineBar level = new LineBar(look);
        level.setColor(water);
        level.setFraction(Math.min(1f, w.leftMl() / (float) w.bottleMl()));
        LinearLayout.LayoutParams levelLp = new LinearLayout.LayoutParams(-1, look.dp(8));
        levelLp.topMargin = look.dp(14);
        bottle.addView(level, levelLp);
        int more = w.drinksLeft(), learnedFrom = w.bottlesLearned();
        bottle.addView(look.small((more == 0 ? "" : more == 1 ? "Refill after 1 more drink. " : "Refill after " + more + " more drinks. ")
                + "You drink about " + WaterLog.amount(w.drinkMl()) + " at a time"
                + (learnedFrom == 0 ? ". That is a first guess, until you have emptied " + (w.bottles() < 2 ? "one" : "this") + " bottle from full."
                : ", learnt from the last " + (learnedFrom == 1 ? "time" : learnedFrom + " times") + " you emptied it.")));
        if (empty) bottle.addView(look.button(WaterGate.NOT_EMPTY, v -> logDrink(using, true)));
        if (w.bottles() < 2) {
            bottle.addView(look.button("Bottle size: " + WaterLog.amount(w.bottleMl()), v -> askBottle(0, l -> { })));
            bottle.addView(look.button("Add a second bottle", v -> askBottle(1, l -> { })));
        } else {
            LinearLayout pick = new LinearLayout(host);
            for (int i = 0; i < w.bottles(); i++) {
                int which = i;
                TextView b = look.button(WaterLog.amount(w.bottleMl(i)), v -> editWater(l -> l.pickBottle(which, System.currentTimeMillis(),
                        LocalDate.now().toEpochDay(), LocalTime.now().getHour())));
                b.setSelected(i == using);
                b.setTextColor(i == using ? look.onAccent : look.text);
                b.setBackground(look.ripple(i == using ? water : look.track, 22, false));
                pick.addView(b, half(i > 0));
            }
            bottle.addView(pick);
            bottle.addView(look.small("The app picks the bottle you usually refill around this time. If it is wrong, tap the other one."));
            bottle.addView(look.button("Edit bottles", v -> editBottles(w)));
        }
        addView(bottle, look.cardLp());

        if (works) addView(reminderCard(w), look.cardLp());
        addView(soundCard(w), look.cardLp());

        LinearLayout week = look.card();
        week.addView(look.cardTitle("This week"));
        week.addView(look.small("The dashed line is your goal. Tap a day for its amount."));
        BarsView bars = new BarsView(look);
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
        week.addView(bars, new LinearLayout.LayoutParams(-1, look.dp(170)));
        addView(week, look.cardLp());

        LinearLayout learned = look.card();
        learned.addView(look.cardTitle("Your weekly routine"));
        LocalDate shown = routineDay == null ? LocalDate.now() : LocalDate.now().with(TemporalAdjusters.nextOrSame(routineDay));
        long shownDay = shown.toEpochDay();
        String dayName = shown.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.getDefault());
        int answers = w.learnedFrom();
        learned.addView(look.small(answers == 0 ? "The chance that you are near your bottle, for each hour of each weekday. Every hour starts at 50% and learns from your answers to the reminder and from the drinks and refills you log yourself."
                : "The chance that you are near your bottle, learnt from " + answers + (answers == 1 ? " answer or log. " : " answers and logs. ")
                + "Reminders favour hours at the dashed line, " + WaterLog.REMIND_PERCENT + "%, or above."));
        learned.addView(dayPicker(shown.getDayOfWeek()));
        String best = bestTimes(w, shownDay);
        learned.addView(look.small(best.isEmpty() ? "No best times for " + dayName + " yet." : "Best times on " + dayName + ": " + best + "."));
        BarsView hours = new BarsView(look);
        int n = WaterLog.END_HOUR - WaterLog.FIRST_HOUR;
        hours.barColor = water;
        hours.full = 100;
        hours.labels = new String[n];
        float[] chance = new float[n];
        for (int i = 0; i < n; i++) {
            chance[i] = w.nearPercent(shownDay, WaterLog.FIRST_HOUR + i);
            if (i % 4 == 0) hours.labels[i] = Look.hourLabel(WaterLog.FIRST_HOUR + i, false);
        }
        hours.tip = i -> Look.hourLabel(WaterLog.FIRST_HOUR + i, true) + "  " + Math.round(chance[i]) + "%";
        hours.setAverage(WaterLog.REMIND_PERCENT, "");
        hours.setValues(chance, false);
        hours.setContentDescription("Chance of being near the bottle for each hour of " + dayName);
        learned.addView(hours, new LinearLayout.LayoutParams(-1, look.dp(150)));
        int[] recent = w.recent();
        if (recent[1] > 1) learned.addView(look.small("You were near it in " + recent[0] + " of the last " + recent[1] + " reminders."));
        addView(learned, look.cardLp());
    }

    private View dayPicker(DayOfWeek at) {
        LinearLayout row = new LinearLayout(host);
        row.setPadding(0, look.dp(12), 0, look.dp(2));
        for (DayOfWeek d : DayOfWeek.values()) {
            TextView t = look.text(13, d == at ? look.onAccent : look.text, true);
            t.setText(d.getDisplayName(TextStyle.NARROW, Locale.getDefault()));
            t.setContentDescription(d.getDisplayName(TextStyle.FULL, Locale.getDefault()));
            t.setSelected(d == at);
            t.setGravity(android.view.Gravity.CENTER);
            t.setBackground(look.ripple(d == at ? look.water : look.track, 19, false));
            t.setOnClickListener(v -> {
                routineDay = d;
                refresh();
            });
            LayoutParams lp = new LayoutParams(0, look.dp(38), 1f);
            lp.leftMargin = lp.rightMargin = look.dp(3);
            row.addView(t, lp);
        }
        return row;
    }

    /** "9 AM to 12 PM, 4 PM to 5 PM"; empty if there are none. */
    private static String bestTimes(WaterLog w, long day) {
        StringBuilder sb = new StringBuilder();
        for (int h = WaterLog.FIRST_HOUR; h < WaterLog.END_HOUR; h++) {
            if (!w.recommended(day, h)) continue;
            int from = h;
            while (h + 1 < WaterLog.END_HOUR && w.recommended(day, h + 1)) h++;
            sb.append(sb.length() == 0 ? "" : ", ").append(Look.hourLabel(from, true)).append(" to ").append(Look.hourLabel(h + 1, true));
        }
        return sb.toString();
    }

    private View reminderCard(WaterLog w) {
        LinearLayout c = look.card();
        boolean service = WaterGate.running(), calls = WaterGate.canSeeCalls(host);
        boolean works = w.enabled && service && calls;
        c.addView(look.cardTitle(works ? "Strict reminder is on" : w.enabled ? "Strict reminder can't run" : "Strict reminder is off"));
        c.addView(look.small("When a drink is due, the screen turns on, even if the phone is locked, and stays blocked until you answer. "
                + "If you are using the phone at that moment, it covers the app you are in. Calls, ringing alarms "
                + "and the emergency dialer still work. It asks from " + Look.hourLabel(WaterLog.FIRST_HOUR, true) + " to "
                + Look.hourLabel(WaterLog.END_HOUR, true) + "."));
        if (!service) {
            String app = host.getApplicationInfo().loadLabel(host.getPackageManager()).toString();
            c.addView(look.small("First, turn on " + app + " under Accessibility. The block needs it to stay on top of other apps."
                    + (Build.VERSION.SDK_INT >= 33 ? " If Android refuses: open App info, tap ⋮ at the top, then Allow restricted settings, and try again." : "")));
            c.addView(look.button("Open Accessibility", v -> host.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
            if (Build.VERSION.SDK_INT >= 33) c.addView(look.button("Open App info", v -> openAppInfo()));
        } else if (!calls) {
            c.addView(look.button("Allow phone access, so calls come through", v -> {
                if (askedPhone && !host.shouldShowRequestPermissionRationale(android.Manifest.permission.READ_PHONE_STATE)) {
                    openAppInfo();
                    return;
                }
                askedPhone = true;
                host.requestPermissions(new String[]{android.Manifest.permission.READ_PHONE_STATE}, 2); // onResume follows the answer
            }));
        } else if (!w.enabled) {
            c.addView(look.button("Turn on", v -> {
                if (w.bottleKnown()) editWater(l -> l.enabled = true);
                else askBottle(0, l -> l.enabled = true);
            }));
        }
        if ("xiaomi".equalsIgnoreCase(Build.MANUFACTURER)) {
            c.addView(look.small("On Xiaomi, Redmi and POCO phones, also allow Autostart in App info, so it keeps working after a restart."));
        }
        if (w.enabled) c.addView(look.button("Turn off", v -> editWater(l -> l.enabled = false)));
        return c;
    }

    private View soundCard(WaterLog w) {
        LinearLayout c = look.card();
        c.addView(look.cardTitle("How to remind you"));
        c.addView(look.button("Ring: " + (w.ring ? "On" : "Off"), v -> editWater(l -> l.ring = !l.ring)));
        c.addView(look.button("Vibrate: " + (w.vibrate ? "On" : "Off"), v -> editWater(l -> l.vibrate = !l.vibrate)));
        c.addView(look.small("Ring repeats your notification sound until you answer, for up to 30 seconds. Silent mode keeps it quiet."));
        return c;
    }

    private void openAppInfo() {
        host.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + host.getPackageName())));
    }

    private boolean askedPhone; // a second refusal makes Android stop showing the question

    private void pickGoal(int now) {
        String[] names = new String[GOALS.length];
        int at = -1;
        for (int i = 0; i < GOALS.length; i++) {
            names[i] = WaterLog.amount(GOALS[i]);
            if (GOALS[i] == now) at = i;
        }
        new android.app.AlertDialog.Builder(host).setTitle("Daily goal")
                .setSingleChoiceItems(names, at, (d, i) -> {
                    editWater(l -> l.goalMl = GOALS[i]);
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private LayoutParams half(boolean right) {
        LayoutParams lp = new LayoutParams(0, -2, 1f);
        lp.topMargin = look.dp(14);
        if (right) lp.leftMargin = look.dp(10);
        return lp;
    }

    private TextView refillButton(String label, int which) {
        TextView b = look.button(label, v -> {
            WaterLog l = WaterGate.load(host);
            String before = l.encode();
            long now = System.currentTimeMillis(), day = LocalDate.now().toEpochDay();
            int hour = LocalTime.now().getHour();
            l.pickBottle(which, now, day, hour);
            l.logRefill(now, day, hour);
            WaterGate.saveLogged(host, before, l);
        });
        b.setTextColor(look.text);
        b.setBackground(look.ripple(look.track, 22, false));
        return b;
    }

    private void editBottles(WaterLog w) {
        String a = WaterLog.amount(w.bottleMl(0)), b = WaterLog.amount(w.bottleMl(1));
        new android.app.AlertDialog.Builder(host).setTitle("Edit bottles")
                .setItems(new String[]{"Change the size of " + a, "Change the size of " + b, "Remove " + a, "Remove " + b}, (d, i) -> {
                    if (i < 2) askBottle(i, l -> { });
                    else editWater(l -> l.removeBottle(i - 2));
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** Asks for the size of a bottle, saves it and then does the rest. */
    private void askBottle(int which, java.util.function.Consumer<WaterLog> then) {
        android.widget.EditText in = new android.widget.EditText(host);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setHint("For example 1000");
        FrameLayout box = new FrameLayout(host);
        box.setPadding(look.dp(22), look.dp(4), look.dp(22), 0);
        box.addView(in);
        new android.app.AlertDialog.Builder(host).setTitle(which == 0 ? "How much does your bottle hold, in ml?" : "How much does the second bottle hold, in ml?")
                .setMessage("It is printed on most bottles. 1 litre is 1000 ml.")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, button) -> {
                    int ml;
                    try {
                        ml = Integer.parseInt(in.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        ml = 0;
                    }
                    int size = ml;
                    if (!WaterGate.load(host).sizeFits(which, size)) {
                        Toast.makeText(host, "Enter " + WaterLog.MIN_BOTTLE_ML + " to " + WaterLog.MAX_BOTTLE_ML
                                + " ml, and not the size of your other bottle", Toast.LENGTH_LONG).show();
                        return;
                    }
                    editWater(l -> {
                        l.setBottle(which, size);
                        then.accept(l);
                    });
                }).show();
    }
}
