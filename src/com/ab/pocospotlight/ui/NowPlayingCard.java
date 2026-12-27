package com.ab.pocospotlight.ui;

import com.ab.pocospotlight.*;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;

/**
 * The now-playing card on the empty search screen: appears while music plays (see PlayerVisibility),
 * and follows the active media session and the music volume while the screen is in front.
 * The screen only calls resume / pause / show / hide.
 */
public final class NowPlayingCard {

    private final Activity act;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final View card;
    private final ImageView btnMediaPlayPause;
    private final SeekBar mediaVolumeSeek;
    private final TextView mediaVolumePct;

    private boolean inFront;
    private boolean emptySearch;
    /** On screen at some point since search came to the front; cleared when it leaves. */
    private boolean shownThisTime;

    /** Screen came to the front: follow volume and players, which pause() dropped. */
    public void resume() {
        if (inFront) return;
        inFront = true;
        listenForVolume(true);
        listenForPlayback(true);
        if (isVisible()) syncVolumeUi();
        if (emptySearch) refreshMediaSession();
    }

    public void pause() {
        inFront = false;
        shownThisTime = false;
        listenForPlayback(false);
        releaseMediaSession();
        listenForVolume(false);
    }

    /** The search box is empty: the card may appear, if music plays. Before resume() it only notes that. */
    public void show() {
        emptySearch = true;
        if (inFront) refreshMediaSession();
    }

    public void hide() {
        emptySearch = false;
        if (card != null) card.setVisibility(View.GONE);
    }

    private boolean isVisible() {
        return card != null && card.getVisibility() == View.VISIBLE;
    }

    /** Shows or hides the card for the current player; fills it in just before it appears. */
    private void updateVisibility() {
        if (card == null || !emptySearch) return; // hide() already took it off the screen
        android.media.session.PlaybackState st = mediaController != null ? mediaController.getPlaybackState() : null;
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        boolean show = PlayerVisibility.shouldShow(emptySearch, mediaAccess, mediaController != null,
                st != null ? st.getState() : PlayerVisibility.STATE_UNKNOWN,
                am != null && am.isMusicActive(), shownThisTime);
        shownThisTime = show; // false once its player closes: the next one has to be playing to appear
        if (show == isVisible()) return;
        if (show) {
            syncVolumeUi();
            bindMediaSession();
        }
        card.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    // Music that starts while search is already open. The session list does not report a paused player
    // resuming, and nothing about sessions is readable without Notification access; this covers both.
    private final AudioManager.AudioPlaybackCallback playbackCallback = new AudioManager.AudioPlaybackCallback() {
        @Override
        public void onPlaybackConfigChanged(List<android.media.AudioPlaybackConfiguration> configs) {
            if (!emptySearch || isVisible()) return;
            mainHandler.removeCallbacks(playbackCheck);
            mainHandler.postDelayed(playbackCheck, 300); // the player reports its state just after the sound starts
        }
    };
    private final Runnable playbackCheck = () -> {
        if (inFront && emptySearch && !isVisible()) refreshMediaSession();
    };
    private boolean playbackCallbackOn;

    private void listenForPlayback(boolean on) {
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || on == playbackCallbackOn) return;
        playbackCallbackOn = on;
        if (on) {
            am.registerAudioPlaybackCallback(playbackCallback, mainHandler);
        } else {
            am.unregisterAudioPlaybackCallback(playbackCallback);
            mainHandler.removeCallbacks(playbackCheck);
        }
    }

    private android.media.session.MediaController mediaController;
    private boolean mediaAccess;
    private final android.media.session.MediaController.Callback mediaCallback =
            new android.media.session.MediaController.Callback() {
                @Override
                public void onMetadataChanged(android.media.MediaMetadata metadata) { if (isVisible()) bindMediaSession(); }

                @Override
                public void onPlaybackStateChanged(android.media.session.PlaybackState state) {
                    updateVisibility();
                    updatePlayPauseIcon();
                }

                @Override
                public void onSessionDestroyed() { refreshMediaSession(); }
            };

