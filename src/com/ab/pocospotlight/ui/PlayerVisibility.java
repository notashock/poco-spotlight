package com.ab.pocospotlight.ui;

import android.media.session.PlaybackState;

/** Decides when the search screen shows the player. Plain values in, so it is tested without a phone. */
public final class PlayerVisibility {

    /** A player that exists but has not reported any playback state. */
    public static final int STATE_UNKNOWN = -1;

    private PlayerVisibility() {}

    /** Playing, or in the short gap (loading, changing track, seeking) between two moments of playing. */
    public static boolean isPlaying(int state) {
        switch (state) {
            case PlaybackState.STATE_PLAYING:
            case PlaybackState.STATE_BUFFERING:
            case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_FAST_FORWARDING:
            case PlaybackState.STATE_REWINDING:
            case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
            case PlaybackState.STATE_SKIPPING_TO_NEXT:
            case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                return true;
            default:
                return false;
        }
    }

    /**
     * @param emptySearch  nothing is typed; results take the player's place otherwise
     * @param access       Notification access is on, so players can be seen
     * @param hasPlayer    a player is open; only meaningful with access
     * @param state        that player's PlaybackState, or STATE_UNKNOWN
     * @param audioActive  the phone is playing media sound; stands in where the player's state is unknown
     * @param alreadyShown the player has been on screen since search was opened. It then stays when
     *                     paused, so the play button does not vanish under the finger.
     */
    public static boolean shouldShow(boolean emptySearch, boolean access, boolean hasPlayer, int state,
                                     boolean audioActive, boolean alreadyShown) {
        if (!emptySearch) return false;
        if (access && !hasPlayer) return false; // player closed, or sound with nothing to control
        if (alreadyShown) return true;
        return access && state != STATE_UNKNOWN ? isPlaying(state) : audioActive;
    }
}
