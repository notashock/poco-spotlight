package com.ab.pocospotlight;

import com.ab.pocospotlight.search.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;
import com.ab.pocospotlight.health.*;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight on-device classifier, recommender, and self-cleaner.
 * Runs ONLY while the device is idle/sleeping (JobInfo.setRequiresDeviceIdle(true))
 * to refine index weights, prune stale cache/index data, and write diagnostic logs.
 */
public class IdleIndexOptimizerService extends JobService {

    private static final int JOB_ID = 7021;
    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String LOG_FILE_NAME = "idle_optimizer.log";
    private static final long MAX_LOG_BYTES = 24 * 1024L;

    public static void scheduleIfNeeded(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        for (JobInfo info : js.getAllPendingJobs()) {
            if (info.getId() == JOB_ID) return;
        }
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, IdleIndexOptimizerService.class))
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .setPeriodic(12L * 60L * 60L * 1000L)
                .setPersisted(true)
                .build();
        js.schedule(job);
    }

    public static void runNowAsync(Context ctx, Runnable onDone) {
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            optimizeAndClean(appCtx, "manual");
            if (onDone != null) onDone.run();
        }, "spotlight-idle-llm").start();
    }

    public static String readLogs(Context ctx) {
        File f = new File(ctx.getFilesDir(), LOG_FILE_NAME);
        if (!f.exists() || f.length() == 0) {
            return "No idle optimizer runs logged yet.\n\nThe optimizer runs automatically when the device is idle/sleeping, or you can tap 'Run Now' to test it.";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception e) {
            return "Unable to read log: " + e.getMessage();
        }
        return sb.toString();
    }

    public static void clearLogs(Context ctx) {
        File f = new File(ctx.getFilesDir(), LOG_FILE_NAME);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private volatile boolean stopped;

    @Override
    public boolean onStartJob(JobParameters params) {
        stopped = false;
        new Thread(() -> {
            Context ctx = getApplicationContext();
            String restartWhy = null;
            try {
                optimizeAndClean(ctx, "idle");
                if (!stopped) IndexSync.idleMaintenance(ctx);
                if (!stopped) restartWhy = AppHealth.idleCheck(ctx); // job only runs while the device is idle
            } finally {
                jobFinished(params, false);
            }
            if (restartWhy == null) return;
            // The system stops the job when the phone wakes; never restart a phone someone just picked up.
            if (stopped || !AppHealth.stillIdle(ctx)) AppHealth.note("Idle check: " + restartWhy + ", but the phone woke up, waiting");
            else AppHealth.restartPhone(ctx, "idle", restartWhy);
        }, "spotlight-idle-llm").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stopped = true;
        return true;
    }

    private static void optimizeAndClean(Context ctx, String trigger) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        Map<String, Integer> hits = TimeOfDayUsage.parse(prefs.getString(LearnedRanking.KEY_HITS, ""));
        Map<String, Integer> assoc = TimeOfDayUsage.parse(prefs.getString(LearnedRanking.KEY_ASSOC, ""));

        // 1. Self-cleaner + 2. app / "Search in" recommender over the learned maps
        LearnedRanking.IdlePass pass = LearnedRanking.idlePass(hits, assoc);

        long cutoffMs = System.currentTimeMillis() - (24L * 60L * 60L * 1000L);
        long bytesFreed = cleanOldFiles(ctx.getCacheDir(), cutoffMs)
                + cleanOldFiles(ctx.getCodeCacheDir(), cutoffMs);

        SharedPreferences.Editor ed = prefs.edit()
                .putString(LearnedRanking.KEY_IDLE_INAPP_RECS, String.join("\n", pass.topInApp))
                .putString(LearnedRanking.KEY_IDLE_APP_BOOSTS, TimeOfDayUsage.serialize(pass.appBoosts))
                .putLong(LearnedRanking.KEY_IDLE_LAST_MS, System.currentTimeMillis());
        if (pass.hitsChanged) ed.putString(LearnedRanking.KEY_HITS, TimeOfDayUsage.serialize(pass.hits));
        if (pass.assocChanged) ed.putString(LearnedRanking.KEY_ASSOC, TimeOfDayUsage.serialize(pass.assoc));
        ed.apply();
        com.ab.pocospotlight.usage.RemovedApps.forget(ctx);

        // 3. Write compact diagnostic log
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String bucket = (hour >= 5 && hour < 12) ? "morning"
                : (hour >= 12 && hour < 17) ? "afternoon"
                : (hour >= 17 && hour < 22) ? "evening" : "night";
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        List<String> topApps = pass.topApps;
        String logLine = String.format(Locale.US,
                "[%s] (%s/%s) hits:%d->%d (-%d) assoc:%d->%d (-%d) cacheFreed:%dB topApps:%s\n",
                ts, trigger, bucket,
                hits.size(), pass.hits.size(), pass.hitsRemoved,
                assoc.size(), pass.assoc.size(), pass.assocRemoved,
                bytesFreed,
                topApps.isEmpty() ? "none" : String.join(",", topApps.subList(0, Math.min(3, topApps.size()))));
        appendLog(ctx, logLine);
    }

    private static long cleanOldFiles(File dir, long cutoffMs) {
        if (dir == null || !dir.exists()) return 0L;
        long freed = 0L;
        File[] children = dir.listFiles();
        if (children == null) return 0L;
        for (File f : children) {
            if (f.isDirectory()) {
                freed += cleanOldFiles(f, cutoffMs);
            } else if (f.lastModified() < cutoffMs) {
                long len = f.length();
                if (f.delete()) {
                    freed += len;
                }
            }
        }
        return freed;
    }

    private static synchronized void appendLog(Context ctx, String line) {
        File f = new File(ctx.getFilesDir(), LOG_FILE_NAME);
        try {
            if (f.exists() && f.length() > MAX_LOG_BYTES) {
                String existing = readLogs(ctx);
                int cut = existing.length() / 2;
                int nl = existing.indexOf('\n', cut);
                String tail = (nl > 0) ? existing.substring(nl + 1) : "";
                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                    fos.write(tail.getBytes(StandardCharsets.UTF_8));
                }
            }
            try (FileOutputStream fos = new FileOutputStream(f, true)) {
                fos.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

}
