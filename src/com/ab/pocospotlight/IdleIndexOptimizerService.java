package com.ab.pocospotlight;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight on-device Naive-Bayes / frequency-decay classifier & recommender.
 * Runs ONLY while the device is idle/sleeping (JobInfo.setRequiresDeviceIdle(true))
 * to refine index weights and precompute time-of-day recommendations.
 */
public class IdleIndexOptimizerService extends JobService {

    private static final int JOB_ID = 7021;
    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_LEARNED_HITS = "learned_hits";
    private static final String KEY_LEARNED_ASSOC = "learned_assoc";
    private static final String KEY_IDLE_APP_RECS = "idle_recommended_apps";
    private static final String KEY_IDLE_INAPP_RECS = "idle_recommended_inapp";
    private static final String KEY_IDLE_APP_BOOSTS = "idle_app_boosts";
    private static final String KEY_IDLE_BUCKET_PREFIX = "idle_bucket_";
    private static final String KEY_IDLE_LAST_MS = "idle_last_optimized_ms";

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

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try {
                optimizeIndexesOnSleep();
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

    private void optimizeIndexesOnSleep() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        Map<String, Integer> hits = parseMap(prefs.getString(KEY_LEARNED_HITS, ""));
        Map<String, Integer> assoc = parseMap(prefs.getString(KEY_LEARNED_ASSOC, ""));
        if (hits.isEmpty() && assoc.isEmpty()) return;

        // Classify query-to-category affinity and decay single-hit noise gently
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

        // Token-level intent classification boost from query associations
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

        // Build compact idle boost layer (0..15) applied on top of real-time indexer scores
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

        // Gently prune stale 1-hit associations when real-time table approaches cap
        if (assoc.size() >= 85) {
            StringBuilder pruned = new StringBuilder();
            for (Map.Entry<String, Integer> e : assoc.entrySet()) {
                if (e.getValue() <= 1) continue;
                if (pruned.length() > 0) pruned.append('\n');
                pruned.append(e.getKey()).append('\t').append(e.getValue());
            }
            ed.putString(KEY_LEARNED_ASSOC, pruned.toString());
        }
        ed.apply();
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
}
