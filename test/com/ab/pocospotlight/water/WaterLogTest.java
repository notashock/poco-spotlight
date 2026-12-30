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
    private static final long SATURDAY = DAY + 1; // day 20,000 was a Friday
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

    /** Hour 13: away from Monday to Friday, near on Saturday, nothing known about Sunday. */
    private static WaterLog routine() {
        WaterLog w = on();
        for (int d = 1; d <= 5; d++) for (int i = 0; i < 2; i++) w.answer(AWAY, 0, SATURDAY - d, 13);
        for (int i = 0; i < 3; i++) w.answer(DRANK, 0, SATURDAY, 13);
        return w;
    }

    /** Saturdays: near at 11 and 12, away at 13. */
    private static WaterLog beforeAway() {
        WaterLog w = on();
        w.goalMl = 1000;
        for (int i = 0; i < 5; i++) {
            w.answer(REFILLED, 0, SATURDAY, 11);
            w.answer(REFILLED, 0, SATURDAY, 12);
            w.answer(AWAY, 0, SATURDAY, 13);
        }
        return w;
    }

    /** Two weeks of refills: 500 ml at 10 and 15 o'clock from Monday to Friday, 1 L every evening and at the weekend. */
    private static WaterLog twoBottles() {
        WaterLog w = on();
        w.setBottle(0, 1000);
        w.setBottle(1, 500);
        for (long d = SATURDAY + 2 - 14; d < SATURDAY + 2; d++) {
            boolean weekend = d == SATURDAY || d == SATURDAY + 1 || d == SATURDAY - 7 || d == SATURDAY - 6;
            for (int hour : new int[]{10, 15, 21}) {
                w.pickBottle(weekend || hour == 21 ? 0 : 1, at(d, hour), d, hour);
                w.refill(at(d, hour), d, hour);
            }
        }
        return w;
    }

    private static int bottleAt(WaterLog w, long day, int hour) {
        w.guessBottle(at(day, hour), day, hour);
        return w.bottleMl();
    }

    private static long next(WaterLog w, long now) {
        return w.nextAsk(now, java.time.ZoneOffset.UTC);
    }

    private static long at(long day, int hour) {
        return (day * 24 + hour) * HOUR;
    }

    /** Empties the bottle in this many drinks and refills it. */
    private static void empty(WaterLog w, int drinks) {
        for (int i = 0; i < drinks; i++) w.drink(NOON, DAY);
        w.refill(NOON, DAY, 12);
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

        // ---- the alarm for a locked phone (DAY is a Friday; all times in UTC)
        w = on();
        w.answer(DRANK, at(DAY, 12), DAY, 12);
        check("next: when the gap is over", next(w, at(DAY, 12)), at(DAY, 14));
        check("next: asking for it changes nothing", w.due(at(DAY, 13), DAY, 13), false);
        w = on();
        w.answer(AWAY, at(DAY, 12), DAY, 12);
        check("next: after the pause", next(w, at(DAY, 12)), at(DAY, 12) + 30 * MIN);
        check("next: now, if it is due", next(on(), at(DAY, 12) + 5), at(DAY, 12) + 5);
        w = on();
        w.answer(DRANK, at(DAY, 22), DAY, 22);
        check("next: none after 11 PM", next(w, at(DAY, 22)), -1L);
        check("next: a look at night plans nothing for the morning", next(on(), at(DAY, 1)), -1L);
        check("next: off", next(new WaterLog(), at(DAY, 12)), -1L);
        w = on();
        for (int i = 0; i < 8; i++) w.drink(at(DAY, 9), DAY);
        check("next: none once the goal is met", next(w, at(DAY, 12)), -1L);
        w = on();
        w.due(at(DAY, 12), DAY, 12);
        check("next: none while a question waits", next(w, at(DAY, 12)), -1L);
        check("it waits", w.waiting(DAY) + " " + w.waiting(DAY + 1) + " " + on().waiting(DAY), "true false false");
        w = answered(13, 0, 6, DAY - 7);
        for (int i = 0; i < 6; i++) w.answer(AWAY, 0, DAY - 7, 14);
        w.answer(AWAY, 0, DAY - 1, 13);
        w.answer(AWAY, 0, DAY - 1, 14);
        w.answer(AWAY, at(DAY, 12) + 45 * MIN, DAY, 12);
        check("next: skips the hours away", next(w, at(DAY, 12) + 45 * MIN), at(DAY, 15));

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

        // ---- learning
        check("no answers yet", on().nearPercent(DAY, 13), 50);
        w = routine();
        check("near on Saturdays", w.nearPercent(SATURDAY + 7, 13), 71);
        check("away on Mondays at the same hour", w.nearPercent(SATURDAY + 2, 13), 13);
        check("asks on Saturday", w.due(NOON, SATURDAY + 7, 13), true);
        check("quiet on Monday", routine().due(NOON, SATURDAY + 2, 13), false);
        check("a weekday without answers is asked", routine().due(NOON, SATURDAY + 1, 13), true);
        check("and starts from the other days", routine().nearPercent(SATURDAY + 1, 13), 27);
        check("other hours are untouched", w.nearPercent(SATURDAY, 14), 50);
        check("the routine is kept over a restart", WaterLog.decode(w.encode()).nearPercent(SATURDAY + 2, 13), 13);
        w = routine();
        w.answer(AWAY, 0, SATURDAY + 1, 13);
        check("quiet for a week after the last try", w.due(NOON, SATURDAY + 6, 13), false);
        check("then a quiet hour is retried, on another weekday each time", w.due(NOON, SATURDAY + 9, 13), true);
        w = answered(13, 0, 2, DAY);
        for (int d = 1; d < 7; d++) for (int k = 0; k < 3; k++) w.answer(DRANK, 0, DAY + 21 + d, 13);
        check("two misses on one weekday, near on all others: still learning", w.due(NOON, DAY + 28, 13), true);
        w.answer(AWAY, 0, DAY + 21, 13);
        check("three misses: quiet", w.due(NOON, DAY + 28, 13), false);
        check("one weekday is retried after 4 weeks", w.due(NOON, DAY + 49, 13), true);
        check("few answers: still learning, so it asks", answered(13, 0, 4, DAY).due(NOON, DAY + 1, 13), true);

        // ---- a bit early before an hour away: the gap here is 3 hours
        w = beforeAway();
        w.lastDrinkAt = NOON;
        check("not before half of the gap", w.due(NOON + 89 * MIN, SATURDAY + 7, 12), false);
        check("last chance before an hour away", w.due(NOON + 90 * MIN, SATURDAY + 7, 12), true);
        w = beforeAway();
        w.lastDrinkAt = NOON;
        check("no hurry if the next hour is fine", w.due(NOON + 90 * MIN, SATURDAY + 7, 11), false);

        w = answered(13, 0, 20, DAY);
        for (int i = 0; i < 20; i++) w.answer(DRANK, 0, DAY, 13);
        check("a new routine wins over an old one", w.recommended(DAY, 13), true);
        w = on();
        w.logDrink(NOON, DAY, 13, false);
        check("a drink logged by hand counts as near", w.nearPercent(DAY, 13), 78);
        check("a repeated tap is not another drink", w.logDrink(NOON + 59_999, DAY, 13, false) + " " + w.ml(DAY), "REPEATED 250");
        check("and does not move the next reminder", w.lastDrinkAt, NOON);
        check("a minute later it is one", w.logDrink(NOON + MIN, DAY, 13, false), WaterLog.Logged.COUNTED);
        w = WaterLog.decode(w.encode());
        w.logRefill(NOON, DAY, 13);
        check("once per hour, also after a restart", w.learnedFrom() + " " + w.nearPercent(DAY, 13), "1 78");
        check("but each drink is counted", w.ml(DAY), 500);
        w.logRefill(NOON, DAY, 14);
        w.logDrink(NOON + 5 * MIN, DAY + 7, 13, false);
        check("another hour and another week count", w.learnedFrom(), 3);
        check("it was no reminder", w.recent()[1], 0);
        w.logDrink(NOON + HOUR, DAY, 3, false);
        check("nothing to learn at night", w.learnedFrom(), 3);
        w = on();
        w.answer(DRANK, NOON, DAY, 13);
        check("nor is a log right after the answer", w.logDrink(NOON + MIN / 2, DAY, 13, false), WaterLog.Logged.REPEATED);
        w = on();
        w.answer(DRANK, NOON, DAY, 13);
        w.logRefill(NOON, DAY, 13);
        check("a refill right after the answer is the same visit", w.learnedFrom(), 1);
        w = on();
        w.answer(AWAY, NOON, DAY, 13);
        w.logDrink(NOON, DAY, 13, false);
        check("back at the bottle after being away: both count", w.learnedFrom() + " " + w.nearPercent(DAY, 13), "2 50");
        w = routine();
        w.logDrink(NOON, SATURDAY + 2, 13, false);
        check("one log doesn't undo a quiet hour", w.recommended(SATURDAY + 9, 13), false);
        for (int i = 1; i <= 6; i++) w.logDrink(NOON + i * HOUR, SATURDAY + 2 + 7 * i, 13, true);
        check("logs week after week do", w.recommended(SATURDAY + 51, 13), true);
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
        check("refilled on the reminder: full, then one drink", w.leftMl() + " " + w.ml(DAY), "750 1500");
        check("so the next question waits as after a drink", w.lastDrinkAt, NOON);
        for (int i = 1; i < 4; i++) w.answer(REFILLED, NOON, DAY, 12);
        check("topping up at every reminder doesn't make a drink a whole bottle", w.drinkMl() + " " + w.ml(DAY), "250 2250");
        w.logRefill(NOON, DAY, 12);
        check("a refill logged by hand is not a drink", w.leftMl() + " " + w.ml(DAY), "1000 2250");
        check("a bottle not seen full teaches nothing", w.bottlesLearned(), 0);
        empty(w, 5);
        check("1 L in 5 drinks", w.drinkMl() + " " + w.bottlesLearned(), "200 1");
        w.refill(NOON, DAY, 12);
        check("a second tap on refilled teaches nothing", w.drinkMl() + " " + w.bottlesLearned(), "200 1");
        for (int i = 0; i < 4; i++) w.drink(NOON, DAY);
        check("the learned size predicts the refill", w.leftMl() + " " + w.needsRefill(), "200 false");
        w.drink(NOON, DAY);
        check("and is right on time", w.needsRefill(), true);
        w.refill(NOON, DAY, 12);
        empty(w, 1);
        check("one early refill changes little", w.drinkMl(), 200);
        for (int i = 0; i < 5; i++) empty(w, 10);
        check("follows a lasting change", w.drinkMl() + " " + w.bottlesLearned(), "100 5");
        w.drink(NOON, DAY);
        w.setBottle(0, 500);
        check("a new bottle keeps the drink size", w.drinkMl() + " " + w.leftMl(), "100 500");
        w.refill(NOON, DAY, 12);
        check("the change of bottle is not counted", w.drinkMl(), 100);
        w = on();
        w.refill(NOON, DAY, 12);
        empty(w, 7);
        for (int i = 0; i < 7; i++) w.drink(NOON, DAY);
        check("rounding leaves no phantom drink", w.needsRefill(), true);
        w = on();
        w.setBottle(0, 150);
        check("a drink is at most one bottle", w.drinkMl(), 150);
        check("size is not known until entered", on().bottleKnown() + " " + w.bottleKnown(), "false true");

        // ---- an empty bottle
        w = on();
        w.setBottle(0, 500);
        w.logDrink(NOON, DAY, 12, false);
        w.logDrink(NOON + HOUR, DAY, 13, false);
        String before = w.encode();
        check("nothing is logged from an empty bottle", w.logDrink(NOON + 2 * HOUR, DAY, 14, false), WaterLog.Logged.EMPTY);
        check("and nothing changes", w.encode(), before);
        check("unless there was water left", w.logDrink(NOON + 2 * HOUR, DAY, 14, true) + " " + w.ml(DAY), "COUNTED 750");
        check("a repeated tap stays one", w.logDrink(NOON + 2 * HOUR, DAY, 14, true), WaterLog.Logged.REPEATED);
        w.logRefill(NOON + 3 * HOUR, DAY, 15);
        check("after the refill it logs again", w.logDrink(NOON + 3 * HOUR, DAY, 15, false), WaterLog.Logged.COUNTED);
        w = on();
        w.setBottle(0, 1000);
        w.setBottle(1, 500);
        w.use(1);
        w.drink(NOON, DAY);
        w.drink(NOON, DAY);
        w.use(0);
        check("each bottle is empty on its own", w.logDrink(NOON + HOUR, DAY, 13, false), WaterLog.Logged.COUNTED);
        w.use(1);
        check("the other one still is", w.logDrink(NOON + 2 * HOUR, DAY, 14, false), WaterLog.Logged.EMPTY);

        // ---- two bottles: 500 ml at the office from Monday to Friday, 1 L at the hostel
        w = twoBottles();
        long monday = SATURDAY + 2;
        check("office on a workday", bottleAt(w, monday, 11), 500);
        check("hostel in the evening", bottleAt(w, monday, 21), 1000);
        check("hostel on Sunday at office time", bottleAt(w, monday + 6, 11), 1000);
        check("nothing known about 3 AM: the last bottle stays", bottleAt(w, monday, 3), 1000);
        check("kept over a restart", bottleAt(WaterLog.decode(w.encode()), monday, 11), 500);
        check("round trip with two", WaterLog.decode(w.encode()).encode(), w.encode());

        w = on();
        w.setBottle(0, 1000);
        w.setBottle(1, 500);
        w.refill(NOON, DAY, 12);
        w.drink(NOON + MIN, DAY);
        w.pickBottle(1, NOON + 2 * MIN, DAY, 12);
        w.refill(NOON + 2 * MIN, DAY, 12);
        w.drink(NOON + 3 * MIN, DAY);
        check("each bottle has its own level", w.bottleMl() + " " + w.leftMl(), "500 250");
        w.use(0);
        check("the other one is untouched", w.bottleMl() + " " + w.leftMl(), "1000 750");
        w.use(1);
        for (int i = 0; i < 4; i++) w.drink(NOON + 4 * MIN, DAY);
        w.refill(NOON + 5 * MIN, DAY, 12);
        check("500 ml in 5 drinks", w.drinkMl() + " " + w.bottlesLearned(), "100 1");
        w.use(0);
        check("a bottle not emptied yet borrows the estimate", w.drinkMl() + " " + w.bottlesLearned(), "100 0");

        w = on();
        w.setBottle(0, 1000);
        w.setBottle(1, 500);
        w.refill(NOON, DAY, 12);
        w.drink(NOON + HOUR, DAY); // sure: 1 L was just refilled
        w.drink(NOON + 5 * HOUR, DAY);
        w.drink(NOON + 6 * HOUR, DAY); // both guessed, and wrong
        w.pickBottle(1, NOON + 7 * HOUR, DAY, 19);
        check("drinks of a wrong guess move over", w.leftMl(), 0);
        w.use(0);
        check("the certain one stays", w.leftMl(), 750);
        w.use(1);
        w.pickBottle(0, NOON + 7 * HOUR, DAY, 19);
        check("and back again after a slip", w.leftMl(), 250);

        w = on();
        w.setBottle(0, 1000);
        check("two bottles need two sizes", w.sizeFits(1, 1000) + " " + w.sizeFits(0, 1000) + " " + w.sizeFits(1, 500), "false true true");
        w.setBottle(1, 500);
        w.removeBottle(0);
        check("removing one leaves the other", w.bottles() + " " + w.bottleMl(), "1 500");
        w = WaterLog.decode("bottle 750\nknown 1\nsips 2\nfull 1\nper 150\nusing 1\nuse 1 1 1\n");
        check("a log of the version with one bottle", w.bottles() + " " + w.using() + " " + w.drinkMl() + " " + w.leftMl(), "1 0 150 450");

        // ---- saving
        w = answered(15, 3, 1, DAY);
        w.setBottle(0, 750);
        w.ring = true;
        w.refill(NOON, DAY, 12);
        empty(w, 3);
        w.drink(NOON, DAY);
        check("round trip", WaterLog.decode(w.encode()).encode(), w.encode());
        check("ring and vibrate are kept", WaterLog.decode(w.encode()).ring + " " + WaterLog.decode(w.encode()).vibrate, "true false");
        check("and are off by default", new WaterLog().ring || new WaterLog().vibrate, false);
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
