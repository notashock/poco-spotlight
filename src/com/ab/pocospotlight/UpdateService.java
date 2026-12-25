package com.ab.pocospotlight;

import com.ab.pocospotlight.health.AppHealth;
import com.ab.pocospotlight.update.AppUpdater;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * Once a day, while the phone is idle and online, installs a newer Spotlight release if there is one.
 * Idle only: installing closes Spotlight for a moment, and the job then never wakes the phone by itself.
 */
public class UpdateService extends JobService {

    private static final int JOB_ID = 7022; // 7021 is IdleIndexOptimizerService

    /** Adds or removes the daily job to match the setting. */
    public static void sync(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!AppUpdater.isAuto(ctx)) {
            js.cancel(JOB_ID);
            return;
        }
        if (js.getPendingJob(JOB_ID) != null) return; // scheduling again would restart its day
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(ctx, UpdateService.class))
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY) // the APK is about 0.2 MB
                .setPeriodic(24L * 60L * 60L * 1000L)
                .setPersisted(true)
                .build());
    }

    private volatile boolean stopped;

    @Override
    public boolean onStartJob(JobParameters params) {
        stopped = false;
        final Context ctx = getApplicationContext();
        new Thread(() -> {
            try {
                AppUpdater.update(ctx, false, () -> stopped || !AppHealth.stillIdle(ctx));
            } finally {
                jobFinished(params, false);
            }
        }, "spotlight-update").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stopped = true;
        return true;
    }
}
