package com.ab.pocospotlight.water;

import com.ab.pocospotlight.ui.BarsView;
import com.ab.pocospotlight.ui.LineBar;
import com.ab.pocospotlight.ui.Look;
import com.ab.pocospotlight.ui.RingView;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Progress, bottle, reminder switch and what was learned. Shown by Spotlight's Water tab and by the Water app. */
public final class WaterPane extends LinearLayout {

    private static final int DAYS = 7;
    private static final int[] GOALS = {1500, 2000, 2500, 3000, 3500, 4000};
    private static final int[] GAPS = {0, 30, 45, 60, 90, 120, 180}; // minutes
    private static final String[] STYLES = {"Strict block", "Block with a Later button", "Notification"}; // as in WaterLog.Style
    private static final String NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";

    private final Activity host;
    private final Look look;

    public WaterPane(Activity host, Look look) {
        super(host);
        this.host = host;
        this.look = look;
        setOrientation(VERTICAL);
    }

    // Also follows answers given on the block or the notification while this screen is open.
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

    /** Reads the log again and rebuilds the cards. */
    public void refresh() {
        WaterLog w = WaterGate.load(host);
        int water = look.water;
        long today = LocalDate.now().toEpochDay();
        removeAllViews();
        boolean works = w.enabled && WaterGate.running() && WaterGate.allowed(host, w);
        if (!works) addView(reminderCard(w), look.cardLp()); // setting up comes first

        LinearLayout hero = look.card();
        RingView progress = new RingView(look);
        int ml = w.ml(today);
        progress.setCenter(WaterLog.amount(ml), "of " + WaterLog.amount(w.goalMl), "");
        progress.setData(new float[]{Math.min(1f, ml / (float) w.goalMl)}, new int[]{water}, false);
        progress.setContentDescription(WaterLog.amount(ml) + " of " + WaterLog.amount(w.goalMl) + " today");
        hero.addView(progress, new LinearLayout.LayoutParams(-1, look.dp(216)));
        LinearLayout actions = new LinearLayout(host);
        TextView drank = look.button("I drank", v -> editWater(l -> l.drink(System.currentTimeMillis(), LocalDate.now().toEpochDay())));
        drank.setTextColor(look.onAccent);
        drank.setBackground(look.ripple(water, 22, false));
        TextView refilled = look.button("I refilled it", v -> editWater(WaterLog::refill));
        refilled.setTextColor(look.text);
        refilled.setBackground(look.ripple(look.track, 22, false));
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1f), right = new LinearLayout.LayoutParams(0, -2, 1f);
        left.topMargin = right.topMargin = look.dp(14);
        left.rightMargin = look.dp(10);
        actions.addView(drank, left);
        actions.addView(refilled, right);
        hero.addView(actions);
        hero.addView(look.button("Daily goal: " + WaterLog.amount(w.goalMl), v -> pickGoal(w.goalMl)));
        addView(hero, look.cardLp());

        LinearLayout bottle = look.card();
        bottle.addView(look.cardTitle(w.needsRefill() ? "Time to refill the bottle" : "About " + WaterLog.amount(w.leftMl()) + " left in the bottle"));
        LineBar level = new LineBar(look);
        level.setColor(water);
        level.setFraction(Math.min(1f, w.leftMl() / (float) w.bottleMl()));
        LinearLayout.LayoutParams levelLp = new LinearLayout.LayoutParams(-1, look.dp(8));
        levelLp.topMargin = look.dp(14);
        bottle.addView(level, levelLp);
        int more = w.drinksLeft(), learnedFrom = w.bottlesLearned();
        bottle.addView(look.small((more == 0 ? "" : more == 1 ? "Refill after 1 more drink. " : "Refill after " + more + " more drinks. ")
                + "You drink about " + WaterLog.amount(w.drinkMl()) + " at a time"
                + (learnedFrom == 0 ? ". That is a first guess, until you have emptied one bottle from full."
                : ", learnt from your last " + (learnedFrom == 1 ? "bottle." : learnedFrom + " bottles."))));
        bottle.addView(look.button("Bottle size: " + WaterLog.amount(w.bottleMl()), v -> askBottle(WaterLog::setBottle)));
        addView(bottle, look.cardLp());

