package com.ab.pocospotlight.health;

import com.ab.pocospotlight.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Field diagnostics for builds tested by sideloading only: a capped private log file, crash capture,
 * and an export that writes everything (plus this app's own logcat) to Downloads for the user to share.
 * Holds no contact, file or query text, only counts, timings and errors.
 */
public final class DebugLog {

    public static final String TAG = "SpotlightDiag";
    private static final String LOG_FILE = "diag.log";
    private static final String CRASH_FILE = "crash.txt";
    private static final long MAX_BYTES = 256 * 1024;
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spotlight-diag");
        t.setDaemon(true);
        return t;
    });
    private static volatile File sDir;

    public static void init(Context ctx) {
        sDir = ctx.getApplicationContext().getFilesDir();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try {
                // Synchronous: the process dies right after this.
                appendNow(CRASH_FILE, stamp() + " CRASH in " + thread.getName() + "\n" + stackTrace(e) + "\n");
                IndexSync.onCrash(ctx.getApplicationContext(), e);
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, e);
        });
    }

    public static void i(String area, String msg) {
        Log.i(TAG, area + ": " + msg);
        write(stamp() + " I " + area + ": " + msg + "\n");
    }

    public static void e(String area, String msg, Throwable t) {
        Log.e(TAG, area + ": " + msg, t);
        write(stamp() + " E " + area + ": " + msg + (t != null ? "\n" + stackTrace(t) : "") + "\n");
    }

    private static void write(String line) {
        if (sDir == null) return;
        try {
            WRITER.execute(() -> appendNow(LOG_FILE, line));
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void appendNow(String name, String text) {
        File dir = sDir;
        if (dir == null) return;
        File f = new File(dir, name);
        try {
            if (f.length() > MAX_BYTES) {
                // Keep the newer half.
                byte[] tail;
                try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                    long keep = MAX_BYTES / 2;
                    raf.seek(raf.length() - keep);
                    tail = new byte[(int) keep];
                    raf.readFully(tail);
                }
                try (FileOutputStream out = new FileOutputStream(f, false)) {
                    out.write(tail);
                }
            }
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    /** Writes the report to Downloads (Android 10+) or the app's external files folder. Returns where, or an error. */
    public static String export(Context ctx) {
        String name = "spotlight-log-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        byte[] data = report(ctx).getBytes(StandardCharsets.UTF_8);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IllegalStateException("insert returned null");
                try (OutputStream out = ctx.getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException("no output stream");
                    out.write(data);
                }
                return "Downloads/" + name;
            }
            File dir = ctx.getExternalFilesDir(null);
            File f = new File(dir, name);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(data);
            }
            return f.getAbsolutePath();
        } catch (Throwable t) {
            e("export", "failed", t);
            return "failed: " + t;
        }
    }

    private static String report(Context ctx) {
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append("=== Spotlight debug log ===\n").append(stamp()).append('\n');
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            sb.append("app ").append(pi.versionName).append(" (").append(pi.versionCode).append(")\n");
        } catch (Throwable ignored) {
        }
        sb.append("device ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
          .append(" sdk ").append(Build.VERSION.SDK_INT).append(" incremental ").append(Build.VERSION.INCREMENTAL).append('\n');
        sb.append("\n=== Index status ===\n").append(IndexSync.status(ctx)).append('\n');
        sb.append("\n=== Media ===\n").append(ClockWidgetProvider.status(ctx)).append('\n');
        sb.append("\n=== Health and restarts ===\n").append(AppHealth.summary(ctx)).append('\n')
          .append(readFile(AppHealth.LOG_FILE)).append('\n');
        sb.append("\n=== Search pick positions (0 = best match) ===\n").append(com.ab.pocospotlight.search.SearchMemory.pickPositions(ctx)).append('\n');
        sb.append("\n=== Next-app prediction (openings predicted, last ").append(PredictionScore.KEEP_DAYS).append(" days) ===\n")
          .append(SwitchSuggestions.metricsText(ctx)).append('\n');
        sb.append("\n=== App changes ===\n").append(readFile(AppChanges.LOG_FILE)).append('\n');
        sb.append("\n=== Crashes ===\n").append(readFile(CRASH_FILE)).append('\n');
        sb.append("\n=== Diagnostic log ===\n").append(readFile(LOG_FILE)).append('\n');
        sb.append("\n=== logcat (this app only) ===\n").append(logcat()).append('\n');
        return sb.toString();
    }

    public static String readFile(String name) {
        File dir = sDir;
        if (dir == null) return "(no dir)";
        File f = new File(dir, name);
        if (!f.exists()) return "(none)";
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return "(read failed: " + t + ")";
        }
    }

    // Apps may read their own log lines (no permission needed); the buffer also keeps a crashed run's lines.
    private static String logcat() {
        Process p = null;
        try {
            p = new ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "4000").redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return "(logcat failed: " + t + ")";
        } finally {
            if (p != null) p.destroy();
        }
    }

    public static String stackTrace(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private static String stamp() {
        return new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
    }

    private DebugLog() {}
}
