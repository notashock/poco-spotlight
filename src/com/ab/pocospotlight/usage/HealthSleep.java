package com.ab.pocospotlight.usage;

import com.ab.pocospotlight.health.DebugLog;
import com.ab.pocospotlight.index.SearchIndex;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.ReadRecordsRequestUsingFilters;
import android.health.connect.ReadRecordsResponse;
import android.health.connect.TimeInstantRangeFilter;
import android.health.connect.datatypes.SleepSessionRecord;
import android.os.Build;
import android.os.OutcomeReceiver;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Sleep that a health app or band has shared with Health Connect, which is part of Android 14 and later. The answer
 * comes later, so the nights are kept here and everything else works with the last ones known. Reads sleep only.
 */
public final class HealthSleep {

    static final String READ = "android.permission.health.READ_SLEEP";
    /** Newer than Android 14 itself: phones get it with a system update. */
    private static final String BACKGROUND = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND";
    private static final String PREFS = "health_sleep";
    /** As far back as AwayTimeHistory looks. */
    private static final int DAYS = 12;

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= 34;
    }

    public static boolean allowed(Context ctx) {
        return supported() && granted(ctx, READ);
    }

    private static boolean granted(Context ctx, String permission) {
        return ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** Android stops showing the question after two refusals, so from then on this opens the settings. */
    public static void ask(Activity a) {
        SharedPreferences prefs = prefs(a);
        int asked = prefs.getInt("asked", 0);
        if (asked >= 2) {
            openSettings(a);
            return;
        }
        prefs.edit().putInt("asked", asked + 1).apply();
        List<String> wanted = new ArrayList<>();
        wanted.add(READ);
        try {
            a.getPackageManager().getPermissionInfo(BACKGROUND, 0);
            wanted.add(BACKGROUND);
        } catch (PackageManager.NameNotFoundException e) { // then only the weekly card can read
        }
        a.requestPermissions(wanted.toArray(new String[0]), 2);
    }

    public static void openSettings(Activity a) {
        try {
            a.startActivity(new Intent(HealthConnectManager.ACTION_MANAGE_HEALTH_PERMISSIONS)
                    .putExtra(Intent.EXTRA_PACKAGE_NAME, a.getPackageName()));
        } catch (ActivityNotFoundException | SecurityException e) {
            DebugLog.e("wellbeing", "Health Connect settings did not open", e);
        }
    }

    /**
     * Reads the last nights and calls changed, off the main thread, only if they differ from the ones known. Any
     * thread. Without the background permission Android answers only while one of our screens is in front.
     */
    public static void sync(Context context, boolean onScreen, Runnable changed) {
        if (!supported()) return;
        Context ctx = context.getApplicationContext();
        if (!granted(ctx, READ)) {
            if (prefs(ctx).contains("sleep")) SearchIndex.IO.execute(() -> save(ctx, new ArrayList<>(), changed)); // access was taken back
            return;
        }
        if (!onScreen && !granted(ctx, BACKGROUND)) return;
        try {
            read(ctx, changed);
        } catch (RuntimeException e) {
            DebugLog.e("wellbeing", "sleep read failed", e);
        }
    }

    private static void read(Context ctx, Runnable changed) {
        HealthConnectManager hc = ctx.getSystemService(HealthConnectManager.class);
        if (hc == null) return;
        Instant now = Instant.now();
        hc.readRecords(new ReadRecordsRequestUsingFilters.Builder<>(SleepSessionRecord.class)
                .setTimeRangeFilter(new TimeInstantRangeFilter.Builder()
                        .setStartTime(now.minus(Duration.ofDays(DAYS))).setEndTime(now).build())
                .build(), SearchIndex.IO, new OutcomeReceiver<ReadRecordsResponse<SleepSessionRecord>, HealthConnectException>() {
            @Override
            public void onResult(ReadRecordsResponse<SleepSessionRecord> response) {
                List<long[]> sleep = new ArrayList<>();
                for (SleepSessionRecord r : response.getRecords()) {
                    List<long[]> awake = new ArrayList<>();
                    for (SleepSessionRecord.Stage s : r.getStages()) {
                        if (isAwake(s.getType())) awake.add(new long[]{s.getStartTime().toEpochMilli(), s.getEndTime().toEpochMilli()});
                    }
                    sleep.addAll(SleepTime.without(r.getStartTime().toEpochMilli(), r.getEndTime().toEpochMilli(), awake));
                }
                save(ctx, sleep, changed);
            }

            @Override
            public void onError(HealthConnectException e) {
                DebugLog.e("wellbeing", "sleep read failed", e);
            }
        });
    }

    private static boolean isAwake(int stage) {
        return stage == SleepSessionRecord.StageType.STAGE_TYPE_AWAKE
                || stage == SleepSessionRecord.StageType.STAGE_TYPE_AWAKE_IN_BED
                || stage == SleepSessionRecord.StageType.STAGE_TYPE_AWAKE_OUT_OF_BED;
    }

    private static void save(Context ctx, List<long[]> sleep, Runnable changed) {
        String now = write(SleepTime.merge(sleep));
        synchronized (HealthSleep.class) {
            SharedPreferences prefs = prefs(ctx);
            if (now.equals(prefs.getString("sleep", ""))) return;
            if (now.isEmpty()) prefs.edit().remove("sleep").apply();
            else prefs.edit().putString("sleep", now).apply();
        }
        AwayTimeHistory.forget(ctx);
        changed.run();
    }

    /** The recorded sleep as {from, to}, oldest first. */
    static List<long[]> saved(Context ctx) {
        return parse(prefs(ctx).getString("sleep", ""));
    }

    static String write(List<long[]> sleep) {
        StringBuilder sb = new StringBuilder();
        for (long[] s : sleep) sb.append(sb.length() == 0 ? "" : ";").append(s[0]).append(',').append(s[1]);
        return sb.toString();
    }

    static List<long[]> parse(String saved) {
        List<long[]> out = new ArrayList<>();
        if (saved.isEmpty()) return out;
        for (String s : saved.split(";")) {
            int comma = s.indexOf(',');
            out.add(new long[]{Long.parseLong(s.substring(0, comma)), Long.parseLong(s.substring(comma + 1))});
        }
        return out;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private HealthSleep() {}
}
