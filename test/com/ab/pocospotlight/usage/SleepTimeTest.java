package com.ab.pocospotlight.usage;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Plain-JVM self-check for SleepTime: learning the usual hours, and which part of a break was sleep. */
public class SleepTimeTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final long HOUR = 3_600_000L;
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DATE = LocalDate.of(2026, 12, 20);

    /** Hours after the first midnight, in pairs. */
    private static List<long[]> breaks(double... h) {
        List<long[]> l = new ArrayList<>();
        for (int i = 0; i < h.length; i += 2) l.add(new long[]{at(h[i]), at(h[i + 1])});
        return l;
    }

    private static long at(double h) {
        return DATE.atStartOfDay(ZONE).toInstant().toEpochMilli() + Math.round(h * HOUR);
    }

    private static String asleep(SleepTime s, double from, double to) {
        StringBuilder sb = new StringBuilder();
        for (long[] p : s.asleep(at(from), at(to), ZONE)) {
            sb.append((p[0] - at(0)) / (double) HOUR).append('-').append((p[1] - at(0)) / (double) HOUR).append(' ');
        }
        return sb.toString().trim();
    }

    private static SleepTime learn(int nights, double... h) {
        return SleepTime.learn(breaks(h), DATE, DATE.plusDays(nights - 1), ZONE);
    }

    public static void main(String[] args) {
        // Three nights: 23:30-7:00, 0:30-7:30 and one very late, 3:00-11:00. Each has an evening out or a morning class too.
        SleepTime s = learn(3, -0.5, 7, 7.5, 9.5, 19, 21.5, 24.5, 31.5, 33, 35, 51, 59);
        check("nights", s.nights, 3);
        check("middle bedtime 0:30", s.bed, 30);
        check("middle wake-up 7:30", s.wake, 450);
        check("learned", s.learned(), true);

        SleepTime few = learn(2, -1.5, 5, 22.5, 29);
        check("two nights are too few", few.learned(), false);
        check("so 11 PM", few.bed, -60);
        check("to 7 AM is assumed", few.wake, 420);
        check("nothing known", learn(3).nights, 0);

        // Up for ten minutes at 3 AM each night: still one night. Up at 6:50 and away again: the night is over.
        double third = 1 / 6.0;
        s = learn(3, -1, 3, 3 + third, 6.5, 6.75, 9, 23, 27, 27 + third, 30.5, 47, 51, 51 + third, 54.5);
        check("a short waking does not start the night", s.bed, -60);
        check("nor end it, and a morning out is not sleep", s.wake, 390);
        check("a day without the phone is no night", learn(3, -10, 40, 47, 55).nights, 1);

        SleepTime usual = new SleepTime(-60, 420, 9); // 11 PM to 7 AM
        check("a usual night", asleep(usual, -0.5, 6.75), "-0.5-6.75");
        check("put down at 8 PM: asleep from the usual bedtime", asleep(usual, -4, 7), "-1.0-7.0");
        check("in bed a bit early", asleep(usual, -2.5, 7), "-2.5-7.0");
        check("picked up at noon: awake from the usual hour", asleep(usual, -1, 12), "-1.0-7.0");
        check("late night, late up", asleep(usual, 4, 11.5), "4.0-11.5");
        check("but not all day", asleep(usual, 4, 18), "4.0-12.0");
        check("both sides of a waking", asleep(usual, -1, 3) + " " + asleep(usual, 3.1, 7), "-1.0-3.0 3.1-7.0");
        check("lunch", asleep(usual, 12, 15), "");
        check("an evening out until 11:40 PM", asleep(usual, 19, 23.66), "");
        check("a morning walk", asleep(usual, 6.5, 8), "");
        check("two nights in one break", asleep(usual, -5, 32), "-1.0-7.0 23.0-32.0");

        check("next bedtime today", usual.nextBed(at(16), ZONE), at(23));
        check("next bedtime tomorrow", usual.nextBed(at(23.5), ZONE), at(47));
        check("bedtime after midnight", new SleepTime(30, 450, 9).nextBed(at(16), ZONE), at(24.5));

        // A health app recorded 0:30-3:00 and 3:15-6:30, and a nap at 14:00; the phone was away from 23:00 to 7:00.
        List<long[]> rec = breaks(3.25, 6.5, 0.5, 3, 14, 14.5);
        SleepTime known = new SleepTime(-60, 420, 9, rec);
        check("recorded night instead of the estimate", asleep(known, -1, 7), "0.5-3.0 3.25-6.5");
        check("recorded nap", asleep(known, 13, 16), "14.0-14.5");
        check("the phone was in use until 1 AM", asleep(known, 1, 7), "1.0-3.0 3.25-6.5");
        check("the next night is still estimated", asleep(known, 22.5, 31), "22.5-31.0");
        check("nights recorded", known.recordedNights(DATE.plusDays(1), 7, ZONE), 1);
        SleepTime part = new SleepTime(-60, 420, 9, breaks(0, 2));
        check("two recorded hours do not replace a night", asleep(part, -0.5, 7), "-0.5-7.0");
        check("two apps, one night", asleep(new SleepTime(-60, 420, 9, breaks(0, 6, 0.5, 6.5)), -1, 7), "0.0-6.5");
        s = SleepTime.learn(breaks(-1, 7, 23, 31, 47, 55), breaks(1, 6, 25, 30, 49, 54, 62, 65), DATE, DATE.plusDays(2), ZONE);
        check("usual bedtime from recorded nights", s.bed, 60);
        check("usual wake-up, without the nap", s.wake, 360);
        StringBuilder cut = new StringBuilder();
        for (long[] p : SleepTime.without(0, 10, java.util.Arrays.asList(new long[]{8, 12}, new long[]{0, 1}, new long[]{4, 5}))) {
            cut.append(p[0]).append('-').append(p[1]).append(' ');
        }
        check("awake times cut out", cut.toString(), "1-4 5-8 ");
        check("saved and read back", HealthSleep.write(HealthSleep.parse("5,9;20,30")), "5,9;20,30");
        check("nothing saved", HealthSleep.parse("").size(), 0);

        if (failures > 0) {
            System.out.println(failures + " SleepTime checks failed");
            System.exit(1);
        }
        System.out.println("SleepTimeTest: all checks passed");
    }
}
