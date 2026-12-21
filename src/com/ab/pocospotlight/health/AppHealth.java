package com.ab.pocospotlight.health;

import com.ab.pocospotlight.*;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.BatteryManager;
import android.os.Debug;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Phone health watchdog. The idle job (device idle, battery not low) checks the phone; when its memory is
 * nearly exhausted or it has run for a week without a restart, it asks the accessibility service to restart
 * the phone through the power menu (apps can't reboot Android directly). Every check, restart and start-up
 * is written to restarts.log.
 * Not used: killing this app's own process. Android then marks the accessibility service as crashed and
 * does not rebind it, so the user would have to turn it back on.
 */
public final class AppHealth {

    public static final String LOG_FILE = "restarts.log";
    private static final String PREFS = "spotlight_prefs";
    private static final String KEY_PENDING_AT = "phone_restart_pending_at";
    private static final String KEY_PENDING_WHY = "phone_restart_pending_why";
    private static final String KEY_LAST_AT = "phone_restart_last_at";
    private static final String KEY_BATTERY_SKIP_AT = "phone_restart_battery_skip_at";
    private static final String CHANNEL = "restart";
    public static final int FREE_MEM_MIN_PCT = RestartPolicy.FREE_MEM_MIN_PCT;
    public static final int MAX_UPTIME_DAYS = RestartPolicy.MAX_UPTIME_DAYS;
    private static final long MEMORY_RECHECK_MS = 60_000L;

    public static int pssMb() {
        return (int) (Debug.getPss() / 1024);
    }

    /** {free MB, total MB, lowMemory 0/1} for the whole phone. */
    public static long[] phoneMemory(Context ctx) {
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        ((ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
        return new long[]{mi.availMem >> 20, mi.totalMem >> 20, mi.lowMemory ? 1 : 0};
    }

    public static long phoneUptimeMs() {
        return SystemClock.elapsedRealtime();
    }

    /** Called from the idle job. Returns the restart reason, or null when no restart is due. */
    public static String idleCheck(Context ctx) {
        String reason = check(ctx, true);
        if (reason == null || !reason.startsWith("phone memory low")) return reason;
        // A memory dip can be one app's burst: restart only if it is still low a minute later.
        SystemClock.sleep(MEMORY_RECHECK_MS);
        reason = check(ctx, false);
        if (reason == null) log("Idle check: memory recovered within a minute, no restart");
        return reason;
    }

    /** Tells the user the restart was skipped; silent if notifications are off. */
    private static void notifyBatterySkip(Context ctx, int battery) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null || !nm.areNotificationsEnabled()) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Phone restart", NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent(ctx, WellbeingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String text = "Your phone needed a restart to free up memory, but the battery was at " + battery
                + "%. It will try again tomorrow. Keep the phone charged, or on the charger overnight.";
        nm.notify(1, new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_insights)
                .setContentTitle("Restart skipped: battery low")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(ctx, 40, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build());
    }

    /** Recheck right before the restart: false once the phone is in use again. */
    public static boolean stillIdle(Context ctx) {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        return pm == null || !pm.isInteractive();
    }

    private static String check(Context ctx, boolean logFine) {
        long[] mem = phoneMemory(ctx);
        long freePct = mem[0] * 100 / Math.max(1, mem[1]);
        long last = prefs(ctx).getLong(KEY_LAST_AT, 0);
        long batterySkip = prefs(ctx).getLong(KEY_BATTERY_SKIP_AT, 0);
        if (System.currentTimeMillis() - batterySkip < RestartPolicy.MIN_GAP_MS) {
            if (logFine) log("Idle check: skipped for low battery " + ago(batterySkip) + " ago, trying again tomorrow");
            return null;
        }
        BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
        int battery = bm == null ? 100 : bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        boolean charging = bm != null && bm.isCharging();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        boolean audioBusy = am != null && (am.isMusicActive() || am.getMode() != AudioManager.MODE_NORMAL);
        String[] d = RestartPolicy.decide(mem[0], mem[1], mem[2] == 1, phoneUptimeMs(),
                System.currentTimeMillis() - last, audioBusy, !stillIdle(ctx), battery, charging);
        String reason = d[0];
        String measured = mem[0] + " MB free (" + freePct + "%), up " + ago(System.currentTimeMillis() - phoneUptimeMs());
        if (reason == null) {
            if (logFine) log("Idle check: " + measured + ", fine");
            return null;
        }
        if (RestartPolicy.WAIT_GAP.equals(d[1])) {
            log("Idle check: " + reason + ", but restarted " + ago(last) + " ago, waiting");
            return null;
        }
        if (RestartPolicy.WAIT_BATTERY.equals(d[1])) {
            prefs(ctx).edit().putLong(KEY_BATTERY_SKIP_AT, System.currentTimeMillis()).apply();
            log("Idle check: " + reason + ", but battery is " + battery + "%, skipped until tomorrow");
            notifyBatterySkip(ctx, battery);
            return null;
        }
        if (RestartPolicy.WAIT_AUDIO.equals(d[1])) {
            log("Idle check: " + reason + ", but audio or a call is active, waiting");
            return null;
        }
        if (RestartPolicy.WAIT_IN_USE.equals(d[1])) {
            log("Idle check: " + reason + ", but the phone is in use, waiting");
            return null;
        }
        return reason;
    }

    /** Asks the accessibility service to restart the phone. Returns false (and logs why) when it can't. */
    public static boolean restartPhone(Context ctx, String trigger, String reason) {
        String why = trigger + (reason != null ? ": " + reason : "");
        if (!SpotlightAccessibilityService.isEnabled()) {
            log("Phone restart (" + why + ") skipped: Spotlight accessibility is off");
            return false;
        }
        long now = System.currentTimeMillis();
        prefs(ctx).edit().putLong(KEY_PENDING_AT, now).putString(KEY_PENDING_WHY, why)
                .putLong(KEY_LAST_AT, now).commit(); // commit: the phone may go down any moment
        log("Phone restart (" + why + "): opening the power menu");
        DebugLog.i("health", "phone restart " + why);
        SpotlightAccessibilityService.restartPhone();
        return true;
    }

    /** From the accessibility service's power-menu steps. */
    public static void note(String line) {
        log(line);
    }

    /** From Application.onCreate: logs every process start, and whether the phone came back from our restart. */
    public static void onProcessStart(Context ctx) {
        SharedPreferences p = prefs(ctx);
        long pending = p.getLong(KEY_PENDING_AT, 0);
        if (pending > 0 && phoneUptimeMs() < System.currentTimeMillis() - pending) {
            long bootedAt = System.currentTimeMillis() - phoneUptimeMs(); // time to unlock doesn't count
            log(String.format(Locale.US, "Phone restarted (%s): booted %d s after the request",
                    p.getString(KEY_PENDING_WHY, "?"), Math.max(0, (bootedAt - pending) / 1000)));
            p.edit().remove(KEY_PENDING_AT).remove(KEY_PENDING_WHY).apply();
        } else if (pending > 0 && System.currentTimeMillis() - pending > 10 * 60_000L) {
            log("Phone restart (" + p.getString(KEY_PENDING_WHY, "?") + ") did not happen");
            p.edit().remove(KEY_PENDING_AT).remove(KEY_PENDING_WHY).apply();
        } else {
            log("App started" + (phoneUptimeMs() < 5 * 60_000L ? " (phone just booted)" : ""));
        }
    }

    public static long lastRestartAt(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_AT, 0);
    }

    public static long appUptimeMs() {
        return SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime();
    }

    public static String summary(Context ctx) {
        long[] mem = phoneMemory(ctx);
        long last = lastRestartAt(ctx);
        return "phone " + mem[0] + " MB free of " + mem[1] + " MB, phone up " + ago(System.currentTimeMillis() - phoneUptimeMs())
                + ", app memory " + pssMb() + " MB, app up " + ago(System.currentTimeMillis() - appUptimeMs())
                + ", last phone restart by Spotlight " + (last == 0 ? "never" : ago(last) + " ago");
    }

    public static String ago(long at) {
        long m = Math.max(0, (System.currentTimeMillis() - at) / 60_000);
        if (m < 60) return m + " min";
        if (m < 48 * 60) return (m / 60) + " h " + (m % 60) + " min";
        return (m / 1440) + " days";
    }

    private static void log(String line) {
        DebugLog.appendNow(LOG_FILE, new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                + "  " + line + "\n");
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private AppHealth() {}
}
