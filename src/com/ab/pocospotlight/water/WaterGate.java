package com.ab.pocospotlight.water;

import com.ab.pocospotlight.R;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telecom.TelecomManager;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The water reminder: a full-screen block that only an answer removes. An alarm (WaterAlarm) shows it when a drink is
 * due, on a locked phone or over the app in use, and an unanswered one comes back when the screen turns on. Main thread only.
 * Needs the accessibility service, whose windows stay on top of every app; calls, ringing alarms and the emergency
 * dialer still come through (BlockRules).
 */
public final class WaterGate {

    private static final String PREFS = "spotlight_prefs";
    static final String KEY = "water_log";
    static final String NOT_EMPTY = "It wasn't empty, I drank";
    private static final String UNDO_TO = "water_undo_to", UNDO_FROM = "water_undo_from"; // the log before and after the latest entry
    private static final String TAG = "Water";
    private static final long BUSY_MS = 10 * 60_000L; // a reminder that falls in a call tries again after this
    private static final long SETTLE_MS = 1000L; // a tap this soon was meant for the app that the block just covered
    private static final long TICK_MS = 500L; // only while the block is up and the screen is on

    private static WaterGate active;
    private static Runnable saved;
    private static Context service; // the accessibility service while it runs

    /**
     * An unanswered question comes back over the lock screen, without ringing again: the screen also turns on for
     * notifications. Back on before the phone locked itself counts as an unlock, because none follows.
     */
    private static final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            boolean unlocked = inUse(c);
            if (!unlocked && !load(c).waiting(LocalDate.now().toEpochDay())) return;
            check(unlocked);
        }
    };

    public static WaterLog load(Context ctx) {
        WaterLog w = WaterLog.decode(prefs(ctx).getString(KEY, null));
        w.guessBottle(System.currentTimeMillis(), LocalDate.now().toEpochDay(), LocalTime.now().getHour());
        return w;
    }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Runs on the caller's thread after every save. */
    public static void onSave(Runnable r) {
        saved = r;
    }

    public static void save(Context ctx, WaterLog w) {
        prefs(ctx).edit().putString(KEY, w.encode()).apply();
        WaterAlarm.plan(ctx, w);
        if (saved != null) saved.run();
    }

    /** Saves a drink, a refill or an answer so that undo() can take it back. */
    static void saveLogged(Context ctx, String before, WaterLog w) {
        prefs(ctx).edit().putString(UNDO_TO, before).putString(UNDO_FROM, w.encode()).apply();
        save(ctx, w);
    }

    /** Only while nothing else has changed since, so that undoing never loses a setting or a newer question. */
    static boolean canUndo(Context ctx) {
        String from = prefs(ctx).getString(UNDO_FROM, null);
        return from != null && from.equals(prefs(ctx).getString(KEY, null));
    }

    static void undo(Context ctx) {
        if (!canUndo(ctx)) return;
        WaterLog w = WaterLog.decode(prefs(ctx).getString(UNDO_TO, null));
        prefs(ctx).edit().remove(UNDO_TO).remove(UNDO_FROM).apply();
        save(ctx, w);
    }

    public static boolean canSeeCalls(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Logs one drink without opening anything. Returns the message for the user. */
    public static String logDrink(Context ctx) {
        WaterLog w = load(ctx);
        String before = w.encode();
        long day = LocalDate.now().toEpochDay();
        int ml = w.drinkMl();
        WaterLog.Logged result = w.logDrink(System.currentTimeMillis(), day, LocalTime.now().getHour(), false);
        if (result != WaterLog.Logged.COUNTED) return refusal(w, result);
        saveLogged(ctx, before, w);
        return "Logged " + WaterLog.amount(ml) + ". " + WaterLog.amount(w.ml(day)) + " of " + WaterLog.amount(w.goalMl) + " today."
                + (w.needsRefill() ? " Time to refill." : "");
    }

    /** Why a drink was not logged. */
    static String refusal(WaterLog w, WaterLog.Logged result) {
        return result == WaterLog.Logged.REPEATED ? "You logged a drink less than a minute ago, so this one is not counted."
                : "Not logged: " + bottleName(w, w.using()) + " is empty. Log the refill first.";
    }

    /** "the bottle", or "the 500 ml bottle" if there are two. */
    static String bottleName(WaterLog w, int which) {
        return w.bottles() < 2 ? "the bottle" : "the " + WaterLog.amount(w.bottleMl(which)) + " bottle";
    }

    /** Whether the block can appear at all. */
    static boolean running() {
        return service != null;
    }

    /** The accessibility service started, which also happens after a phone restart or a crash. */
    public static void attach(Context accessibilityService) {
        if (service == null) accessibilityService.registerReceiver(screenOn, new IntentFilter(Intent.ACTION_SCREEN_ON));
        service = accessibilityService;
        if (inUse(service)) check();
        else WaterAlarm.plan(service, load(service));
    }

    private static boolean inUse(Context ctx) {
        return ctx.getSystemService(PowerManager.class).isInteractive() && !ctx.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    public static void detach() {
        if (active != null) active.close();
        if (service != null) {
            WaterAlarm.cancel(service);
            service.unregisterReceiver(screenOn);
        }
        service = null;
    }

    public static void onWindow(CharSequence pkg) {
        if (active == null || pkg == null) return;
        String p = pkg.toString();
        // A volume bar or heads-up notification over the emergency dialer doesn't mean the user left it.
        if (!p.equals(active.ctx.getPackageName()) && !p.equals("com.android.systemui")) active.rules.onWindow(p);
    }

    /** Blocks the phone if a drink is due. Called when it is unlocked, and by the alarm. */
    public static void check() {
        check(true);
    }

    private static void check(boolean mayRing) {
        Context ctx = service;
        if (ctx == null || active != null || !canSeeCalls(ctx)) return; // blind to calls: never risk covering one
        WaterLog w = load(ctx);
        if (!w.enabled || !w.due(System.currentTimeMillis(), LocalDate.now().toEpochDay(), LocalTime.now().getHour())) {
            WaterAlarm.plan(ctx, w);
            return;
        }
        save(ctx, w); // the question is now pending: locking the phone doesn't clear it
        active = new WaterGate(ctx, w);
        if (!mayRing) active.sound = null;
        active.tick.run();
    }

    /** A drink is due, whether the phone is locked or in use. Only a call or a ringing alarm postpones it. */
    static void onAlarm() {
        Context ctx = service;
        if (ctx == null || active != null) return;
        if (callOrAlarm(ctx)) {
            WaterAlarm.set(ctx, System.currentTimeMillis() + BUSY_MS);
            return;
        }
        check();
        if (active != null) active.wakeScreen();
    }

    // ---------------------------------------------------------------- one block, until an answer or screen off

    private final Context ctx;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BlockRules rules = new BlockRules();
    private final View view;
    private boolean shown;
    private long shownAt;
    private PowerManager.WakeLock screen; // keeps it on while the reminder may ring
    private WaterLog sound; // its ring and vibration start once, when the block first shows

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            show(rules.visible(callOrAlarm(ctx), SystemClock.elapsedRealtime()));
            if (active == WaterGate.this) main.postDelayed(this, TICK_MS);
        }
    };

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            close(); // it comes back when the screen turns on
        }
    };

    private WaterGate(Context ctx, WaterLog w) {
        this.ctx = ctx;
        wm = ctx.getSystemService(WindowManager.class);
        sound = w;
        view = blockView(ctx, w, this::answer, v -> openEmergencyDialer());
        ctx.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    }

    private void answer(WaterLog.Answer a, int bottle, boolean picked) {
        if (active != this || SystemClock.elapsedRealtime() - shownAt < SETTLE_MS) return;
        WaterLog w = load(ctx);
        String before = w.encode();
        long now = System.currentTimeMillis(), day = LocalDate.now().toEpochDay();
        int hour = LocalTime.now().getHour();
        if (picked) w.pickBottle(bottle, now, day, hour);
        else w.use(bottle);
        w.answer(a, now, day, hour);
        saveLogged(ctx, before, w);
        close();
    }

    private void close() {
        if (active != this) return;
        active = null;
        main.removeCallbacks(tick);
        show(false);
        if (screen != null && screen.isHeld()) screen.release();
        ctx.unregisterReceiver(screenOff);
    }

    @SuppressWarnings("deprecation") // the only way to wake the screen without an activity
    private void wakeScreen() {
        screen = ctx.getSystemService(PowerManager.class).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "water:reminder");
        screen.acquire(WaterSound.RING_MS);
    }

    private void show(boolean on) {
        if (on == shown) return;
        try {
            if (on) wm.addView(view, params());
            else wm.removeViewImmediate(view);
            shown = on;
            if (on) shownAt = SystemClock.elapsedRealtime();
            if (!on) WaterSound.stop();
            else if (sound != null) WaterSound.start(ctx, sound);
            if (on) sound = null;
        } catch (RuntimeException e) {
            Log.e(TAG, on ? "block could not be shown" : "block could not be removed", e);
        }
    }

    private static WindowManager.LayoutParams params() {
        // Focusable, so the Back key comes here and not to the app behind.
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE);
        lp.setTitle("Water reminder");
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    static boolean callOrAlarm(Context ctx) {
        try {
            TelecomManager tm = ctx.getSystemService(TelecomManager.class);
            if (tm != null && tm.isInCall()) return true; // ringing counts, also when silenced
            AudioManager am = ctx.getSystemService(AudioManager.class);
            if (am == null) return false;
            if (am.getMode() != AudioManager.MODE_NORMAL) return true; // internet calls
            for (AudioPlaybackConfiguration c : am.getActivePlaybackConfigurations()) {
                int usage = c.getAudioAttributes().getUsage();
                if (usage == AudioAttributes.USAGE_ALARM || usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE) return true;
            }
            return false;
        } catch (RuntimeException e) {
            Log.e(TAG, "call check failed", e);
            return true; // can't tell: never cover a call
        }
    }

    private void openEmergencyDialer() {
        TelecomManager tm = ctx.getSystemService(TelecomManager.class);
        Intent[] ways = {new Intent("com.android.phone.EmergencyDialer.DIAL"),
                new Intent(Intent.ACTION_DIAL, Uri.parse("tel:112")).setPackage(tm == null ? null : tm.getDefaultDialerPackage())};
        for (Intent i : ways) {
            ResolveInfo ri = ctx.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri == null) continue;
            try {
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            } catch (RuntimeException e) {
                Log.e(TAG, "emergency dialer did not open", e);
                continue;
            }
            rules.emergencyOpened(ri.activityInfo.packageName, SystemClock.elapsedRealtime());
            show(false);
            return;
        }
    }

    // ---------------------------------------------------------------- the block's screen

    interface OnAnswer {
        /** @param picked the user said that it is this bottle; otherwise it was the guess on the screen */
        void answer(WaterLog.Answer a, int bottle, boolean picked);
    }

    static View blockView(Context ctx, WaterLog w, OnAnswer onAnswer, View.OnClickListener emergency) {
        ScrollView root = new ScrollView(ctx) { // scrolls with a large font or in landscape
            @Override
            public boolean dispatchKeyEvent(KeyEvent e) {
                return e.getKeyCode() == KeyEvent.KEYCODE_BACK || super.dispatchKeyEvent(e);
            }
        };
        root.setFillViewport(true);
        root.setBackgroundColor(ctx.getColor(R.color.sp_bg));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(ctx, 28), dp(ctx, 56), dp(ctx, 28), dp(ctx, 48));
        root.addView(col, new ViewGroup.LayoutParams(-1, -2));
        fill(col, w, false, onAnswer, emergency);
        return root;
    }

    /** @param picked the user chose the bottle in use on this screen */
    private static void fill(LinearLayout col, WaterLog w, boolean picked, OnAnswer onAnswer, View.OnClickListener emergency) {
        Context ctx = col.getContext();
        int text = ctx.getColor(R.color.sp_text), text2 = ctx.getColor(R.color.sp_text_secondary), water = ctx.getColor(R.color.sp_water);
        int track = ctx.getColor(R.color.wb_track), onAccent = ctx.getColor(R.color.wb_on_accent);
        boolean empty = w.needsRefill(), two = w.bottles() > 1;
        int using = w.using();
        col.removeAllViews();

        ImageView icon = new ImageView(ctx);
        icon.setImageResource(R.drawable.ic_water);
        icon.setImageTintList(ColorStateList.valueOf(water));
        col.addView(icon, new LinearLayout.LayoutParams(dp(ctx, 72), dp(ctx, 72)));

        TextView title = label(ctx, empty ? "Refill your bottle" : "Time to drink", 30, text, true);
        title.setPadding(0, dp(ctx, 20), 0, dp(ctx, 8));
        col.addView(title);
        String today = WaterLog.amount(w.ml(LocalDate.now().toEpochDay())) + " of " + WaterLog.amount(w.goalMl) + " today.", name = bottleName(w, using);
        col.addView(label(ctx, today + (empty ? "\n" + Character.toUpperCase(name.charAt(0)) + name.substring(1) + " should be empty by now."
                : "\nAbout " + WaterLog.amount(w.leftMl()) + " left in " + name + "."), 16, text2, false));
        if (two) {
            TextView which = label(ctx, "Which bottle are you using?", 14, text2, false);
            which.setPadding(0, dp(ctx, 24), 0, dp(ctx, 8));
            col.addView(which);
            LinearLayout toggle = new LinearLayout(ctx);
            toggle.setBackground(pill(ctx, track));
            toggle.setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
            for (int i = 0; i < w.bottles(); i++) {
                int bottle = i;
                boolean on = i == using;
                TextView side = label(ctx, WaterLog.amount(w.bottleMl(i)), 17, on ? onAccent : text, true);
                side.setPadding(0, dp(ctx, 12), 0, dp(ctx, 12));
                if (on) side.setBackground(pill(ctx, water));
                side.setSelected(on);
                side.setContentDescription(bottleName(w, i) + (on ? ", in use" : ""));
                side.setOnClickListener(v -> {
                    w.use(bottle);
                    fill(col, w, true, onAnswer, emergency);
                });
                toggle.addView(side, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            col.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
        }

        List<TextView> order = new ArrayList<>();
        TextView drank = action(ctx, empty ? NOT_EMPTY : "I drank", empty ? track : water, empty ? text : onAccent);
        drank.setOnClickListener(v -> onAnswer.answer(WaterLog.Answer.DRANK, using, picked));
        order.add(drank);
        TextView refilled = action(ctx, "I refilled it and drank", empty ? water : track, empty ? onAccent : text);
        refilled.setOnClickListener(v -> onAnswer.answer(WaterLog.Answer.REFILLED, using, true));
        order.add(empty ? 0 : 1, refilled);
        TextView away = action(ctx, "I'm not near it", track, text);
        away.setOnClickListener(v -> onAnswer.answer(WaterLog.Answer.NOT_NEAR, using, picked));
        order.add(away);
        for (int i = 0; i < order.size(); i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(ctx, i > 0 ? 12 : two ? 20 : 40);
            col.addView(order.get(i), lp);
        }

        TextView call = label(ctx, "Emergency call", 15, text2, true);
        call.setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 14));
        call.setOnClickListener(emergency);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(ctx, 28);
        col.addView(call, lp);
    }

    private static TextView action(Context ctx, String s, int fill, int color) {
        TextView t = label(ctx, s, 17, color, true);
        t.setPadding(dp(ctx, 16), dp(ctx, 16), dp(ctx, 16), dp(ctx, 16));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ctx.getColor(R.color.sp_fg_22)), pill(ctx, fill), null));
        return t;
    }

    private static GradientDrawable pill(Context ctx, int fill) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(dp(ctx, 28));
        return bg;
    }

    private static TextView label(Context ctx, String s, float sp, int color, boolean medium) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
