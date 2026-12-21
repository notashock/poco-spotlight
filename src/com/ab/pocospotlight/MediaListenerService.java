package com.ab.pocospotlight;

import com.ab.pocospotlight.health.*;

import android.content.ComponentName;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Enabling this under Notification access lets search read the playing track, and keeps the clock
 * widget's music controls in step with every player while access is on.
 */
public class MediaListenerService extends NotificationListenerService {

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<MediaController, MediaController.Callback> watched = new HashMap<>();
    private final Runnable push = () -> ClockWidgetProvider.refresh(this);
    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::watch;
    private MediaSessionManager msm;

    @Override
    public void onListenerConnected() {
        try {
            msm = getSystemService(MediaSessionManager.class);
            ComponentName me = new ComponentName(this, MediaListenerService.class);
            msm.addOnActiveSessionsChangedListener(sessions, me, main);
            watch(msm.getActiveSessions(me));
            DebugLog.i("media", "listener connected");
        } catch (RuntimeException e) {
            DebugLog.e("media", "session listener failed", e);
        }
    }

    @Override
    public void onListenerDisconnected() {
        if (msm != null) {
            try {
                msm.removeOnActiveSessionsChangedListener(sessions);
            } catch (RuntimeException ignored) {
            }
        }
        watch(null);
    }

    private void watch(List<MediaController> list) {
        for (Map.Entry<MediaController, MediaController.Callback> e : watched.entrySet()) e.getKey().unregisterCallback(e.getValue());
        watched.clear();
        if (list != null) {
            for (MediaController c : list) {
                MediaController.Callback cb = callbackFor(c);
                c.registerCallback(cb, main);
                watched.put(c, cb);
            }
        }
        changed();
    }

    /** Players report position every second or so; only a change of play state or track redraws the widget. */
    private MediaController.Callback callbackFor(MediaController c) {
        return new MediaController.Callback() {
            int lastState = stateOf(c.getPlaybackState());

            @Override
            public void onPlaybackStateChanged(PlaybackState state) {
                int s = stateOf(state);
                if (s == lastState) return;
                lastState = s;
                changed();
            }

            @Override
            public void onMetadataChanged(MediaMetadata metadata) {
                changed();
            }

            @Override
            public void onSessionDestroyed() {
                changed();
            }
        };
    }

    private static int stateOf(PlaybackState st) {
        return st == null ? -1 : st.getState();
    }

    /** Players fire several callbacks per track change; one widget update covers them. */
    private void changed() {
        main.removeCallbacks(push);
        main.postDelayed(push, 250);
    }
}
