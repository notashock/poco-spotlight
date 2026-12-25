package com.ab.pocospotlight.update;

import com.ab.pocospotlight.*;
import com.ab.pocospotlight.health.*;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Updates Spotlight from its GitHub releases: asks for the latest release, downloads its APK, checks it and
 * hands it to Android's installer. Android 12+ installs it without asking once "Install unknown apps" is
 * allowed; older or stricter phones show a confirmation, offered in a notification.
 * Everything blocking here runs on its own thread, never on the search executor.
 */
public final class AppUpdater {

    private static final String LATEST = "https://api.github.com/repos/notashock/poco-spotlight/releases/latest";
    private static final String PREFS = "app_update";
    private static final String KEY_AUTO = "auto";
    private static final String KEY_CHECKED_AT = "checked_at";
    private static final String KEY_STATUS = "status";
    private static final String KEY_LATEST = "latest_tag";
    private static final String KEY_NOTICED = "noticed_tag";
    private static final String KEY_BLOCKED = "blocked_tag";
    private static final String KEY_SESSION = "session_id";
    private static final String CHANNEL = "update";
    private static final int NOTIFICATION_ID = 2; // 1 is AppHealth's
    private static final int TIMEOUT_MS = 15_000;
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    private static final AtomicBoolean RUNNING = new AtomicBoolean();