    public NowPlayingCard(Activity act) {
        this.act = act;
        card = act.findViewById(R.id.media_control_card);
        btnMediaPlayPause = act.findViewById(R.id.btn_media_play_pause);
        mediaVolumeSeek = act.findViewById(R.id.media_volume_seek);
        mediaVolumePct = act.findViewById(R.id.media_volume_pct);
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        act.findViewById(R.id.media_art).setClipToOutline(true);
        act.findViewById(R.id.btn_media_prev).setOnClickListener(v -> sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS));
        if (btnMediaPlayPause != null) {
            // Explicit play or pause, never a toggle: a toggle on a stale state flips the wrong way.
            btnMediaPlayPause.setOnClickListener(v -> sendMediaKey(am,
                    isMediaPlaying(am) ? KeyEvent.KEYCODE_MEDIA_PAUSE : KeyEvent.KEYCODE_MEDIA_PLAY));
        }
        act.findViewById(R.id.btn_media_next).setOnClickListener(v -> sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT));
        act.findViewById(R.id.media_volume_icon).setOnClickListener(v -> {
            if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
            syncVolumeUi(); // the volume broadcast confirms it too
        });
        View.OnClickListener openPlayer = v -> {
            if (!mediaAccess) {
                act.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
            android.app.PendingIntent pi = mediaController != null ? mediaController.getSessionActivity() : null;
            if (pi != null) {
                try {
                    pi.send();
                    act.finish();
                } catch (Exception ignored) {
                }
            }
        };
        act.findViewById(R.id.media_art).setOnClickListener(openPlayer);
        act.findViewById(R.id.media_info).setOnClickListener(openPlayer);

        if (mediaVolumeSeek != null && am != null) {
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            mediaVolumeSeek.setMax(Math.max(1, max));
            syncVolumeUi();
            mediaVolumeSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (fromUser) {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0);
                    }
                    if (mediaVolumePct != null) {
                        int pct = Math.round((progress * 100f) / Math.max(1, seekBar.getMax()));
                        mediaVolumePct.setText(pct + "%");
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {}

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {}
            });
        }
    }

    private void syncVolumeUi() {
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || mediaVolumeSeek == null) return;
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        boolean muted = am.isStreamMute(AudioManager.STREAM_MUSIC);
        int cur = muted ? 0 : am.getStreamVolume(AudioManager.STREAM_MUSIC);
        mediaVolumeSeek.setMax(max);
        mediaVolumeSeek.setProgress(cur);
        if (mediaVolumePct != null) {
            mediaVolumePct.setText(muted ? "Muted" : Math.round((cur * 100f) / max) + "%");
        }
        ImageView icon = act.findViewById(R.id.media_volume_icon);
        if (icon != null) {
            icon.setImageResource(muted || cur == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume);
            icon.setContentDescription(muted ? "Unmute" : "Mute");
        }
    }

    // Hardware keys, other apps and the system panel change volume too; follow them while search is open.
    private final android.content.BroadcastReceiver volumeReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            syncVolumeUi();
        }
    };
    private boolean volumeReceiverOn;

    private void listenForVolume(boolean on) {
        if (on == volumeReceiverOn) return;
        volumeReceiverOn = on;
        if (on) {
            android.content.IntentFilter f = new android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(volumeReceiver, f, Context.RECEIVER_EXPORTED); // system broadcast; carries no data we trust
            else act.registerReceiver(volumeReceiver, f);
        } else {
            act.unregisterReceiver(volumeReceiver);
        }
    }

    /** Picks the playing (else most recent) media session and follows it while search is open. */
    private void refreshMediaSession() {
        android.media.session.MediaController next = null;
        try {
            android.media.session.MediaSessionManager msm = act.getSystemService(android.media.session.MediaSessionManager.class);
            android.content.ComponentName listener = new android.content.ComponentName(act, MediaListenerService.class);
            List<android.media.session.MediaController> sessions = msm.getActiveSessions(listener);
            mediaAccess = true;
            if (!sessionsListenerOn) { // another app starting playback switches the card to it
                msm.addOnActiveSessionsChangedListener(sessionsListener, listener, mainHandler);
                sessionsListenerOn = true;
            }
            for (android.media.session.MediaController c : sessions) {
                android.media.session.PlaybackState st = c.getPlaybackState();
                if (st != null && PlayerVisibility.isPlaying(st.getState())) { next = c; break; }
                if (next == null) next = c;
            }
        } catch (SecurityException e) {
            mediaAccess = false; // notification access not granted yet
        } catch (Exception ignored) {
        }
        if (mediaController == null || next == null
                || !mediaController.getSessionToken().equals(next.getSessionToken())) {
            if (mediaController != null) mediaController.unregisterCallback(mediaCallback);
            mediaController = next;
            if (next != null) next.registerCallback(mediaCallback, mainHandler);
        }
        if (isVisible()) bindMediaSession();
        updateVisibility();
    }

    private boolean sessionsListenerOn;
    private final android.media.session.MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            controllers -> refreshMediaSession();

    private void releaseMediaSession() {
        if (sessionsListenerOn) {
            act.getSystemService(android.media.session.MediaSessionManager.class).removeOnActiveSessionsChangedListener(sessionsListener);
            sessionsListenerOn = false;
        }
        if (mediaController != null) {
            mediaController.unregisterCallback(mediaCallback);
            mediaController = null;
        }
    }

    private void bindMediaSession() {
        if (card == null) return;
        ImageView art = act.findViewById(R.id.media_art);
        TextView title = act.findViewById(R.id.media_title);
        TextView artist = act.findViewById(R.id.media_artist);
        android.media.MediaMetadata md = mediaController != null ? mediaController.getMetadata() : null;
        android.graphics.Bitmap bmp = null;
        if (md != null) {
            bmp = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (bmp == null) bmp = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
            if (bmp == null) bmp = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            CharSequence t = md.getText(android.media.MediaMetadata.METADATA_KEY_TITLE);
            CharSequence a = md.getText(android.media.MediaMetadata.METADATA_KEY_ARTIST);
            title.setText(t != null && t.length() > 0 ? t : "Unknown track");
            artist.setText(a != null ? a : "");
        } else if (!mediaAccess) {
            title.setText("Show what's playing");
            artist.setText("Tap to allow notification access");
        } else {
            title.setText("Nothing playing");
            artist.setText("");
        }
        int pad = bmp != null ? 0 : Math.round(14 * act.getResources().getDisplayMetrics().density);
        art.setPadding(pad, pad, pad, pad);
        if (bmp != null) art.setImageBitmap(bmp);
        else art.setImageResource(R.drawable.ic_file_audio);
        tintMediaCard(bmp);
        updatePlayPauseIcon();
    }

    // Card takes a muted shade of the cover, like a now-playing tile.
    private void tintMediaCard(android.graphics.Bitmap bmp) {
        if (!(card.getBackground() instanceof android.graphics.drawable.GradientDrawable)) return;
        android.graphics.drawable.GradientDrawable bg =
                (android.graphics.drawable.GradientDrawable) card.getBackground().mutate();
        int base = act.getColor(R.color.sp_bg_e6); // card colour of the current light/dark mode
        if (bmp == null) { bg.setColor(base); return; }
        int avg = android.graphics.Bitmap.createScaledBitmap(bmp, 1, 1, true).getPixel(0, 0);
        float k = 0.35f;
        int r = Math.round(android.graphics.Color.red(base) * (1 - k) + android.graphics.Color.red(avg) * k);
        int g = Math.round(android.graphics.Color.green(base) * (1 - k) + android.graphics.Color.green(avg) * k);
        int b = Math.round(android.graphics.Color.blue(base) * (1 - k) + android.graphics.Color.blue(avg) * k);
        bg.setColor(android.graphics.Color.argb(0xE6, r, g, b));
    }

    private boolean isMediaPlaying(AudioManager am) {
        android.media.session.PlaybackState st = mediaController != null ? mediaController.getPlaybackState() : null;
        if (st != null) return st.getState() == android.media.session.PlaybackState.STATE_PLAYING;
        return am != null && am.isMusicActive();
    }

    private void updatePlayPauseIcon() {
        if (btnMediaPlayPause == null) return;
        boolean playing = isMediaPlaying((AudioManager) act.getSystemService(Context.AUDIO_SERVICE));
        btnMediaPlayPause.setImageResource(playing ? R.drawable.ic_media_pause : R.drawable.ic_media_play);
    }

    // As a media button to the shown player: every player handles keys, some ignore transport calls when idle.
    private void sendMediaKey(AudioManager am, int keyCode) {
        if (mediaController == null) refreshMediaSession();
        if (mediaController != null) {
            mediaController.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            mediaController.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        } else {
            dispatchMediaKey(am, keyCode);
        }
        // The icon follows the player's callback; these re-reads cover players that report late or not at all.
        mainHandler.postDelayed(this::updatePlayPauseIcon, 400);
        mainHandler.postDelayed(this::updatePlayPauseIcon, 1000);
    }

    private void dispatchMediaKey(AudioManager am, int keyCode) {
        if (am == null) return;
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
    }
}
