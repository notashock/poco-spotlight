package com.ab.pocospotlight.ui;

import android.media.session.PlaybackState;

public class PlayerVisibilityTest {
    private static final int PLAYING = PlaybackState.STATE_PLAYING, PAUSED = PlaybackState.STATE_PAUSED,
            STOPPED = PlaybackState.STATE_STOPPED, NONE = PlaybackState.STATE_NONE,
            UNKNOWN = PlayerVisibility.STATE_UNKNOWN;

    public static void main(String[] args) {
        // Arguments: empty search, access, has player, state, audio active, already shown.
        expect("playing", true, PlayerVisibility.shouldShow(true, true, true, PLAYING, true, false));
        expect("nothing open", false, PlayerVisibility.shouldShow(true, true, false, UNKNOWN, false, false));
        expect("paused before search opened", false, PlayerVisibility.shouldShow(true, true, true, PAUSED, false, false));
        expect("stopped before search opened", false, PlayerVisibility.shouldShow(true, true, true, STOPPED, false, false));
        expect("idle player", false, PlayerVisibility.shouldShow(true, true, true, NONE, false, false));

        // Paused from the card: stays, so it can be resumed. Closing the player removes it.
        expect("paused while shown", true, PlayerVisibility.shouldShow(true, true, true, PAUSED, false, true));
        expect("player closed while shown", false, PlayerVisibility.shouldShow(true, true, false, UNKNOWN, false, true));

        // Typing always hides it, playing or not.
        expect("typing while playing", false, PlayerVisibility.shouldShow(false, true, true, PLAYING, true, false));
        expect("typing after shown", false, PlayerVisibility.shouldShow(false, true, true, PLAYING, true, true));

        // The gaps between tracks count as playing.
        expect("buffering", true, PlayerVisibility.shouldShow(true, true, true, PlaybackState.STATE_BUFFERING, false, false));
        expect("next track", true, PlayerVisibility.shouldShow(true, true, true, PlaybackState.STATE_SKIPPING_TO_NEXT, false, false));
        expect("error", false, PlayerVisibility.shouldShow(true, true, true, PlaybackState.STATE_ERROR, false, false));

        // Another app's sound does not bring up a paused player, nor a card with nothing to control.
        expect("paused player, other sound", false, PlayerVisibility.shouldShow(true, true, true, PAUSED, true, false));
        expect("sound without a player", false, PlayerVisibility.shouldShow(true, true, false, UNKNOWN, true, false));

        // Player that reports no state: go by whether sound is playing.
        expect("no state, sound", true, PlayerVisibility.shouldShow(true, true, true, UNKNOWN, true, false));
        expect("no state, silence", false, PlayerVisibility.shouldShow(true, true, true, UNKNOWN, false, false));

        // Without Notification access players are invisible to us: go by sound only.
        expect("no access, sound", true, PlayerVisibility.shouldShow(true, false, false, UNKNOWN, true, false));
        expect("no access, silence", false, PlayerVisibility.shouldShow(true, false, false, UNKNOWN, false, false));
        expect("no access, paused while shown", true, PlayerVisibility.shouldShow(true, false, false, UNKNOWN, false, true));
        System.out.println("PlayerVisibilityTest: all checks passed");
    }

    private static void expect(String name, boolean want, boolean got) {
        if (want != got) throw new AssertionError(name + ": got " + got);
        System.out.println("  ok  " + name);
    }
}
