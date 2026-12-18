package com.ab.pocospotlight.health;

public class RestartPolicyTest {
    public static final long H = 3_600_000L, D = 24 * H, NEVER = Long.MAX_VALUE / 2;

    public static void main(String[] args) {
        // Healthy phone: 3 GB of 8 GB free, up 2 days.
        expect("healthy", RestartPolicy.decide(3000, 8000, false, 2 * D, NEVER, false), null, null);
        // Memory low by percentage (9.9% free) and by the system's own lowMemory flag.
        expect("low by %", RestartPolicy.decide(790, 8000, false, D, NEVER, false), "phone memory low: 790 MB free of 8000 MB", null);
        expect("low flag", RestartPolicy.decide(3000, 8000, true, D, NEVER, false), "phone memory low: 3000 MB free of 8000 MB", null);
        expect("exactly 10% is fine", RestartPolicy.decide(800, 8000, false, D, NEVER, false), null, null);
        // Uptime: 6 days 23 h is fine, 7 days triggers.
        expect("6d23h fine", RestartPolicy.decide(3000, 8000, false, 7 * D - H, NEVER, false), null, null);
        expect("7 days", RestartPolicy.decide(3000, 8000, false, 7 * D, NEVER, false), "phone running for 7 days", null);
        // Memory wins when both are true.
        expect("both", RestartPolicy.decide(100, 8000, false, 9 * D, NEVER, false), "phone memory low: 100 MB free of 8000 MB", null);
        // Restarted 23 h ago: held back; 24 h ago: allowed.
        expect("gap 23h", RestartPolicy.decide(100, 8000, false, D, 23 * H, false), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_GAP);
        expect("gap 24h", RestartPolicy.decide(100, 8000, false, D, D, false), "phone memory low: 100 MB free of 8000 MB", null);
        // Music or a call: held back. Gap is reported first when both apply.
        expect("audio", RestartPolicy.decide(100, 8000, false, D, NEVER, true), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_AUDIO);
        expect("gap+audio", RestartPolicy.decide(100, 8000, false, D, H, true), "phone memory low: 100 MB free of 8000 MB", RestartPolicy.WAIT_GAP);
        // Healthy phone never waits, even with audio on.
        expect("healthy+audio", RestartPolicy.decide(3000, 8000, false, D, H, true), null, null);
        // Unknown total memory doesn't divide by zero; 0 free of 0 reads as low.
        expect("zero total", RestartPolicy.decide(0, 0, false, D, NEVER, false), "phone memory low: 0 MB free of 0 MB", null);
        System.out.println("RestartPolicyTest: all checks passed");
    }

    private static void expect(String name, String[] got, String reason, String wait) {
        boolean ok = java.util.Objects.equals(got[0], reason) && java.util.Objects.equals(got[1], wait);
        if (!ok) throw new AssertionError(name + ": got " + got[0] + " / " + got[1]);
        System.out.println("  ok  " + name);
    }
}
