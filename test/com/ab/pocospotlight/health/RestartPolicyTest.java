package com.ab.pocospotlight.health;

public class RestartPolicyTest {
    public static final long H = 3_600_000L, D = 24 * H, NEVER = Long.MAX_VALUE / 2;

    public static void main(String[] args) {
        // Healthy phone: 3 GB of 8 GB free, up 2 days.
        expect("healthy", RestartPolicy.decide(3000, 8000, false, 2 * D, NEVER, false, false, 80, false), null, null);
        // Memory low by percentage (9.9% free) and by the system's own lowMemory flag.
        expect("low by %", RestartPolicy.decide(790, 8000, false, D, NEVER, false, false, 80, false), "phone memory low: 790 MB free of 8000 MB", null);
        expect("low flag", RestartPolicy.decide(3000, 8000, true, D, NEVER, false, false, 80, false), "phone memory low: 3000 MB free of 8000 MB", null);
        expect("exactly 10% is fine", RestartPolicy.decide(800, 8000, false, D, NEVER, false, false, 80, false), null, null);
        // Uptime: 6 days 23 h is fine, 7 days triggers.
        expect("6d23h fine", RestartPolicy.decide(3000, 8000, false, 7 * D - H, NEVER, false, false, 80, false), null, null);
        expect("7 days", RestartPolicy.decide(3000, 8000, false, 7 * D, NEVER, false, false, 80, false), "phone running for 7 days", null);
        // Memory wins when both are true.
        expect("both", RestartPolicy.decide(100, 8000, false, 9 * D, NEVER, false, false, 80, false), "phone memory low: 100 MB free of 8000 MB", null);
        // Restarted 23 h ago: held back; 24 h ago: allowed.
        expect("gap 23h", RestartPolicy.decide(100, 8000, false, D, 23 * H, false, false, 80, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_GAP);
        expect("gap 24h", RestartPolicy.decide(100, 8000, false, D, D, false, false, 80, false), "phone memory low: 100 MB free of 8000 MB", null);
        // Music or a call: held back. Gap is reported first when both apply.
        expect("audio", RestartPolicy.decide(100, 8000, false, D, NEVER, true, false, 80, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_AUDIO);
        expect("gap+audio", RestartPolicy.decide(100, 8000, false, D, H, true, false, 80, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_GAP);
        // Healthy phone never waits, even with audio on.
        expect("healthy+audio", RestartPolicy.decide(3000, 8000, false, D, H, true, false, 80, false), null, null);
        // Unknown total memory doesn't divide by zero; 0 free of 0 reads as low.
        expect("zero total", RestartPolicy.decide(0, 0, false, D, NEVER, false, false, 80, false), "phone memory low: 0 MB free of 0 MB", null);
        // Someone picked the phone up during the idle job: held back.
        expect("screen on", RestartPolicy.decide(100, 8000, false, D, NEVER, false, true, 80, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_IN_USE);
        expect("audio+screen on", RestartPolicy.decide(100, 8000, false, D, NEVER, true, true, 80, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_AUDIO);
        expect("healthy+screen on", RestartPolicy.decide(3000, 8000, false, D, NEVER, false, true, 80, false), null, null);
        // Low battery: held back unless charging. 30% is enough. Gap still wins.
        expect("battery 29%", RestartPolicy.decide(100, 8000, false, D, NEVER, false, false, 29, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_BATTERY);
        expect("battery 30%", RestartPolicy.decide(100, 8000, false, D, NEVER, false, false, 30, false), "phone memory low: 100 MB free of 8000 MB", null);
        expect("battery 10% charging", RestartPolicy.decide(100, 8000, false, D, NEVER, false, false, 10, true), "phone memory low: 100 MB free of 8000 MB", null);
        expect("gap+low battery", RestartPolicy.decide(100, 8000, false, D, H, false, false, 10, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_GAP);
        expect("healthy+low battery", RestartPolicy.decide(3000, 8000, false, D, NEVER, false, false, 5, false), null, null);
        System.out.println("RestartPolicyTest: all checks passed");
    }

    private static void expect(String name, String[] got, String reason, String wait) {
        boolean ok = java.util.Objects.equals(got[0], reason) && java.util.Objects.equals(got[1], wait);
        if (!ok) throw new AssertionError(name + ": got " + got[0] + " / " + got[1]);
        System.out.println("  ok  " + name);
    }
}