    public static boolean isAuto(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO, true);
    }

    public static void setAuto(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_AUTO, on).apply();
        UpdateService.sync(ctx);
    }

    /** Whether the user allowed Spotlight under "Install unknown apps". */
    public static boolean canInstall(Context ctx) {
        return ctx.getPackageManager().canRequestPackageInstalls();
    }

    /** When GitHub last answered, or 0. */
    public static long checkedAt(Context ctx) {
        return prefs(ctx).getLong(KEY_CHECKED_AT, 0);
    }

    /** The newer release found by the last check, or null. */
    public static String available(Context ctx) {
        String tag = prefs(ctx).getString(KEY_LATEST, null);
        return UpdatePolicy.isNewer(tag, installed(ctx).versionName) ? tag : null;
    }

    /** One line for App info. */
    public static String status(Context ctx) {
        String s = prefs(ctx).getString(KEY_STATUS, null);
        if (s != null) return s;
        return available(ctx) != null ? available(ctx) + " is available" : checkedAt(ctx) == 0 ? "Not checked yet" : "Up to date";
    }

    /** Looks for a newer release and only remembers it. Blocking. */
    public static void check(Context ctx) {
        if (!RUNNING.compareAndSet(false, true)) return;
        try {
            latest(ctx);
        } catch (Throwable t) {
            failed(ctx, "Check failed", t);
        } finally {
            RUNNING.set(false);
        }
    }

    /**
     * Looks for a newer release and installs it. Blocking. manual: the user tapped Update.
     * cancelled is asked again before anything is installed, because installing closes Spotlight.
     */
    public static void update(Context ctx, boolean manual, BooleanSupplier cancelled) {
        if (!RUNNING.compareAndSet(false, true)) return;
        File apk = new File(ctx.getCacheDir(), "update.apk");
        try {
            JSONObject release = latest(ctx);
            String tag = release.getString("tag_name");
            SharedPreferences p = prefs(ctx);
            PackageInfo mine = installed(ctx);
            switch (UpdatePolicy.decide(tag, mine.versionName, manual, canInstall(ctx),
                    p.getString(KEY_NOTICED, null), p.getString(KEY_BLOCKED, null))) {
                case ASK_PERMISSION:
                    p.edit().putString(KEY_NOTICED, tag).apply();
                    if (!manual) notify(ctx, "Spotlight " + tag + " is available",
                            "Tap to allow Spotlight to install its own updates.", appInfo(ctx));
                    return;
                case INSTALL:
                    break;
                default:
                    return;
            }
            JSONObject asset = asset(release);
            String url = asset.getString("browser_download_url");
            String digest = asset.optString("digest", null);
            long size = asset.getLong("size");
            String bad = UpdatePolicy.rejectAsset(url, size, digest);
            if (bad == null) {
                String sha = download(url, apk, size, cancelled);
                if (sha == null) return; // the phone woke up; the next idle run starts over
                PackageInfo got = ctx.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
                bad = UpdatePolicy.rejectApk(digest, sha, mine.packageName, got == null ? null : got.packageName,
                        mine.versionCode, got == null ? 0 : got.versionCode);
            }
            if (bad != null) {
                p.edit().putString(KEY_BLOCKED, tag).putString(KEY_STATUS, tag + " not installed: " + bad).apply();
                DebugLog.i("update", tag + " refused: " + bad);
                return;
            }
            if (cancelled.getAsBoolean()) return;
            DebugLog.i("update", "installing " + tag + (manual ? " (manual)" : " (automatic)"));
            install(ctx, apk, tag, manual);
        } catch (Throwable t) {
            failed(ctx, "Update failed", t);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            apk.delete();
            RUNNING.set(false);
        }
    }

    /** Android's answer to an install, delivered to UpdateReceiver (in the new version after a success). */
    public static void onInstallResult(Context ctx, Intent result) {
        // Dropping an unconfirmed session also reports back: only the newest install's answer counts.
        if (result.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != prefs(ctx).getInt(KEY_SESSION, -2)) return;
        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String tag = result.getStringExtra(UpdateReceiver.EXTRA_TAG);
        boolean manual = result.getBooleanExtra(UpdateReceiver.EXTRA_MANUAL, false);
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = result.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ed.putString(KEY_BLOCKED, tag).putString(KEY_STATUS, tag + " is waiting for you to confirm").apply();
            if (manual) {
                try {
                    ctx.startActivity(confirm); // App info is on screen
                } catch (RuntimeException e) {
                    DebugLog.e("update", "couldn't open the install screen", e);
                }
            } else {
                notify(ctx, "Spotlight " + tag + " is ready", "Tap to install the update.", PendingIntent.getActivity(
                        ctx, 41, confirm, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            }
            return;
        }
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIFICATION_ID);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            ed.remove(KEY_STATUS).remove(KEY_BLOCKED).remove(KEY_NOTICED).apply();
            DebugLog.i("update", "installed " + tag);
            return;
        }
        String why = status == PackageInstaller.STATUS_FAILURE_ABORTED ? "cancelled"
                : status == PackageInstaller.STATUS_FAILURE_STORAGE ? "not enough storage"
                : status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INVALID
                ? "Android refused the file" : "Android's installer failed";
        // Storage can free up by itself; anything else would fail or ask again every night.
        if (status != PackageInstaller.STATUS_FAILURE_STORAGE) ed.putString(KEY_BLOCKED, tag);
        ed.putString(KEY_STATUS, tag + " not installed: " + why).apply();
        DebugLog.i("update", tag + " failed, status " + status + ": "
                + result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
    }

    // ---------------------------------------------------------------- steps

    private static JSONObject latest(Context ctx) throws Exception {
        HttpURLConnection c = open(LATEST);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > MAX_JSON_BYTES) throw new IOException("release answer too large");
            }
            JSONObject release = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            prefs(ctx).edit().putString(KEY_LATEST, release.getString("tag_name"))
                    .putLong(KEY_CHECKED_AT, System.currentTimeMillis()).remove(KEY_STATUS).apply();
            return release;
        } finally {
            c.disconnect();
        }
    }

    private static JSONObject asset(JSONObject release) throws Exception {
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            if (UpdatePolicy.ASSET_NAME.equals(assets.getJSONObject(i).optString("name"))) return assets.getJSONObject(i);
        }
        throw new IOException("the release has no " + UpdatePolicy.ASSET_NAME + " yet");
    }

    /** Saves the file and returns its SHA-256, or null when cancelled. */
    private static String download(String url, File to, long size, BooleanSupplier cancelled) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[32 * 1024];
            long total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                if (cancelled.getAsBoolean()) return null;
                if ((total += n) > size) throw new IOException("download is larger than the release says");
                out.write(buf, 0, n);
                sha.update(buf, 0, n);
            }
        } finally {
            c.disconnect();
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : sha.digest()) hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return hex.toString();
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(); // follows GitHub's https redirect
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setRequestProperty("User-Agent", "Spotlight-Updater");
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new IOException("GitHub answered " + code);
        }
        return c;
    }

    private static void install(Context ctx, File apk, String tag, boolean manual) throws IOException {
        PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
        prefs(ctx).edit().remove(KEY_SESSION).apply();
        for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
            try {
                installer.abandonSession(old.getSessionId()); // an earlier try nobody confirmed
            } catch (Exception ignored) {
            }
        }
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(ctx.getPackageName());
        params.setSize(apk.length());
        params.setInstallReason(PackageManager.INSTALL_REASON_USER);
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[32 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent done = new Intent(ctx, UpdateReceiver.class)
                    .putExtra(UpdateReceiver.EXTRA_TAG, tag).putExtra(UpdateReceiver.EXTRA_MANUAL, manual);
            // Mutable: Android adds the result to it. Safe because it names our own, unexported receiver.
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            prefs(ctx).edit().putInt(KEY_SESSION, id).commit(); // commit: a success closes this process at once
            session.commit(PendingIntent.getBroadcast(ctx, id, done, flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            try {
                installer.abandonSession(id);
            } catch (Exception ignored) {
            }
            throw e;
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void failed(Context ctx, String what, Throwable t) {
        boolean offline = t instanceof java.net.UnknownHostException || t instanceof java.net.ConnectException
                || t instanceof java.net.SocketTimeoutException;
        prefs(ctx).edit().putString(KEY_STATUS, what + ": " + (offline ? "no connection" : t.getMessage())).apply();
        if (offline) DebugLog.i("update", what + ", no connection");
        else DebugLog.e("update", what, t);
    }

    private static PackageInfo installed(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e); // this app is installed
        }
    }

    private static PendingIntent appInfo(Context ctx) {
        Intent open = new Intent(ctx, WellbeingActivity.class).putExtra(WellbeingActivity.EXTRA_TAB, 1)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx, 42, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Silent if notifications are off; App info shows the same update with a button. */
    private static void notify(Context ctx, String title, String text, PendingIntent tap) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null || !nm.areNotificationsEnabled()) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW));
        nm.notify(NOTIFICATION_ID, new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_insights)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build());
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private AppUpdater() {}
}
