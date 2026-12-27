package com.ab.pocospotlight;

import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.water.WaterAlarm;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.widget.RemoteViews;

import java.util.Calendar;
import java.util.Date;
import java.util.List;

/**
 * Clock with a layout for each size class: time and date in one short row, the pill in one wide row, a dial
 * from two rows up, and dial plus digits when that is wide too. Tapping the dial changes its shape; tapping
 * elsewhere opens search. While music plays the pill's greeting and mic give way to the track and its controls.
 * MediaListenerService calls refresh() when playback changes; needs Notification access to see sessions.
 */
public class ClockWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_MEDIA = "com.ab.pocospotlight.CLOCK_MEDIA";
    private static final String ACTION_GREETING = "com.ab.pocospotlight.CLOCK_GREETING";
    private static final String ACTION_SHAPE = "com.ab.pocospotlight.CLOCK_SHAPE";
    private static final String EXTRA_KEY = "media_key";
    /** Room (dp) for the water reminder in a row of its own, in the dial-and-digits layout and in the pill. */
    private static final int WATER_ROW_MIN_TALL_DP = 115, WATER_ROW_MIN_PILL_DP = 68;
    /** From this width (dp) the whole sentence fits. */
    private static final int WATER_FULL_MIN_DP = 330;
    private static final String PREFS = "clock_widget";
    private static final int[] DIALS = {R.drawable.dial_circle, R.drawable.dial_squircle, R.drawable.dial_flower};
    /** Below this width (dp) the track controls are only play / pause, so the title stays readable. */
    private static final int ALL_CONTROLS_MIN_DP = 300;
    /** Below this width (dp) the pill shows smaller digits without AM / PM next to a track. */
    private static final int FULL_PILL_MIN_DP = 380;
    /** Below this width (dp) one short row has no room for full-size digits next to a button. */
    private static final int SMALL_ROW_MIN_DP = 140;
    /** From this size (dp), about 5x2, the dial-and-digits layout has room for large text. */
    private static final int ROOMY_MIN_WIDTH_DP = 330, ROOMY_MIN_HEIGHT_DP = 150;
    /** Below this height (dp) the date gives way while music plays, so the buttons keep a tall enough row. */
    private static final int MEDIA_DATE_MIN_HEIGHT_DP = 160;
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
            tick(app);
            sLastKey = null; // always redraw after a tap, even if the player reports nothing new
            sendMediaKey(app, intent.getIntExtra(EXTRA_KEY, 0));
            // The player's callback usually refreshes us; this covers players that report late or never.
            PendingResult result = goAsync();
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                refresh(app);
                result.finish();
            }, 450);
        } else if (ACTION_SHAPE.equals(action)) {
            nextShape(context, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0));
            sLastKey = null;
            refresh(context);
        } else if (ACTION_GREETING.equals(action) || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            sLastKey = null;
            refresh(context);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        sLastKey = null;
        refresh(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager awm, int id, Bundle options) {
        sLastKey = null; // resized: another layout may fit
        refresh(context);
    }

    @Override
    public void onDeleted(Context context, int[] ids) {
        SharedPreferences.Editor ed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        for (int id : ids) ed.remove("shape_" + id);
        ed.apply();
    }

    private static int shape(Context ctx, int id) {
        return Math.floorMod(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("shape_" + id, 0), DIALS.length);
    }

    private static void nextShape(Context ctx, int id) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("shape_" + id, (shape(ctx, id) + 1) % DIALS.length).apply();
    }

    /** Rebuilds every clock widget even when its text is the same. */
    static void redraw(Context ctx) {
        sLastKey = null;
        refresh(ctx);
    }

    /** Rebuilds every clock widget; skipped when nothing visible changed. */
    public static void refresh(Context ctx) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        int[] ids = awm.getAppWidgetIds(new ComponentName(ctx, ClockWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        scheduleGreeting(ctx);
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
        long waterAt = WaterAlarm.next();
        String water = waterAt < 0 ? "" : DateFormat.getTimeFormat(ctx).format(new Date(waterAt));
        String key = greeting + '|' + water + '|' + show + '|' + playing + '|' + title + '|' + artist + '|' + (c == null ? "" : c.getPackageName());
        if (key.equals(sLastKey)) return;

        PendingIntent player = show ? playerIntent(ctx, c) : null;
        try {
            for (int id : ids) {
                awm.updateAppWidget(id, build(ctx, id, awm.getAppWidgetOptions(id), greeting, water, show, playing, title, artist, player));
            }
            sLastKey = key;
            DebugLog.i("media", "clock widget: " + (show ? (playing ? "playing " : "paused ") + c.getPackageName() : "clock only"));
        } catch (RuntimeException e) {
            DebugLog.e("widget", "clock widget update failed", e); // never crash the media listener
        }
    }

    /** One widget in the layout for its size. The layouts share view ids; a view a layout lacks is skipped. */
    static RemoteViews build(Context ctx, int id, Bundle options, String greeting, String water, boolean show, boolean playing,
                             String title, String artist, PendingIntent player) {
        WidgetSize size = WidgetSize.of(options, WidgetSize.WIDE);
        int[] dp = WidgetSize.dp(options);
        boolean low = size == WidgetSize.WIDE_TALL && dp[1] < WidgetSize.FULL_HEIGHT_MIN_DP;
        boolean roomy = size == WidgetSize.WIDE_TALL && dp[0] >= ROOMY_MIN_WIDTH_DP && dp[1] >= ROOMY_MIN_HEIGHT_DP;
        // Wide enough for all three buttons: they get a row of their own.
        boolean mediaRow = show && size == WidgetSize.WIDE_TALL && dp[0] >= ALL_CONTROLS_MIN_DP;
        int layout;
        switch (size) {
            case SMALL: layout = R.layout.widget_clock_small; break;
            case SQUARE: layout = R.layout.widget_clock_square; break;
            case WIDE_TALL: layout = mediaRow ? R.layout.widget_clock_tall_media : R.layout.widget_clock_tall; break;
            default: layout = R.layout.widget_clock;
        }
        RemoteViews views = new RemoteViews(ctx.getPackageName(), layout);
        WidgetBackground.apply(ctx, views, R.id.widget_root);
        views.setOnClickPendingIntent(R.id.widget_root, searchIntent(ctx, false, 0));
        views.setOnClickPendingIntent(R.id.widget_btn_mic, searchIntent(ctx, true, 1));
        views.setImageViewResource(R.id.clock_dial_shape, DIALS[shape(ctx, id)]);
        views.setOnClickPendingIntent(R.id.clock_dial, shapeIntent(ctx, id));
        boolean narrowPill = size == WidgetSize.WIDE && dp[0] > 0 && dp[0] < ALL_CONTROLS_MIN_DP;
        boolean tightPill = narrowPill || (show && size == WidgetSize.WIDE && dp[0] > 0 && dp[0] < FULL_PILL_MIN_DP);
        // Set every time: the launcher reuses the old views, with whatever size they had.
        int digits = size == WidgetSize.WIDE_TALL ? (roomy ? 50 : dp[0] < ALL_CONTROLS_MIN_DP || (low && show) ? 28 : low ? 38 : 44)
                : size == WidgetSize.WIDE ? (tightPill ? 30 : 38)
                : show && dp[0] < SMALL_ROW_MIN_DP ? 18 : 24;
        views.setTextViewTextSize(R.id.clock_time, TypedValue.COMPLEX_UNIT_SP, digits);
        if (size == WidgetSize.WIDE_TALL) {
            views.setTextViewTextSize(R.id.clock_date, TypedValue.COMPLEX_UNIT_SP, roomy ? 16 : 13);
            views.setTextViewTextSize(R.id.clock_greeting, TypedValue.COMPLEX_UNIT_SP, roomy ? 17 : 14);
            views.setViewVisibility(R.id.clock_date, show && dp[1] < MEDIA_DATE_MIN_HEIGHT_DP ? View.GONE : View.VISIBLE);
        }
        showWater(views, size, dp, greeting, water, show);
        views.setViewVisibility(R.id.clock_ampm, tightPill ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.clock_search_hint, narrowPill ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.clock_info, show ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.widget_btn_mic, narrowPill || (show && size != WidgetSize.WIDE_TALL) ? View.GONE : View.VISIBLE);
        views.setViewVisibility(R.id.clock_media, show ? View.VISIBLE : View.GONE);
        views.setViewVisibility(R.id.clock_media_title, show ? View.VISIBLE : View.GONE);
        if (show) {
            views.setTextViewText(R.id.clock_media_title, title);
            views.setTextViewText(R.id.clock_media_artist, artist);
            views.setViewVisibility(R.id.clock_media_artist, artist.isEmpty() ? View.GONE : View.VISIBLE);
            int skip = dp[0] > 0 && dp[0] < ALL_CONTROLS_MIN_DP ? View.GONE : View.VISIBLE;
            views.setViewVisibility(R.id.clock_media_prev, skip);
            views.setViewVisibility(R.id.clock_media_next, skip);
            views.setImageViewResource(R.id.clock_media_play, playing ? R.drawable.ic_media_pause : R.drawable.ic_media_play);
            views.setContentDescription(R.id.clock_media_play, playing ? "Pause" : "Play");
            views.setOnClickPendingIntent(R.id.clock_media_prev, mediaIntent(ctx, KEY_PREV));
            views.setOnClickPendingIntent(R.id.clock_media_play, mediaIntent(ctx, KEY_TOGGLE));
            views.setOnClickPendingIntent(R.id.clock_media_next, mediaIntent(ctx, KEY_NEXT));
            // The 5x2 layout has larger tap areas around the icons.
            views.setOnClickPendingIntent(R.id.clock_media_prev_area, mediaIntent(ctx, KEY_PREV));
            views.setOnClickPendingIntent(R.id.clock_media_play_area, mediaIntent(ctx, KEY_TOGGLE));
            views.setOnClickPendingIntent(R.id.clock_media_next_area, mediaIntent(ctx, KEY_NEXT));
            if (player != null) views.setOnClickPendingIntent(R.id.clock_media_text, player);
        }
        return views;
    }

    /**
     * The time of the next water reminder, shortened where the full line would be cut off. Without a spare row it takes
     * the greeting's place. A 2x1 widget has no room for it, and neither has any one-row or 2x2 widget next to a track.
     */
    private static void showWater(RemoteViews views, WidgetSize size, int[] dp, String greeting, String water, boolean show) {
        boolean any = !water.isEmpty(), tall = size == WidgetSize.WIDE_TALL;
        boolean ownRow = any && (tall ? !show && dp[1] >= WATER_ROW_MIN_TALL_DP
                : !show && (size == WidgetSize.SQUARE || dp[1] >= WATER_ROW_MIN_PILL_DP));
        String line = (tall && dp[0] >= WATER_FULL_MIN_DP ? "Next water reminder at " : tall ? "Next water at " : "Water at ") + water;
        views.setTextViewText(R.id.clock_water, line);
        views.setViewVisibility(R.id.clock_water, ownRow ? View.VISIBLE : View.GONE);
        views.setTextViewText(R.id.clock_greeting, !any || ownRow ? greeting : (tall && !show ? "Next water at " : "Water at ") + water);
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

    /**
     * The system's media-key route, as a headset button would: Apple Music ignores both button events
     * and transport controls that this app sends to its session. Explicit pause/play, not a toggle.
     */
    private static void sendMediaKey(Context ctx, int key) {
        MediaController c = activeController(ctx);
        boolean playing = c != null && isPlaying(c.getPlaybackState());
        int code = key == KEY_PREV ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                : key == KEY_NEXT ? KeyEvent.KEYCODE_MEDIA_NEXT
                : playing ? KeyEvent.KEYCODE_MEDIA_PAUSE : KeyEvent.KEYCODE_MEDIA_PLAY;
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am != null) {
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        }
        DebugLog.i("media", "widget key " + KeyEvent.keyCodeToString(code) + " (system), showing "
                + (c == null ? "no session" : c.getPackageName()));
    }

    /** Widgets can't do view haptics, so the tap gets a short click from the vibrator. */
    private static void tick(Context ctx) {
        Vibrator v = ctx.getSystemService(Vibrator.class);
        if (v == null || !v.hasVibrator()) return;
        if (Build.VERSION.SDK_INT >= 29) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
        else v.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE));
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

    private static PendingIntent shapeIntent(Context ctx, int id) {
        Intent i = new Intent(ctx, ClockWidgetProvider.class).setAction(ACTION_SHAPE)
                .setData(Uri.parse("clock:" + id)) // extras alone don't tell two widgets apart
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        return PendingIntent.getBroadcast(ctx, 31, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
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

    static PendingIntent searchIntent(Context ctx, boolean mic, int requestCode) {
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

    /** One non-waking alarm at the next greeting change; no periodic widget updates. */
    private static void scheduleGreeting(Context ctx) {
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am == null) return;
        Calendar next = Calendar.getInstance();
        int h = next.get(Calendar.HOUR_OF_DAY);
        int at = h < 5 ? 5 : h < 12 ? 12 : h < 17 ? 17 : h < 21 ? 21 : 29; // 29 = 5 am tomorrow
        next.set(Calendar.HOUR_OF_DAY, 0);
        next.set(Calendar.MINUTE, 0);
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);
        next.add(Calendar.HOUR_OF_DAY, at);
        Intent i = new Intent(ctx, ClockWidgetProvider.class).setAction(ACTION_GREETING);
        am.set(AlarmManager.RTC, next.getTimeInMillis(),
                PendingIntent.getBroadcast(ctx, 30, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
    }

    private static String greetingForHour(int hour) {
        if (hour >= 5 && hour < 12) return "Good Morning";
        if (hour >= 12 && hour < 17) return "Good Afternoon";
        if (hour >= 17 && hour < 21) return "Good Evening";
        return "Good Night";
    }
}
