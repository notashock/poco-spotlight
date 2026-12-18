package com.ab.pocospotlight;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Debug;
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
final class AppHealth {

    static final String LOG_FILE = "restarts.log";
    private static final String PREFS = "spotlight_prefs";
    private static final String KEY_PENDING_AT = "phone_restart_pending_at";
    private static final String KEY_PENDING_WHY = "phone_restart_pending_why";
    private static final String KEY_LAST_AT = "phone_restart_last_at";
    static final int FREE_MEM_MIN_PCT = 10;    // restart below this much free RAM
    static final int MAX_UPTIME_DAYS = 7;      // restart after a week without one
    private static final long MIN_GAP_MS = 24 * 3_600_000L; // at most one automatic restart a day

    static int pssMb() {
        return (int) (Debug.getPss() / 1024);
    }

    /** {free MB, total MB, lowMemory 0/1} for the whole phone. */
    static long[] phoneMemory(Context ctx) {
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        ((ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
        return new long[]{mi.availMem >> 20, mi.totalMem >> 20, mi.lowMemory ? 1 : 0};
    }

    static long phoneUptimeMs() {
        return SystemClock.elapsedRealtime();
    }

    /** Called from the idle job. Returns the restart reason, or null when no restart is due. */
    static String idleCheck(Context ctx) {
        long[] mem = phoneMemory(ctx);
        long freePct = mem[0] * 100 / Math.max(1, mem[1]);
        long upDays = phoneUptimeMs() / 86_400_000L;
        String reason = mem[2] == 1 || freePct < FREE_MEM_MIN_PCT
                ? "phone memory low: " + mem[0] + " MB free of " + mem[1] + " MB"
                : upDays >= MAX_UPTIME_DAYS ? "phone running for " + upDays + " days" : null;
        String measured = mem[0] + " MB free (" + freePct + "%), up " + ago(System.currentTimeMillis() - phoneUptimeMs());
        if (reason == null) {
            log("Idle check: " + measured + ", fine");
            return null;
        }
        long last = prefs(ctx).getLong(KEY_LAST_AT, 0);
        if (System.currentTimeMillis() - last < MIN_GAP_MS) {
            log("Idle check: " + reason + ", but restarted " + ago(last) + " ago, waiting");
            return null;
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am != null && (am.isMusicActive() || am.getMode() != AudioManager.MODE_NORMAL)) {
            log("Idle check: " + reason + ", but audio or a call is active, waiting");
            return null;
        }
        return reason;
    }

    /** Asks the accessibility service to restart the phone. Returns false (and logs why) when it can't. */
    static boolean restartPhone(Context ctx, String trigger, String reason) {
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
    static void note(String line) {
        log(line);
    }

    /** From Application.onCreate: logs every process start, and whether the phone came back from our restart. */
    static void onProcessStart(Context ctx) {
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

    static long lastRestartAt(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_AT, 0);
    }

    static long appUptimeMs() {
        return SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime();
    }

    static String summary(Context ctx) {
        long[] mem = phoneMemory(ctx);
        long last = lastRestartAt(ctx);
        return "phone " + mem[0] + " MB free of " + mem[1] + " MB, phone up " + ago(System.currentTimeMillis() - phoneUptimeMs())
                + ", app memory " + pssMb() + " MB, app up " + ago(System.currentTimeMillis() - appUptimeMs())
                + ", last phone restart by Spotlight " + (last == 0 ? "never" : ago(last) + " ago");
    }

    static String ago(long at) {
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