        if (works) addView(reminderCard(w), look.cardLp());
        addView(settingsCard(w), look.cardLp());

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
        learned.addView(look.cardTitle("When you are near your bottle"));
        int answers = w.answers();
        learned.addView(look.small(answers == 0 ? "Every hour starts at 50% and learns from your answers to the reminder."
                : "Chance for each hour, learnt from " + answers + (answers == 1 ? " answer. " : " answers. ")
                + "Reminders favour hours at the dashed line, " + WaterLog.REMIND_PERCENT + "%, or above."));
        BarsView hours = new BarsView(look);
        int first = w.startHour(), n = w.endHour() - first;
        hours.barColor = water;
        hours.full = 100;
        hours.labels = new String[n];
        float[] chance = new float[n];
        for (int i = 0; i < n; i++) {
            chance[i] = w.nearPercent(first + i);
            if (i % 4 == 0) hours.labels[i] = Look.hourLabel(first + i, false);
        }
        hours.tip = i -> hour(first + i) + "  " + Math.round(chance[i]) + "%";
        hours.setAverage(WaterLog.REMIND_PERCENT, "");
        hours.setValues(chance, false);
        hours.setContentDescription("Chance of being near the bottle for each hour");
        learned.addView(hours, new LinearLayout.LayoutParams(-1, look.dp(150)));
        int[] recent = w.recent();
        if (recent[1] > 1) learned.addView(look.small("You were near it in " + recent[0] + " of the last " + recent[1] + " reminders."));
        addView(learned, look.cardLp());
    }

    private View reminderCard(WaterLog w) {
        LinearLayout c = look.card();
        boolean service = WaterGate.running(), allowed = WaterGate.allowed(host, w), notify = w.style == WaterLog.Style.NOTIFY;
        c.addView(look.cardTitle(!w.enabled ? "Reminder is off" : service && allowed ? "Reminder is on" : "Reminder can't run"));
        c.addView(look.small((notify ? "When a drink is due, a notification appears after you unlock the phone. Swipe it away to be reminded 10 minutes later."
                : "When a drink is due, the phone is blocked after you unlock it until you answer"
                + (w.style == WaterLog.Style.LATER ? " or ask for 10 more minutes" : "")
                + ". Calls, ringing alarms and the emergency dialer still work.")));
        if (!service) {
            String app = host.getApplicationInfo().loadLabel(host.getPackageManager()).toString();
            c.addView(look.small("First, turn on " + app + " under Accessibility. The reminder needs it to "
                    + (notify ? "keep running." : "stay on top of other apps.")
                    + (Build.VERSION.SDK_INT >= 33 ? " If Android refuses: open App info, tap ⋮ at the top, then Allow restricted settings, and try again." : "")));
            c.addView(look.button("Open Accessibility", v -> host.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
            if (Build.VERSION.SDK_INT >= 33) c.addView(look.button("Open App info", v -> openAppInfo()));
        } else if (!allowed && notify) {
            c.addView(look.button("Allow notifications", v -> {
                if (Build.VERSION.SDK_INT >= 33 && host.checkSelfPermission(NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    askFor(NOTIFICATIONS);
                } else {
                    host.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, host.getPackageName()));
                }
            }));
        } else if (!allowed) {
            c.addView(look.button("Allow phone access, so calls come through", v -> askFor(android.Manifest.permission.READ_PHONE_STATE)));
        } else if (!w.enabled) {
            c.addView(look.button("Turn on", v -> {
                if (w.bottleKnown()) editWater(l -> l.enabled = true);
                else askBottle((l, ml) -> {
                    l.setBottle(ml);
                    l.enabled = true;
                });
            }));
        }
        if ("xiaomi".equalsIgnoreCase(Build.MANUFACTURER)) {
            c.addView(look.small("On Xiaomi, Redmi and POCO phones, also allow Autostart in App info, so it keeps working after a restart."));
        }
        if (w.enabled) c.addView(look.button("Turn off", v -> editWater(l -> l.enabled = false)));
        return c;
    }

    private View settingsCard(WaterLog w) {
        LinearLayout c = look.card();
        c.addView(look.cardTitle("How to remind you"));
        c.addView(look.button("Style: " + STYLES[w.style.ordinal()], v -> pick("Style", STYLES, w.style.ordinal(),
                (l, i) -> l.style = WaterLog.Style.values()[i])));
        int start = w.startHour(), end = w.endHour();
        c.addView(look.button("From: " + hour(start), v -> pick("Remind me from", hours(0, end - 1), start,
                (l, i) -> l.setHours(i, l.endHour()))));
        c.addView(look.button("Until: " + hour(end), v -> pick("Remind me until", hours(start + 1, 24), end - start - 1,
                (l, i) -> l.setHours(l.startHour(), start + 1 + i))));
        String[] gaps = new String[GAPS.length];
        int at = 0;
        for (int i = 0; i < GAPS.length; i++) {
            gaps[i] = GAPS[i] == 0 ? "Automatic, from your goal" : GAPS[i] == 60 ? "Every hour" : "Every " + minutes(GAPS[i]);
            if (GAPS[i] == w.gapMinutes()) at = i;
        }
        int gap = at;
        c.addView(look.button("How often: " + (w.gapMinutes() == 0 ? "Automatic, about every " + minutes(Math.round(w.gapMs() / 60_000f))
                : gaps[gap]), v -> pick("How often", gaps, gap, (l, i) -> l.setGapMinutes(GAPS[i]))));
        c.addView(look.button("Ring: " + (w.ring ? "On" : "Off"), v -> editWater(l -> l.ring = !l.ring)));
        c.addView(look.button("Vibrate: " + (w.vibrate ? "On" : "Off"), v -> editWater(l -> l.vibrate = !l.vibrate)));
        c.addView(look.small((w.ring ? "It repeats your notification sound until you answer, for up to 30 seconds. Silent mode keeps it quiet. " : "")
                + "The time counts from your last drink, and the reminder comes at the next unlock after that. "
                + "It still skips hours when you are usually away from your bottle."));
        return c;
    }

    private static String hour(int h) {
        return Look.hourLabel(h % 24, true);
    }

    private static String[] hours(int first, int last) {
        String[] names = new String[last - first + 1];
        for (int i = 0; i < names.length; i++) names[i] = hour(first + i);
        return names;
    }

    /** "45 minutes", "1 hour", "1 h 30 min". */
    private static String minutes(int m) {
        if (m < 60) return m + " minutes";
        if (m % 60 != 0) return m / 60 + " h " + m % 60 + " min";
        return m == 60 ? "1 hour" : m / 60 + " hours";
    }

    private void askFor(String permission) {
        if (asked.contains(permission) && !host.shouldShowRequestPermissionRationale(permission)) {
            openAppInfo();
            return;
        }
        asked.add(permission);
        host.requestPermissions(new String[]{permission}, 2); // onResume follows the answer
    }

    private void openAppInfo() {
        host.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + host.getPackageName())));
    }

    private final java.util.Set<String> asked = new java.util.HashSet<>(); // a second refusal makes Android stop showing the question

    private void pickGoal(int now) {
        String[] names = new String[GOALS.length];
        int at = -1;
        for (int i = 0; i < GOALS.length; i++) {
            names[i] = WaterLog.amount(GOALS[i]);
            if (GOALS[i] == now) at = i;
        }
        pick("Daily goal", names, at, (l, i) -> l.goalMl = GOALS[i]);
    }

    private void pick(String title, String[] names, int at, java.util.function.ObjIntConsumer<WaterLog> set) {
        new android.app.AlertDialog.Builder(host).setTitle(title)
                .setSingleChoiceItems(names, at, (d, i) -> {
                    editWater(l -> set.accept(l, i));
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void askBottle(java.util.function.ObjIntConsumer<WaterLog> set) {
        android.widget.EditText in = new android.widget.EditText(host);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setHint("For example 1000");
        FrameLayout box = new FrameLayout(host);
        box.setPadding(look.dp(22), look.dp(4), look.dp(22), 0);
        box.addView(in);
        new android.app.AlertDialog.Builder(host).setTitle("How much does your bottle hold, in ml?")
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
                        Toast.makeText(host, "Enter " + WaterLog.MIN_BOTTLE_ML + " to " + WaterLog.MAX_BOTTLE_ML + " ml",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    int size = ml;
                    editWater(l -> set.accept(l, size));
                }).show();
    }
}
