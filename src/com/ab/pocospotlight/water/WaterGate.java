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
import android.os.VibrationEffect;
import android.os.Vibrator;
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

/**
 * The water reminder: a full-screen block that only an answer removes, or a notification (WaterNotice) if the user
 * chose that. It is checked when the phone is unlocked, so it never wakes the phone. Main thread only. Needs the accessibility service, whose windows stay on top of
 * every app; calls, ringing alarms and the emergency dialer still come through (BlockRules).
 */
public final class WaterGate {

    private static final String PREFS = "spotlight_prefs";
    static final String KEY = "water_log";
    private static final String TAG = "Water";
    private static final long TICK_MS = 500L; // only while the block is up and the screen is on

    private static WaterGate active;
    private static Context service; // the accessibility service while it runs
    private static Intent screen;   // opens the progress screen
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable LATER = WaterGate::checkIfUnlocked;

    public static WaterLog load(Context ctx) {
        return WaterLog.decode(prefs(ctx).getString(KEY, null));
    }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void save(Context ctx, WaterLog w) {
        prefs(ctx).edit().putString(KEY, w.encode()).apply();
        if (!w.enabled || !w.pending() || w.style != WaterLog.Style.NOTIFY) WaterNotice.cancel(ctx);
    }

    public static boolean canSeeCalls(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Whether the chosen way of asking is allowed: a block needs to see calls, so it never covers one. */
    static boolean allowed(Context ctx, WaterLog w) {
        return w.style == WaterLog.Style.NOTIFY ? WaterNotice.allowed(ctx) : canSeeCalls(ctx);
    }

    /** Whether it can ask at all. */
    static boolean running() {
        return service != null;
    }

    /** The accessibility service started, which also happens after a phone restart or a crash. */
    public static void attach(Context accessibilityService, Intent progressScreen) {
        service = accessibilityService;
        screen = progressScreen;
        checkIfUnlocked();
    }

    private static void checkIfUnlocked() {
        if (service == null) return;
        KeyguardManager km = service.getSystemService(KeyguardManager.class);
        PowerManager pm = service.getSystemService(PowerManager.class);
        if (pm != null && pm.isInteractive() && km != null && !km.isKeyguardLocked()) check();
    }

    public static void detach() {
        if (active != null) active.close();
        MAIN.removeCallbacks(LATER);
        service = null;
    }

    public static void onWindow(CharSequence pkg) {
        if (active == null || pkg == null) return;
        String p = pkg.toString();
        // A volume bar or heads-up notification over the emergency dialer doesn't mean the user left it.
        if (!p.equals(active.ctx.getPackageName()) && !p.equals("com.android.systemui")) active.rules.onWindow(p);
    }

    /** The phone was just unlocked. */
    public static void check() {
        Context ctx = service;
        if (ctx == null || active != null) return;
        WaterLog w = load(ctx);
        if (!w.enabled || !allowed(ctx, w) || !w.due(System.currentTimeMillis(), LocalDate.now().toEpochDay(), LocalTime.now().getHour())) return;
        save(ctx, w); // the question is now pending: locking the phone doesn't clear it
        if (w.style == WaterLog.Style.NOTIFY) {
            if (WaterNotice.post(ctx, w, screen) && w.vibrate) vibrate(ctx);
            return;
        }
        active = new WaterGate(ctx, w);
        active.tick.run();
    }

    static void answer(Context ctx, WaterLog.Answer a) {
        WaterLog w = load(ctx);
        if (!w.pending()) return; // already answered in the app
        w.answer(a, System.currentTimeMillis(), LocalDate.now().toEpochDay(), LocalTime.now().getHour());
        save(ctx, w);
        if (a != WaterLog.Answer.LATER) return;
        // For a phone that stays in use. This clock stops while the phone sleeps; then the next unlock asks.
        MAIN.removeCallbacks(LATER);
        MAIN.postDelayed(LATER, WaterLog.LATER_MS);
    }

    private static void vibrate(Context ctx) {
        Vibrator v = ctx.getSystemService(Vibrator.class);
        if (v == null || !v.hasVibrator()) return;
        // Marked as a notification, so Do Not Disturb applies and Android allows it from the background.
        v.vibrate(VibrationEffect.createWaveform(new long[]{0, 200, 150, 200}, -1),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
    }

    // ---------------------------------------------------------------- one block, from unlock to answer or screen off

    private final Context ctx;
    private final WindowManager wm;
    private final BlockRules rules = new BlockRules();
    private final View view;
    private boolean shown;
    private boolean vibrate; // once, when the block first shows

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            show(rules.visible(callOrAlarm(), SystemClock.elapsedRealtime()));
            if (active == WaterGate.this) MAIN.postDelayed(this, TICK_MS);
        }
    };

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            close(); // the next unlock brings it back
        }
    };

    private WaterGate(Context ctx, WaterLog w) {
        this.ctx = ctx;
        wm = ctx.getSystemService(WindowManager.class);
        vibrate = w.vibrate;
        view = blockView(ctx, w, this::answer, v -> openEmergencyDialer());
        ctx.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    }

    private void answer(WaterLog.Answer a) {
        if (active != this) return;
        answer(ctx, a);
        close();
    }

    private void close() {
        if (active != this) return;
        active = null;
        MAIN.removeCallbacks(tick);
        show(false);
        ctx.unregisterReceiver(screenOff);
    }

    private void show(boolean on) {
        if (on == shown) return;
        try {
            if (on) wm.addView(view, params());
            else wm.removeViewImmediate(view);
            shown = on;
            if (on && vibrate) vibrate(ctx);
            if (on) vibrate = false;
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

    private boolean callOrAlarm() {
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
        void answer(WaterLog.Answer a);
    }

    static String title(WaterLog w) {
        return w.needsRefill() ? "Refill your bottle" : "Time to drink";
    }

    static String status(WaterLog w) {
        return WaterLog.amount(w.ml(LocalDate.now().toEpochDay())) + " of " + WaterLog.amount(w.goalMl) + " today.\n"
                + (w.needsRefill() ? "The bottle should be empty by now."
                : "About " + WaterLog.amount(w.leftMl()) + " left in the bottle.");
    }

    static View blockView(Context ctx, WaterLog w, OnAnswer onAnswer, View.OnClickListener emergency) {
        int bg = ctx.getColor(R.color.sp_bg), text = ctx.getColor(R.color.sp_text);
        int text2 = ctx.getColor(R.color.sp_text_secondary), water = ctx.getColor(R.color.wb_c2);
        int track = ctx.getColor(R.color.wb_track), onAccent = ctx.getColor(R.color.wb_on_accent);
        boolean empty = w.needsRefill();

        ScrollView root = new ScrollView(ctx) { // scrolls with a large font or in landscape
            @Override
            public boolean dispatchKeyEvent(KeyEvent e) {
                return e.getKeyCode() == KeyEvent.KEYCODE_BACK || super.dispatchKeyEvent(e);
            }
        };
        root.setFillViewport(true);
        root.setBackgroundColor(bg);
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(ctx, 28), dp(ctx, 56), dp(ctx, 28), dp(ctx, 48));
        root.addView(col, new ViewGroup.LayoutParams(-1, -2));

        ImageView icon = new ImageView(ctx);
        icon.setImageResource(R.drawable.ic_water);
        icon.setImageTintList(ColorStateList.valueOf(water));
        col.addView(icon, new LinearLayout.LayoutParams(dp(ctx, 72), dp(ctx, 72)));

        TextView title = label(ctx, title(w), 30, text, true);
        title.setPadding(0, dp(ctx, 20), 0, dp(ctx, 8));
        col.addView(title);
        col.addView(label(ctx, status(w), 16, text2, false));

        TextView drank = action(ctx, "I drank", empty ? track : water, empty ? text : onAccent);
        drank.setOnClickListener(v -> onAnswer.answer(WaterLog.Answer.DRANK));
        TextView refilled = action(ctx, "I refilled it", empty ? water : track, empty ? onAccent : text);
        refilled.setOnClickListener(v -> onAnswer.answer(WaterLog.Answer.REFILLED));
        TextView away = action(ctx, "I'm not near it", track, text);
        away.setOnClickListener(v -> onAnswer.answer(WaterLog.Answer.NOT_NEAR));
        TextView[] order = empty ? new TextView[]{refilled, drank, away} : new TextView[]{drank, refilled, away};
        for (int i = 0; i < order.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(ctx, i == 0 ? 40 : 12);
            col.addView(order[i], lp);
        }
        if (w.style == WaterLog.Style.LATER) {
            TextView later = action(ctx, "Remind me in 10 minutes", track, text);
            later.setOnClickListener(v -> onAnswer.answer(WaterLog.Answer.LATER));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(ctx, 12);
            col.addView(later, lp);
        }

        TextView call = label(ctx, "Emergency call", 15, text2, true);
        call.setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 14));
        call.setOnClickListener(emergency);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(ctx, 28);
        col.addView(call, lp);
        return root;
    }

    private static TextView action(Context ctx, String s, int fill, int color) {
        TextView t = label(ctx, s, 17, color, true);
        t.setPadding(dp(ctx, 16), dp(ctx, 16), dp(ctx, 16), dp(ctx, 16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(dp(ctx, 28));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ctx.getColor(R.color.sp_fg_22)), bg, null));
        return t;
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
