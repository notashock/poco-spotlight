package com.ab.pocospotlight.water;

/** When the water block steps aside. Pure Java so it can be tested on the JVM. */
public final class BlockRules {

    static final long OPENING_MS = 3000L; // time for the emergency dialer to come to the front

    static final long STRAY_TAP_MS = 700L; // a tap this soon was meant for the app the block just covered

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

    public static boolean takesAnswer(long shownAt, long now) {
        return now - shownAt >= STRAY_TAP_MS;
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
