package com.ab.pocospotlight;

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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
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
    private static final String KEY_LEARNED_HITS = "learned_hits";
    private static final String KEY_LEARNED_ASSOC = "learned_assoc";
    private static final String KEY_RECENT_FOLDERS = "recent_folders";
    private static final String KEY_RECENT_ITEMS = "recent_items";
    private static final String KEY_PREFERRED_CHAT = "preferred_chat_number";
    private static final String KEY_IDLE_APP_RECS = "idle_recommended_apps";
    private static final String KEY_IDLE_INAPP_RECS = "idle_recommended_inapp";
    private static final String KEY_IDLE_APP_BOOSTS = "idle_app_boosts";
    private static final String KEY_IDLE_BUCKET_PREFIX = "idle_bucket_";
    private static final String KEY_IDLE_LAST_MS = "idle_last_optimized_ms";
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

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try {
                optimizeAndClean(getApplicationContext(), "idle");
            } finally {
                jobFinished(params, false);
            }
        }, "spotlight-idle-llm").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    private static void optimizeAndClean(Context ctx, String trigger) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        Map<String, Integer> hits = parseMap(prefs.getString(KEY_LEARNED_HITS, ""));
        Map<String, Integer> assoc = parseMap(prefs.getString(KEY_LEARNED_ASSOC, ""));

        int hitsBefore = hits.size();
        int assocBefore = assoc.size();

        // 1. Self-cleaner: prune 1-hit noise and decay oversized learned maps
        int hitsRemoved = 0;
        if (hits.size() > 60) {
            List<String> toRemove = new ArrayList<>();
            for (Map.Entry<String, Integer> e : hits.entrySet()) {
                if (e.getValue() <= 1) {
                    toRemove.add(e.getKey());
                } else if (e.getValue() > 40) {
                    e.setValue(e.getValue() - 1);
                }
            }
            for (String k : toRemove) {
                hits.remove(k);
                hitsRemoved++;
            }
        }

        int assocRemoved = 0;
        if (assoc.size() > 45) {
            List<String> toRemove = new ArrayList<>();
            for (Map.Entry<String, Integer> e : assoc.entrySet()) {
                if (e.getValue() <= 1) {
                    toRemove.add(e.getKey());
                }
            }
            for (String k : toRemove) {
                assoc.remove(k);
                assocRemoved++;
            }
        }

        // Clean oversized recent lists & chat preference map
        int recentsRemoved = 0;
        String recentItemsRaw = prefs.getString(KEY_RECENT_ITEMS, "");
        String cleanedRecentItems = recentItemsRaw;
        if (!recentItemsRaw.isEmpty()) {
            String[] lines = recentItemsRaw.split("\n");
            if (lines.length > 15) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 15; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(lines[i]);
                }
                cleanedRecentItems = sb.toString();
                recentsRemoved = lines.length - 15;
            }
        }

        String recentFoldersRaw = prefs.getString(KEY_RECENT_FOLDERS, "");
        String cleanedRecentFolders = recentFoldersRaw;
        if (!recentFoldersRaw.isEmpty()) {
            String[] lines = recentFoldersRaw.split("\n");
            if (lines.length > 10) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 10; i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(lines[i]);
                }
                cleanedRecentFolders = sb.toString();
            }
        }

        long cutoffMs = System.currentTimeMillis() - (24L * 60L * 60L * 1000L);
        long bytesFreed = cleanOldFiles(ctx.getCacheDir(), cutoffMs)
                + cleanOldFiles(ctx.getCodeCacheDir(), cutoffMs);

        // 2. Lightweight classifier & time-of-day recommender on top of real-time index
        Map<String, Double> appScores = new HashMap<>();
        Map<String, Double> inAppScores = new HashMap<>();
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String bucket = (hour >= 5 && hour < 12) ? "morning"
                : (hour >= 12 && hour < 17) ? "afternoon"
                : (hour >= 17 && hour < 22) ? "evening" : "night";

        for (Map.Entry<String, Integer> e : hits.entrySet()) {
            String k = e.getKey();
            int val = e.getValue();
            if (k.startsWith("inapp:")) {
                String pkg = k.substring(6);
                inAppScores.put(pkg, inAppScores.getOrDefault(pkg, 0.0) + val * 1.5);
            } else if (k.endsWith("|App")) {
                String title = k.substring(0, k.length() - 4);
                appScores.put(title, appScores.getOrDefault(title, 0.0) + val * 1.2);
            }
        }

        for (Map.Entry<String, Integer> e : assoc.entrySet()) {
            String k = e.getKey();
            int sep = k.indexOf("=>");
            if (sep <= 0) continue;
            String q = k.substring(0, sep).toLowerCase(Locale.ROOT);
            String target = k.substring(sep + 2);
            double weight = e.getValue() * (q.length() >= 4 ? 1.4 : 1.0);
            if (target.endsWith("|App")) {
                String title = target.substring(0, target.length() - 4);
                appScores.put(title, appScores.getOrDefault(title, 0.0) + weight);
            }
        }

        List<String> topApps = topKeys(appScores, 8);
        List<String> topInApp = topKeys(inAppScores, 6);

        StringBuilder boostMap = new StringBuilder();
        double maxAppScore = 1.0;
        for (double v : appScores.values()) {
            if (v > maxAppScore) maxAppScore = v;
        }
        for (Map.Entry<String, Double> e : appScores.entrySet()) {
            int boost = (int) Math.min(15, Math.round((e.getValue() / maxAppScore) * 15.0));
            if (boost > 0) {
                if (boostMap.length() > 0) boostMap.append('\n');
                boostMap.append(e.getKey()).append('\t').append(boost);
            }
        }

        SharedPreferences.Editor ed = prefs.edit()
                .putString(KEY_IDLE_APP_RECS, String.join("\n", topApps))
                .putString(KEY_IDLE_INAPP_RECS, String.join("\n", topInApp))
                .putString(KEY_IDLE_APP_BOOSTS, boostMap.toString())
                .putString(KEY_IDLE_BUCKET_PREFIX + bucket, String.join("\n", topApps))
                .putLong(KEY_IDLE_LAST_MS, System.currentTimeMillis());

        if (hitsRemoved > 0) {
            ed.putString(KEY_LEARNED_HITS, serializeMap(hits));
        }
        if (assocRemoved > 0) {
            ed.putString(KEY_LEARNED_ASSOC, serializeMap(assoc));
        }
        if (recentsRemoved > 0) {
            ed.putString(KEY_RECENT_ITEMS, cleanedRecentItems);
        }
        if (!cleanedRecentFolders.equals(recentFoldersRaw)) {
            ed.putString(KEY_RECENT_FOLDERS, cleanedRecentFolders);
        }
        ed.apply();

        // 3. Write compact diagnostic log
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        String logLine = String.format(Locale.US,
                "[%s] (%s/%s) hits:%d->%d (-%d) assoc:%d->%d (-%d) recents-%d cacheFreed:%dB topApps:%s\n",
                ts, trigger, bucket,
                hitsBefore, hits.size(), hitsRemoved,
                assocBefore, assoc.size(), assocRemoved,
                recentsRemoved, bytesFreed,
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

    private static List<String> topKeys(Map<String, Double> scores, int limit) {
        List<Map.Entry<String, Double>> list = new ArrayList<>(scores.entrySet());
        list.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            out.add(list.get(i).getKey());
        }
        return out;
    }

    private static Map<String, Integer> parseMap(String raw) {
        Map<String, Integer> map = new HashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        for (String line : raw.split("\n")) {
            int tab = line.lastIndexOf('\t');
            if (tab > 0 && tab < line.length() - 1) {
                try {
                    map.put(line.substring(0, tab), Integer.parseInt(line.substring(tab + 1)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return map;
    }

    private static String serializeMap(Map<String, Integer> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        return sb.toString();
    }
}
