package com.ab.pocospotlight.index;

import com.ab.pocospotlight.search.*;
import com.ab.pocospotlight.health.*;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Keeps the local index current: loads the saved copy at process start, then refreshes it on one
 * background writer thread when apps, contacts or files change (debounced). Every job is guarded:
 * a failure is logged and search falls back to asking MediaStore, as before the index existed.
 * A crash inside the index turns it off until the user turns it back on ("Local Search Index").
 */
public final class IndexSync {

    public static final String PREF_ENABLED = "local_index_enabled";
    public static final String PREF_CRASH_OFF = "local_index_crash_off";

    private static final long APPS_DELAY_MS = 1500;
    private static final long CONTACTS_DELAY_MS = 2500;
    private static final long FILES_DELAY_MS = 3000;

    private static final ScheduledExecutorService WRITER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "spotlight-index");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    private interface Job {
        void run() throws Exception;
    }

    private static volatile boolean sActive;
    private static boolean sStarted;          // guarded by IndexSync.class
    private static boolean sObserving;        // guarded by IndexSync.class
    private static ScheduledFuture<?> sPendingApps, sPendingContacts, sPendingFiles; // guarded by IndexSync.class

    private static volatile String sLastError = "none";
    private static volatile String sLastHydrate = "-", sLastApps = "-", sLastContacts = "-", sLastFiles = "-";
    private static final int[] sSearches = new int[3]; // memory, database, mediastore; guarded by sSearches
    private static volatile long sSlowestSearchMs;

    public static boolean isActive() {
        return sActive;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(SearchMemory.PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Process start: load the saved index, then bring it up to date in the background. */
    public static void start(Context ctx) {
        final Context app = ctx.getApplicationContext();
        SharedPreferences p = prefs(app);
        boolean crashOff = p.getBoolean(PREF_CRASH_OFF, false);
        sActive = p.getBoolean(PREF_ENABLED, true) && !crashOff;
        DebugLog.i("index", "process start, sdk " + Build.VERSION.SDK_INT + ", active=" + sActive
                + (crashOff ? " (turned off after a crash)" : ""));
        if (!sActive) return;
        synchronized (IndexSync.class) {
            if (sStarted) return;
            sStarted = true;
        }
        WRITER.execute(() -> run("hydrate", () -> hydrate(app)));
        WRITER.execute(() -> run("settings", () -> {
            if (SearchIndex.snap().settings == null) {
                List<SettingEntry> s = SearchIndex.buildSettings(app);
                SearchIndex.update(x -> x.settings == null ? x.withSettings(s) : x);
            }
        }));
        WRITER.execute(() -> run("apps", () -> refreshApps(app)));
        WRITER.execute(() -> run("contacts", () -> refreshContacts(app)));
        WRITER.execute(() -> run("files", () -> syncFiles(app)));
        observeFiles(app);
    }

    /** The "Local Search Index" toggle. Returns the new state. */
    public static boolean toggle(Context ctx) {
        Context app = ctx.getApplicationContext();
        boolean on = !sActive;
        prefs(app).edit().putBoolean(PREF_ENABLED, on).putBoolean(PREF_CRASH_OFF, false).commit();
        DebugLog.i("index", "toggled " + (on ? "on" : "off"));
        if (on) {
            synchronized (IndexSync.class) {
                sStarted = false;
            }
            start(app);
        } else {
            sActive = false;
            SearchIndex.update(s -> s.withFiles(null, false)); // file search goes back to MediaStore
            // Apps and contacts stay loaded; anything missing is built the old way on the next open.
        }
        return on;
    }

    /** Called from the crash handler. A crash in index code turns the index off for the next start. */
    public static void onCrash(Context ctx, Throwable e) {
        String trace = DebugLog.stackTrace(e);
        if (trace.contains("IndexSync") || trace.contains("IndexDatabase") || trace.contains("FileIndex")
                || trace.contains("IndexSnapshot")) {
            prefs(ctx).edit().putBoolean(PREF_CRASH_OFF, true).commit();
        }
    }

    // ---- change signals (any thread) ----

    public static void appsChanged(Context ctx) {
        if (!sActive) return;
        final Context app = ctx.getApplicationContext();
        synchronized (IndexSync.class) {
            if (sPendingApps != null) sPendingApps.cancel(false);
            sPendingApps = WRITER.schedule(() -> run("apps", () -> refreshApps(app)), APPS_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    public static void contactsChanged(Context ctx) {
        if (!sActive) return;
        final Context app = ctx.getApplicationContext();
        synchronized (IndexSync.class) {
            if (sPendingContacts != null) sPendingContacts.cancel(false);
            sPendingContacts = WRITER.schedule(() -> run("contacts", () -> refreshContacts(app)), CONTACTS_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    public static void filesChanged(Context ctx) {
        if (!sActive) return;
        final Context app = ctx.getApplicationContext();
        synchronized (IndexSync.class) {
            if (sPendingFiles != null) sPendingFiles.cancel(false);
            sPendingFiles = WRITER.schedule(() -> run("files", () -> syncFiles(app)), FILES_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** The screen rebuilt the app lists itself: save them for the next cold start. */
    public static void saveApps(Context ctx) {
        if (!sActive) return;
        final Context app = ctx.getApplicationContext();
        WRITER.execute(() -> run("save apps", () -> writeApps(app)));
    }

    /** Idle job (already on a background thread): full file reconcile plus database upkeep. Blocks until done. */
    public static void idleMaintenance(Context ctx) {
        if (!sActive) return;
        final Context app = ctx.getApplicationContext();
        try {
            WRITER.submit(() -> run("idle", () -> {
                syncFiles(app);
                IndexDatabase.get(app).optimize();
            })).get(5, TimeUnit.MINUTES);
        } catch (Exception e) {
            DebugLog.e("index", "idle maintenance did not finish", e);
        }
    }

    // ---- jobs (writer thread only) ----

    private static void run(String name, Job job) {
        if (!sActive) return;
        long t0 = SystemClock.uptimeMillis();
        try {
            job.run();
        } catch (Throwable t) {
            sLastError = name + " at " + new java.util.Date() + ": " + t;
            DebugLog.e("index", name + " failed after " + (SystemClock.uptimeMillis() - t0) + " ms", t);
            if ("hydrate".equals(name) || "files".equals(name) || "idle".equals(name)) {
                SearchIndex.update(s -> s.withFiles(null, false)); // MediaStore search, as before
            }
        }
    }

    private static void hydrate(Context app) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        IndexDatabase db = IndexDatabase.get(app);
        List<AppEntry> apps = db.loadApps(IndexDatabase.TYPE_APP);
        List<AppEntry> searchable = db.loadApps(IndexDatabase.TYPE_APP_SEARCH);
        if (apps != null) {
            List<AppEntry> se = searchable != null ? searchable : Collections.emptyList();
            SearchIndex.update(s -> s.apps == null ? s.withApps(apps, se) : s);
        }
        int contacts = -1;
        if (db.metaLong("contacts_saved_at") > 0) {
            List<ContactBook.Entry> c = db.loadContacts();
            contacts = c.size();
            SearchIndex.update(s -> s.contacts == null ? s.withContacts(c) : s);
        }
        String files;
        long fileCount = db.count(IndexDatabase.TYPE_FILE, IndexDatabase.TYPE_FOLDER);
        if (db.metaLong("files_full_at") == 0) {
            files = "none saved";
        } else if (fileCount > FileIndex.MEMORY_LIMIT) {
            SearchIndex.update(s -> s.withFiles(null, true));
            files = fileCount + " (database mode)";
        } else {
            List<FileIndex.Entry> f = db.loadFiles();
            SearchIndex.update(s -> s.withFiles(f, false));
            files = String.valueOf(f.size());
        }
        SearchIndex.dropResults();
        sLastHydrate = "apps " + (apps != null ? apps.size() : "none") + ", contacts " + (contacts >= 0 ? contacts : "none")
                + ", files " + files + " in " + (SystemClock.uptimeMillis() - t0) + " ms";
        DebugLog.i("index", "hydrate: " + sLastHydrate);
    }

    private static void refreshApps(Context app) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        SearchIndex.rebuildApps(app);
        writeApps(app);
        IndexSnapshot s = SearchIndex.snap();
        sLastApps = s.apps.size() + " apps, " + s.searchable.size() + " searchable in " + (SystemClock.uptimeMillis() - t0) + " ms at " + new java.util.Date();
        DebugLog.i("index", "apps: " + sLastApps);
    }

    private static void writeApps(Context app) {
        IndexSnapshot s = SearchIndex.snap();
        if (s.apps == null || s.searchable == null) return;
        IndexDatabase.get(app).replaceApps(s.apps, s.searchable);
    }

    private static void refreshContacts(Context app) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        List<ContactBook.Entry> list = ContactDirectory.load(app);
        SearchIndex.update(s -> s.withContacts(list));
        SearchIndex.dropResults();
        IndexDatabase db = IndexDatabase.get(app);
        db.replaceContacts(list);
        db.putMeta("contacts_saved_at", String.valueOf(System.currentTimeMillis()));
        sLastContacts = list.size() + " numbers in " + (SystemClock.uptimeMillis() - t0) + " ms at " + new java.util.Date();
        DebugLog.i("index", "contacts: " + sLastContacts);
    }

    public static boolean hasFileAccess(Context ctx) {
        return Build.VERSION.SDK_INT >= 30
                ? Environment.isExternalStorageManager()
                : ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * First run (or MediaStore was reset): scan every file. After that only what changed since the
     * last watermark, plus a cheap id-only pass that drops deleted files.
     */
    private static void syncFiles(Context app) throws Exception {
        if (!hasFileAccess(app)) {
            sLastFiles = "skipped: no file access at " + new java.util.Date();
            DebugLog.i("index", "files: " + sLastFiles);
            return;
        }
        long t0 = SystemClock.uptimeMillis();
        IndexDatabase db = IndexDatabase.get(app);
        Uri filesUri = MediaStore.Files.getContentUri("external");
        String version = Build.VERSION.SDK_INT >= 29 ? MediaStore.getVersion(app) : "";
        // Generation numbers are per storage volume; with an SD card a single watermark could skip changes.
        boolean useGeneration = Build.VERSION.SDK_INT >= 30 && MediaStore.getExternalVolumeNames(app).size() == 1;
        boolean full = db.metaLong("files_full_at") == 0 || !version.equals(db.meta("files_ms_version"))
                || useGeneration != "1".equals(db.meta("files_by_generation"));
        long lastGen = full ? 0 : db.metaLong("files_last_gen");
        long lastDate = full ? 0 : db.metaLong("files_last_date");

        List<String> cols = new ArrayList<>();
        cols.add(MediaStore.Files.FileColumns._ID);
        cols.add(MediaStore.Files.FileColumns.DISPLAY_NAME);
        cols.add(MediaStore.Files.FileColumns.MIME_TYPE);
        cols.add(MediaStore.Files.FileColumns.RELATIVE_PATH);
        cols.add(MediaStore.Files.FileColumns.DATA);
        cols.add(MediaStore.Files.FileColumns.DATE_MODIFIED);
        cols.add(MediaStore.Files.FileColumns.DATE_ADDED);
        if (useGeneration) cols.add(MediaStore.MediaColumns.GENERATION_MODIFIED);

        String selection = null;
        String[] args = null;
        if (!full) {
            if (useGeneration) {
                selection = MediaStore.MediaColumns.GENERATION_MODIFIED + " > ?";
                args = new String[]{String.valueOf(lastGen)};
            } else {
                // Seconds; ">=" re-reads the last second (upsert is harmless). DATE_ADDED catches copies that keep an old mtime.
                selection = MediaStore.Files.FileColumns.DATE_MODIFIED + " >= ? OR " + MediaStore.Files.FileColumns.DATE_ADDED + " >= ?";
                args = new String[]{String.valueOf(lastDate), String.valueOf(lastDate)};
            }
        }

        List<FileIndex.Entry> changed = new ArrayList<>();
        Set<Long> deleted = new HashSet<>();
        long maxGen = lastGen, maxDate = lastDate;
        int scanned = 0;
        try (Cursor c = app.getContentResolver().query(filesUri, cols.toArray(new String[0]), selection, args, null)) {
            if (c == null) throw new IllegalStateException("MediaStore returned no cursor");
            while (c.moveToNext()) {
                scanned++;
                long id = c.getLong(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                String relPath = c.getString(3);
                String path = c.getString(4);
                long modified = c.getLong(5);
                long added = c.getLong(6);
                long gen = useGeneration ? c.getLong(7) : 0;
                if (gen > maxGen) maxGen = gen;
                if (modified > maxDate) maxDate = modified;
                if (added > maxDate) maxDate = added;
                boolean hidden = name == null || name.isEmpty()
                        || (relPath != null && relPath.toLowerCase(Locale.ROOT).startsWith("android/"))
                        || DeviceSearch.isInsideAndroidFolder(relPath, path);
                if (hidden) {
                    deleted.add(id); // renamed to nothing or moved under Android/: drop any saved copy
                    continue;
                }
                boolean isDir = mime == null && path != null && !path.isEmpty() && new File(path).isDirectory();
                changed.add(new FileIndex.Entry(id, name, mime, relPath, path, isDir, modified, gen));
            }
        }

        if (!full) {
            // Watermarks never see deletions: compare ids.
            Set<Long> live = new HashSet<>();
            try (Cursor c = app.getContentResolver().query(filesUri,
                    new String[]{MediaStore.Files.FileColumns._ID}, null, null, null)) {
                if (c == null) throw new IllegalStateException("MediaStore returned no id cursor");
                while (c.moveToNext()) live.add(c.getLong(0));
            }
            for (Long id : db.fileIds()) if (!live.contains(id)) deleted.add(id);
        }

        if (full) {
            db.putMeta("files_full_at", "0"); // a crash mid-scan means the next start scans again
            db.clearFiles();
        }
        db.writeFiles(changed, deleted);
        db.putMeta("files_last_gen", String.valueOf(maxGen));
        db.putMeta("files_last_date", String.valueOf(maxDate));
        db.putMeta("files_ms_version", version);
        db.putMeta("files_by_generation", useGeneration ? "1" : "0");
        if (full) db.putMeta("files_full_at", String.valueOf(System.currentTimeMillis()));

        long total = db.count(IndexDatabase.TYPE_FILE, IndexDatabase.TYPE_FOLDER);
        String mode;
        if (total > FileIndex.MEMORY_LIMIT) {
            SearchIndex.update(s -> s.withFiles(null, true));
            mode = "database";
        } else {
            List<FileIndex.Entry> cur = SearchIndex.snap().files;
            List<FileIndex.Entry> next = (full || cur == null) ? db.loadFiles() : FileIndex.apply(cur, changed, deleted);
            SearchIndex.update(s -> s.withFiles(next, false));
            mode = "memory";
        }
        sLastFiles = (full ? "full" : "delta") + (useGeneration ? " by generation" : " by date")
                + ": scanned " + scanned + ", changed " + changed.size() + ", removed " + deleted.size()
                + ", total " + total + " (" + mode + ") in " + (SystemClock.uptimeMillis() - t0) + " ms at " + new java.util.Date();
        DebugLog.i("index", "files: " + sLastFiles);
    }

    private static void observeFiles(Context app) {
        synchronized (IndexSync.class) {
            if (sObserving) return;
            sObserving = true;
        }
        try {
            app.getContentResolver().registerContentObserver(MediaStore.Files.getContentUri("external"), true,
                    new ContentObserver(null) {
                        @Override
                        public void onChange(boolean selfChange) {
                            filesChanged(app);
                        }
                    });
        } catch (Throwable t) {
            DebugLog.e("index", "could not watch MediaStore", t);
        }
    }

    // ---- diagnostics ----

    /** source: 0 memory, 1 database, 2 MediaStore. */
    public static void noteFileSearch(int source, long ms) {
        synchronized (sSearches) {
            sSearches[source]++;
        }
        if (ms > sSlowestSearchMs) sSlowestSearchMs = ms;
        if (ms > 80) DebugLog.i("search", "slow file search: " + ms + " ms from " + (source == 0 ? "memory" : source == 1 ? "database" : "MediaStore"));
    }

    public static String status(Context ctx) {
        StringBuilder sb = new StringBuilder();
        SharedPreferences p = prefs(ctx);
        sb.append("active ").append(sActive)
          .append(", enabled pref ").append(p.getBoolean(PREF_ENABLED, true))
          .append(", off after crash ").append(p.getBoolean(PREF_CRASH_OFF, false))
          .append(", file access ").append(hasFileAccess(ctx)).append('\n');
        IndexSnapshot s = SearchIndex.snap();
        sb.append("memory: apps ").append(size(s.apps)).append(", searchable ").append(size(s.searchable))
          .append(", contacts ").append(size(s.contacts))
          .append(", settings ").append(size(s.settings)).append(", actions ").append(size(s.actions))
          .append(", files ").append(s.files != null ? String.valueOf(s.files.size()) : s.filesInDatabase ? "in database" : "not loaded")
          .append('\n');
        synchronized (sSearches) {
            sb.append("file searches: memory ").append(sSearches[0]).append(", database ").append(sSearches[1])
              .append(", MediaStore ").append(sSearches[2]).append(", slowest ").append(sSlowestSearchMs).append(" ms\n");
        }
        sb.append("last hydrate: ").append(sLastHydrate).append('\n')
          .append("last apps: ").append(sLastApps).append('\n')
          .append("last contacts: ").append(sLastContacts).append('\n')
          .append("last files: ").append(sLastFiles).append('\n')
          .append("last error: ").append(sLastError).append('\n');
        try {
            File f = ctx.getDatabasePath("spotlight_index.db");
            IndexDatabase db = IndexDatabase.get(ctx);
            sb.append("db: ").append(f.length() / 1024).append(" KB, apps ")
              .append(db.count(IndexDatabase.TYPE_APP, IndexDatabase.TYPE_APP_SEARCH))
              .append(", contacts ").append(db.count(IndexDatabase.TYPE_CONTACT))
              .append(", files ").append(db.count(IndexDatabase.TYPE_FILE))
              .append(", folders ").append(db.count(IndexDatabase.TYPE_FOLDER))
              .append(", full scan at ").append(db.metaLong("files_full_at"))
              .append(", gen ").append(db.metaLong("files_last_gen"))
              .append(", by generation ").append(db.meta("files_by_generation"))
              .append('\n');
        } catch (Throwable t) {
            sb.append("db: unreadable: ").append(t).append('\n');
        }
        return sb.toString();
    }

    private static String size(List<?> l) {
        return l == null ? "-" : String.valueOf(l.size());
    }

    private IndexSync() {}
}
