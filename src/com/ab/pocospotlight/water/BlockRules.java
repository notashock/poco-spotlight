package com.ab.pocospotlight.water;

/** When the water block steps aside. Pure Java so it can be tested on the JVM. */
public final class BlockRules {

    static final long OPENING_MS = 3000L; // time for the emergency dialer to come to the front

    private String dialer; // the emergency dialer's package while it is allowed in front
    private long openedAt;
    private String front;

    /** An app's window came to the front. */
    public void onWindow(String pkg) {
        front = pkg;
    }

    public void emergencyOpened(String pkg, long now) {
        dialer = pkg;
        openedAt = now;
    }

    /**
     * Whether the block is on screen. Calls and ringing alarms always win. The emergency dialer stays usable until
     * another app comes to the front.
     */
    public boolean visible(boolean callOrAlarm, long now) {
        if (callOrAlarm) return false;
        if (dialer == null) return true;
        if (now - openedAt < OPENING_MS || dialer.equals(front)) return false;
        dialer = null;
        return true;
    }
}
