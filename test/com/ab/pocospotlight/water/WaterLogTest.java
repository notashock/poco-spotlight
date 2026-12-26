package com.ab.pocospotlight.water;

/** Plain-JVM self-check for the water reminder: when it asks, what it learns, the bottle estimate, saving and the block. */
public class WaterLogTest {
    private static int failures = 0;

    private static void check(String name, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + name + ": expected <" + expected + "> got <" + actual + ">");
        }
    }

    private static final long MIN = 60_000L, HOUR = 60 * MIN, DAY = 20_000, NOON = 1_700_000_000_000L;
    private static final WaterLog.Answer DRANK = WaterLog.Answer.DRANK, AWAY = WaterLog.Answer.NOT_NEAR,
            REFILLED = WaterLog.Answer.REFILLED;

    private static WaterLog on() {
        WaterLog w = new WaterLog();
        w.enabled = true;
        return w;
    }

    /** An hour with this many answers, given on day d. */
    private static WaterLog answered(int hour, int near, int away, long d) {
        WaterLog w = on();
        w.goalMl = 1_000_000; // never reached here
        for (int i = 0; i < near; i++) w.answer(DRANK, 0, d, hour);
        for (int i = 0; i < away; i++) w.answer(AWAY, 0, d, hour);
        return w;
    }

    /** Empties the bottle in this many drinks and refills it. */
    private static void empty(WaterLog w, int drinks) {
        for (int i = 0; i < drinks; i++) w.drink(NOON, DAY);
        w.refill();
    }

    public static void main(String[] args) {
        // ---- when it asks
        check("off by default", new WaterLog().due(NOON, DAY, 12), false);
        check("first check of the day asks", on().due(NOON, DAY, 12), true);
        check("not before 7 AM", on().due(NOON, DAY, 6), false);
        check("not from 11 PM", on().due(NOON, DAY, 23), false);
        check("2 L in 250 ml drinks: every 2 hours", on().gapMs(), 2 * HOUR);

        WaterLog w = on();
        w.answer(DRANK, NOON, DAY, 12);
        check("quiet after a drink", w.due(NOON + 119 * MIN, DAY, 13), false);
        check("asks when the gap is over", w.due(NOON + 120 * MIN, DAY, 14), true);

        w = on();
        for (int i = 0; i < 8; i++) w.drink(NOON - 5 * HOUR, DAY);
        check("quiet once the goal is met", w.due(NOON, DAY, 12), false);
        check("asks again the next day", w.due(NOON + 24 * HOUR, DAY + 1, 12), true);

        w = on();
        w.answer(AWAY, NOON, DAY, 12);
        check("not near: 30 minutes of quiet", w.due(NOON + 29 * MIN, DAY, 12), false);
        check("not near: then it asks again", w.due(NOON + 30 * MIN, DAY, 12), true);
        w = on();
        w.answer(DRANK, NOON, DAY, 12);
        check("setting the clock back does not buy quiet", w.due(NOON - 5 * HOUR, DAY, 7), true);

        // ---- no way out by waiting
        w = answered(15, 5, 0, DAY);
        for (int i = 0; i < 10; i++) w.answer(AWAY, 0, DAY, 16);
        check("asks in a near hour", w.due(NOON, DAY, 15), true);
        check("stays open into a quiet hour", w.due(NOON + HOUR, DAY, 16), true);
        check("and after the app restarts", WaterLog.decode(w.encode()).due(NOON + HOUR, DAY, 16), true);
        w.answer(AWAY, NOON + HOUR, DAY, 16);
        check("an answer ends it", w.due(NOON + HOUR + MIN, DAY, 16), false);
        w = on();
        w.due(NOON, DAY, 22);
        check("a question ends with its day", WaterLog.decode(w.encode()).due(NOON, DAY + 1, 3), false);

        // ---- the user's settings
        w = on();
        check("strict unless changed", w.style, WaterLog.Style.STRICT);
        w.setHours(9, 18);
        check("own hours: too early", w.due(NOON, DAY, 8), false);
        check("own hours: too late", w.due(NOON, DAY, 18), false);
        check("own hours: from the first", w.due(NOON, DAY, 9), true);
        w = on();
        w.setHours(9, 17);
        check("fewer hours: more often", w.gapMs(), HOUR);
        w.setGapMinutes(30);
        w.drink(NOON, DAY);
        check("own gap: quiet before", w.due(NOON + 29 * MIN, DAY, 12), false);
        check("own gap: asks after", w.due(NOON + 30 * MIN, DAY, 12), true);
        w = on();
        w.setHours(0, 24);
        check("until midnight", w.due(NOON, DAY, 23), true);
        for (int[] h : new int[][]{{9, 9}, {-1, 9}, {9, 25}}) {
            boolean refused = false;
            try {
                w.setHours(h[0], h[1]);
            } catch (IllegalArgumentException e) {
                refused = true;
            }
            check("impossible hours " + h[0] + " to " + h[1], refused, true);
        }

        // ---- "later" postpones, it does not answer
        w = on();
        w.due(NOON, DAY, 12);
        w.answer(WaterLog.Answer.LATER, NOON, DAY, 12);
        check("later: quiet for 10 minutes", w.due(NOON + 9 * MIN, DAY, 12), false);
        check("later: still waiting", w.pending(), true);
        check("later: teaches nothing", w.answers(), 0);
        check("later: kept over a restart", WaterLog.decode(w.encode()).due(NOON + 9 * MIN, DAY, 12), false);
        check("later: asks again", w.due(NOON + 10 * MIN, DAY, 12), true);
        check("later: setting the clock back does not buy quiet", w.due(NOON - HOUR, DAY, 12), true);
        w.answer(DRANK, NOON + 10 * MIN, DAY, 12);
        check("answered", w.pending(), false);

        // ---- learning
        check("8 of 10 near", answered(15, 8, 2, DAY).nearPercent(15), 75);
        check("8 of 10 near: asks", answered(15, 8, 2, DAY).due(NOON, DAY + 1, 15), true);
        check("2 of 10 near", answered(13, 2, 8, DAY).nearPercent(13), 25);
        check("2 of 10 near: quiet", answered(13, 2, 8, DAY).due(NOON, DAY + 1, 13), false);
        check("a quiet hour is retried after a week", answered(13, 2, 8, DAY).due(NOON, DAY + 7, 13), true);
        check("other hours are untouched", answered(13, 2, 8, DAY).nearPercent(14), 50);
        check("few answers: still learning, so it asks", answered(13, 0, 4, DAY).due(NOON, DAY + 1, 13), true);
        w = answered(13, 0, 20, DAY);
        for (int i = 0; i < 20; i++) w.answer(DRANK, 0, DAY, 13);
        check("a new routine wins over an old one", w.nearPercent(13) >= WaterLog.REMIND_PERCENT, true);
        w = on();
        w.drink(NOON, DAY);
        check("a drink logged by hand teaches nothing", w.answers(), 0);
        check("latest answers", answered(9, 8, 4, DAY).recent()[0] + " of " + answered(9, 8, 4, DAY).recent()[1], "6 of 10");

        // ---- bottle and amount per drink
        w = on();
        check("first guess", w.drinkMl() + " " + w.bottlesLearned(), "250 0");
        for (int i = 0; i < 3; i++) w.drink(NOON, DAY);
        check("one more drink left", w.leftMl() + " " + w.needsRefill(), "250 false");
        w.drink(NOON, DAY);
        check("four guessed drinks empty a litre", w.leftMl() + " " + w.needsRefill(), "0 true");
        w.drink(NOON, DAY);
        check("never below empty, still counted", w.leftMl() + " " + w.ml(DAY), "0 1250");
        w.answer(REFILLED, NOON, DAY, 12);
        check("refilled is full and is not a drink", w.leftMl() + " " + w.ml(DAY), "1000 1250");
        check("a bottle not seen full teaches nothing", w.bottlesLearned(), 0);
        empty(w, 5);
        check("1 L in 5 drinks", w.drinkMl() + " " + w.bottlesLearned(), "200 1");
        w.refill();
        check("a second tap on refilled teaches nothing", w.drinkMl() + " " + w.bottlesLearned(), "200 1");
        for (int i = 0; i < 4; i++) w.drink(NOON, DAY);
        check("the learned size predicts the refill", w.leftMl() + " " + w.needsRefill(), "200 false");
        w.drink(NOON, DAY);
        check("and is right on time", w.needsRefill(), true);
        w.refill();
        empty(w, 1);
        check("one early refill changes little", w.drinkMl(), 200);
        for (int i = 0; i < 5; i++) empty(w, 10);
        check("follows a lasting change", w.drinkMl() + " " + w.bottlesLearned(), "100 5");
        w.drink(NOON, DAY);
        w.setBottle(500);
        check("a new bottle keeps the drink size", w.drinkMl() + " " + w.leftMl(), "100 500");
        w.refill();
        check("the change of bottle is not counted", w.drinkMl(), 100);
        w = on();
        w.refill();
        empty(w, 7);
        for (int i = 0; i < 7; i++) w.drink(NOON, DAY);
        check("rounding leaves no phantom drink", w.needsRefill(), true);
        w = on();
        w.setBottle(150);
        check("a drink is at most one bottle", w.drinkMl(), 150);
        check("size is not known until entered", on().bottleKnown() + " " + w.bottleKnown(), "false true");

        // ---- saving
        w = answered(15, 3, 1, DAY);
        w.setBottle(750);
        w.style = WaterLog.Style.NOTIFY;
        w.ring = true;
        w.vibrate = true;
        w.setGapMinutes(90);
        w.setHours(8, 24);
        w.refill();
        empty(w, 3);
        w.drink(NOON, DAY);
        check("round trip", WaterLog.decode(w.encode()).encode(), w.encode());
        WaterLog r = WaterLog.decode(w.encode());
        check("settings are kept", r.style + " " + r.ring + " " + r.vibrate + " " + r.gapMinutes() + " " + r.startHour() + " " + r.endHour(), "NOTIFY true true 90 8 24");
        check("bad settings are skipped", WaterLog.decode("style X\nhours 20 5\ngap -1").gapMs(), 2 * HOUR);
        check("nothing saved yet", WaterLog.decode(null).goalMl, 2000);
        check("bad lines are skipped", WaterLog.decode("goal 0\nper x\nhour 99 1 1 1\nhour\n\nbottle 750").bottleMl(), 750);
        check("zero sizes are refused", WaterLog.decode("goal 0\nbottle 0\nper 0").gapMs(), 2 * HOUR);
        w = on();
        w.drink(NOON, DAY);
        w.drink(NOON, DAY + 30);
        check("old days are dropped", w.ml(DAY), 0);
        check("amounts", WaterLog.amount(250) + ", " + WaterLog.amount(1000) + ", " + WaterLog.amount(1250) + ", " + WaterLog.amount(2500),
                "250 ml, 1 L, 1.25 L, 2.5 L");

        // ---- the block steps aside
        BlockRules b = new BlockRules();
        check("blocks", b.visible(false, 0), true);
        check("a call wins", b.visible(true, 0), false);
        check("back after the call", b.visible(false, 1), true);
        b.onWindow("launcher");
        b.emergencyOpened("phone", 1000);
        check("time to open the emergency dialer", b.visible(false, 3900), false);
        b.onWindow("phone");
        check("stays usable", b.visible(false, 600_000), false);
        check("the emergency call itself", b.visible(true, 610_000), false);
        b.onWindow("launcher");
        check("leaving the dialer brings the block back", b.visible(false, 620_000), true);
        b.onWindow("phone");
        check("and it needs the button again", b.visible(false, 630_000), true);

        if (failures > 0) throw new AssertionError(failures + " check(s) failed");
        System.out.println("WaterLogTest: all checks passed");
    }
}
