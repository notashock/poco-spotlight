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

import java.util.ArrayList;
import java.util.List;

/**
 * Enabling this under Notification access lets search read the playing track, and keeps the clock
 * widget's music controls in step with every player while access is on.
 */
public class MediaListenerService extends NotificationListenerService {

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<MediaController> watched = new ArrayList<>();
    private final Runnable push = () -> ClockWidgetProvider.refresh(this);
    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::watch;
    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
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
        for (MediaController c : watched) c.unregisterCallback(callback);
        watched.clear();
        if (list != null) {
            for (MediaController c : list) {
                c.registerCallback(callback, main);
                watched.add(c);
            }
        }
        changed();
    }

    /** Players fire several callbacks per track change; one widget update covers them. */
    private void changed() {
        main.removeCallbacks(push);
        main.postDelayed(push, 250);
    }
}
