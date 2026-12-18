package com.ab.pocospotlight;

import com.ab.pocospotlight.health.*;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.widget.RemoteViews;

import java.util.Calendar;
import java.util.List;

/**
 * Clock pill. While music plays the greeting and mic give way to the track and prev / play-pause / next.
 * MediaListenerService calls refresh() when playback changes; needs Notification access to see sessions.
 */
public class ClockWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_MEDIA = "com.ab.pocospotlight.CLOCK_MEDIA";
    private static final String EXTRA_KEY = "media_key";
    private static final int KEY_PREV = 1, KEY_TOGGLE = 2, KEY_NEXT = 3;
    // shortcut: a paused player stays on the widget until the next refresh after this; add an alarm if it lingers.
    private static final long PAUSED_KEEP_MS = 10 * 60_000L;
    private static String sLastKey;

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (ACTION_MEDIA.equals(action)) {
            Context app = context.getApplicationContext();
            sLastKey = null; // always redraw after a tap, even if the player reports nothing new
            sendMediaKey(app, intent.getIntExtra(EXTRA_KEY, 0));
            // The player's callback usually refreshes us; this covers players that report late or never.
            PendingResult result = goAsync();
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                refresh(app);
                result.finish();
            }, 450);
        } else if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            sLastKey = null;
            refresh(context);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        sLastKey = null;
        refresh(context);
    }

    /** Rebuilds every clock widget; skipped when nothing visible changed. */
    public static void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, ClockWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        String greeting = greetingForHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
        MediaController c = activeController(ctx);
        PlaybackState st = c == null ? null : c.getPlaybackState();
        boolean show = shouldShow(st);
        boolean playing = show && isPlaying(st);
        String title = "", artist = "";
        if (show) {
            MediaMetadata md = c.getMetadata();
            if (md != null) {
                title = firstNonEmpty(md.getString(MediaMetadata.METADATA_KEY_TITLE),
                        md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
                artist = firstNonEmpty(md.getString(MediaMetadata.METADATA_KEY_ARTIST),
                        md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST), md.getString(MediaMetadata.METADATA_KEY_ALBUM));
            }
            if (title.isEmpty()) title = appLabel(ctx, c.getPackageName());
        }
        String key = greeting + '|' + show + '|' + playing + '|' + title + '|' + artist + '|' + (c == null ? "" : c.getPackageName());
        if (key.equals(sLastKey)) return;

        RemoteViews views = new RemoteViews(ctx.getPackageName(), R.layout.widget_clock);
        views.setTextViewText(R.id.clock_greeting, greeting);
        views.setOnClickPendingIntent(R.id.widget_root, searchIntent(ctx, false, 0));
        views.setOnClickPendingIntent(R.id.widget_btn_mic, searchIntent(ctx, true, 1));
        views.setViewVisibility(R.id.clock_info, show ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widget_btn_mic, show ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.clock_media, show ? View.VISIBLE : View.GONE);
        if (show) {
            views.setTextViewText(R.id.clock_media_title, title);
            views.setTextViewText(R.id.clock_media_artist, artist);
            views.setViewVisibility(R.id.clock_media_artist, artist.isEmpty() ? View.GONE : View.VISIBLE);
            views.setImageViewResource(R.id.clock_media_play, playing ? R.drawable.ic_media_pause : R.drawable.ic_media_play);
            views.setContentDescription(R.id.clock_media_play, playing ? "Pause" : "Play");
            views.setOnClickPendingIntent(R.id.clock_media_prev, mediaIntent(ctx, KEY_PREV));
            views.setOnClickPendingIntent(R.id.clock_media_play, mediaIntent(ctx, KEY_TOGGLE));
            views.setOnClickPendingIntent(R.id.clock_media_next, mediaIntent(ctx, KEY_NEXT));
            PendingIntent player = playerIntent(ctx, c);
            if (player != null) views.setOnClickPendingIntent(R.id.clock_media_text, player);
        }
        try {
            awm.updateAppWidget(ids, views);
            sLastKey = key;
            DebugLog.i("media", "clock widget: " + (show ? (playing ? "playing " : "paused ") + c.getPackageName() : "clock only"));
        } catch (RuntimeException e) {
            DebugLog.e("widget", "clock widget update failed", e); // never crash the media listener
        }
    }

    /** The playing session, else the most recent one; null without Notification access. */
    public static MediaController activeController(Context ctx) {
        try {
            MediaSessionManager msm = ctx.getSystemService(MediaSessionManager.class);
            if (msm == null) return null;
            List<MediaController> sessions = msm.getActiveSessions(new ComponentName(ctx, MediaListenerService.class));
            MediaController first = null;
            for (MediaController c : sessions) {
                if (isPlaying(c.getPlaybackState())) return c;
                if (first == null) first = c;
            }
            return first;
        } catch (SecurityException e) {
            return null; // Notification access not granted
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isPlaying(PlaybackState st) {
        if (st == null) return false;
        int s = st.getState();
        return s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING || s == PlaybackState.STATE_CONNECTING;
    }

    /** Playing, or paused recently enough that the user may want to resume from the widget. */
    private static boolean shouldShow(PlaybackState st) {
        if (st == null) return false;
        if (isPlaying(st)) return true;
        return st.getState() == PlaybackState.STATE_PAUSED
                && SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime() < PAUSED_KEEP_MS;
    }

    /** Same path as the search now-playing card, which works with every player tried: media button events. */
    private static void sendMediaKey(Context ctx, int key) {
        int code = key == KEY_PREV ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                : key == KEY_NEXT ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        MediaController c = activeController(ctx);
        boolean sent = false;
        if (c != null) {
            try {
                sent = c.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code))
                        & c.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
            } catch (RuntimeException e) {
                DebugLog.e("media", "widget key to " + c.getPackageName() + " failed", e);
            }
        }
        if (!sent) { // no session access, or the player refused: let the system route the key
            AudioManager am = ctx.getSystemService(AudioManager.class);
            if (am != null) {
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
            }
        }
        DebugLog.i("media", "widget key " + key + " -> " + (c == null ? "no session" : c.getPackageName())
                + (sent ? " (session)" : " (system)"));
    }

    /** For the debug log: access, sessions and what the widget last showed. */
    public static String status(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("clock widgets ").append(AppWidgetManager.getInstance(ctx)
                .getAppWidgetIds(new ComponentName(ctx, ClockWidgetProvider.class)).length);
        try {
            MediaSessionManager msm = ctx.getSystemService(MediaSessionManager.class);
            List<MediaController> list = msm.getActiveSessions(new ComponentName(ctx, MediaListenerService.class));
            sb.append(", notification access yes, sessions ").append(list.size());
            for (MediaController c : list) {
                PlaybackState st = c.getPlaybackState();
                sb.append("\n  ").append(c.getPackageName()).append(" state ").append(st == null ? "none" : st.getState());
            }
        } catch (SecurityException e) {
            sb.append(", notification access NO (widget cannot see players)");
        } catch (RuntimeException e) {
            sb.append(", sessions error ").append(e);
        }
        sb.append("\nlast shown: ").append(sLastKey);
        return sb.toString();
    }

    private static PendingIntent mediaIntent(Context ctx, int key) {
        Intent i = new Intent(ctx, ClockWidgetProvider.class).setAction(ACTION_MEDIA).putExtra(EXTRA_KEY, key);
        return PendingIntent.getBroadcast(ctx, 10 + key, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Tapping the track opens the player: its own session screen, else its launcher activity. */
    private static PendingIntent playerIntent(Context ctx, MediaController c) {
        PendingIntent session = c.getSessionActivity();
        if (session != null) return session;
        Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        if (launch == null) return null;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return PendingIntent.getActivity(ctx, 20, launch, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent searchIntent(Context ctx, boolean mic, int requestCode) {
        Intent i = new Intent(ctx, SpotlightActivity.class);
        i.setAction(mic ? "com.ab.pocospotlight.OPEN_VOICE" : "com.ab.pocospotlight.OPEN_SEARCH");
        i.putExtra(SpotlightActivity.EXTRA_START_MIC, mic);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String appLabel(Context ctx, String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return "Now playing";
        }
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    private static String greetingForHour(int hour) {
        if (hour >= 5 && hour < 12) return "Good Morning";
        if (hour >= 12 && hour < 17) return "Good Afternoon";
        if (hour >= 17 && hour < 21) return "Good Evening";
        return "Good Night";
    }
}
