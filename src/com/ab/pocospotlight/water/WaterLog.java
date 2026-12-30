package com.ab.pocospotlight.water;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What was drunk, what is left in the bottle, and at which hours of each weekday the user is near it. Decides when to ask.
 * The amount per drink is not asked for but learned: a full bottle emptied in 5 drinks means a fifth of it each.
 * There can be two bottles, such as one at the office and one at home. Each keeps its own level, and which one is in
 * use is learned from the times at which they are refilled.
 * Learns the hours from answers to a reminder and from what is logged by hand. A log can only say "near", never "away",
 * so it counts once per hour and day; the reminders in that hour on the other days supply the rest.
 * Pure Java so it can be tested on the JVM.
 */
public final class WaterLog {

    public static final int FIRST_HOUR = 7, END_HOUR = 23; // never asks outside these hours
    public static final int REMIND_PERCENT = 70;
    static final int LEARN_ANSWERS = 5;      // an hour with fewer answers is still being learned, so it asks
    private static final int LEARN_SLOT = 3; // the same for one hour of one weekday, while it looks promising
    private static final int PRIOR = 2;      // the hour on all days counts as this many answers for one weekday
    static final int RETRY_DAYS = 8;         // a quiet hour is asked again this often, in case the routine changed. Not 7: each try is another weekday
    static final int RETRY_SLOT_DAYS = 28;   // the same for one weekday, when the hour is fine on other days
    static final long PAUSE_MS = 30 * 60_000L; // after "Not near it"
    static final long REPEAT_MS = 60_000L; // a drink logged this soon after another one is the same drink
    private static final long MIN_GAP_MS = 45 * 60_000L, MAX_GAP_MS = 180 * 60_000L;
    private static final int SLOT_CAP = 6;   // past this many answers both counts are halved: old habits fade
    private static final int KEEP_DAYS = 30;
    private static final int KEEP_RESULTS = 10;
    private static final int KEEP_BOTTLES = 5;
    private static final int FIRST_GUESS_ML = 250; // per drink, until the first bottle was emptied
    public static final int MAX_BOTTLES = 2;
    private static final long SURE_MS = 2 * 3_600_000L; // after a refill or a pick, the bottle is known this long
    private static final long MOVE_MS = 4 * 3_600_000L; // older drinks stay where they were logged
    private static final int USE_HOURS = 4;     // a refill says something about the hours less than this away
    private static final int SAME_WEEKDAY = 10; // and this much more about its own weekday, so a Sunday beats five workdays
    private static final int KEEP_USES = 60;
    public static final int MIN_BOTTLE_ML = 100, MAX_BOTTLE_ML = 5000;

    public enum Answer { DRANK, REFILLED, NOT_NEAR }

    public enum Logged { COUNTED, REPEATED, EMPTY }

    public boolean enabled;
    public boolean ring, vibrate; // when the block appears
    public int goalMl = 2000;
    private boolean bottleKnown; // the user entered the size
    private final List<Bottle> bottles = new ArrayList<>(Collections.singletonList(new Bottle(1000)));
    private int using;           // index in bottles
    private long sureAt;         // when the user last refilled or picked a bottle
    private int unsure, unsureOf; // the latest drinks in a row that were logged on a guess, and their bottle
    private final List<long[]> uses = new ArrayList<>(); // when each bottle was refilled or picked: {day, hour, bottle}
    public long lastDrinkAt;
    private long pausedUntil;
    private long nearHour = Long.MIN_VALUE; // the latest hour that was counted as near, in hours since day 0
    private long pendingDay = Long.MIN_VALUE; // the day of a question that is still waiting for its answer
    // One slot for each hour of each weekday, Monday 0 AM first.
    private final int[] near = new int[7 * 24], asked = new int[7 * 24];
    private final long[] askedDay = new long[7 * 24];
    private final Map<Long, Integer> days = new TreeMap<>(); // epoch day -> ml
    private String results = ""; // the latest answers, oldest first: 1 = was near, 0 = was not

    private static final class Bottle {
        int ml;
        int sips;         // drinks since the last refill
        boolean fromFull; // that refill was seen, so these drinks add up to one whole bottle
        final List<Integer> perDrink = new ArrayList<>(); // ml per drink of the latest times it was emptied

        Bottle(int ml) {
            this.ml = ml;
        }
    }

    // ---------------------------------------------------------------- asking

    /** Whether the phone should be blocked now. Once true it stays true that day until answer() or drink(). */
    public boolean due(long now, long day, int hour) {
        if (!enabled || hour < FIRST_HOUR || hour >= END_HOUR) return false;
        if (pendingDay != day && !newQuestion(now, day, hour)) return false;
        pendingDay = day;
        return true;
    }

    /** Whether a question of today was asked and not answered yet. */
    public boolean waiting(long day) {
        return enabled && pendingDay == day;
    }

    /**
     * When the next question of today comes up, or -1. None while one is waiting for its answer, and none planned
     * before the first hour, so that a look at the phone at night does not wake the user in the morning.
     */
    public long nextAsk(long now, ZoneId zone) {
        ZonedDateTime t = Instant.ofEpochMilli(now).atZone(zone);
        long day = t.toLocalDate().toEpochDay();
        if (!enabled || t.getHour() < FIRST_HOUR || pendingDay == day) return -1;
        // Only at these moments can the answer turn from no to yes.
        List<Long> moments = new ArrayList<>(Arrays.asList(now, pausedUntil, lastDrinkAt + gapMs() / 2, lastDrinkAt + gapMs()));
        for (int h = t.getHour() + 1; h < END_HOUR; h++) moments.add(t.toLocalDate().atTime(h, 0).atZone(zone).toInstant().toEpochMilli());
        Collections.sort(moments);
        for (long m : moments) {
            ZonedDateTime at = Instant.ofEpochMilli(m).atZone(zone);
            if (m < now || at.toLocalDate().toEpochDay() != day || at.getHour() >= END_HOUR) continue;
            if (newQuestion(m, day, at.getHour())) return m;
        }
        return -1;
    }

    private boolean newQuestion(long now, long day, int hour) {
        if (ml(day) >= goalMl) return false;
        long pause = pausedUntil - now;
        if (pause > 0 && pause <= PAUSE_MS) return false; // longer: the clock was set back
        long since = now - lastDrinkAt;
        if (since >= 0 && since < gapMs() && !(since >= gapMs() / 2 && lastChance(day, hour))) return false;
        return worthAsking(day, hour);
    }

    private boolean worthAsking(long day, int hour) {
        int s = slot(day, hour), answers = 0;
        long lastDay = Long.MIN_VALUE;
        for (int i = hour; i < asked.length; i += 24) {
            answers += asked[i];
            if (asked[i] > 0) lastDay = Math.max(lastDay, askedDay[i]);
        }
        return answers < LEARN_ANSWERS || asked[s] == 0
                || asked[s] < LEARN_SLOT && (near[s] > 0 || share(hour) * 100 >= REMIND_PERCENT)
                || recommended(day, hour)
                || day - lastDay >= RETRY_DAYS || day - askedDay[s] >= RETRY_SLOT_DAYS;
    }

    /** Near the bottle now, but usually away from it in the next hour: better a bit early than hours late. */
    private boolean lastChance(long day, int hour) {
        return hour + 1 < END_HOUR && recommended(day, hour) && !worthAsking(day, hour + 1);
    }

    private static int slot(long day, int hour) {
        return (int) Math.floorMod(day + 3, 7L) * 24 + hour; // epoch day 0 was a Thursday
    }

    /** Share of near answers at this hour over all weekdays: a half with no answers, then moving to the real share. */
    private float share(int hour) {
        int n = 0, a = 0;
        for (int i = hour; i < asked.length; i += 24) {
            n += near[i];
            a += asked[i];
        }
        return (n + 1f) / (a + 2);
    }

    /** Spreads the goal evenly over the waking hours. */
    long gapMs() {
        long gap = (END_HOUR - FIRST_HOUR) * 3_600_000L * drinkMl() / goalMl;
        return Math.max(MIN_GAP_MS, Math.min(MAX_GAP_MS, gap));
    }

    /**
     * Chance in % that the user is near the bottle at this hour of this day's weekday. Starts from the hour on all
     * days, and the more answers this weekday has, the more only they count.
     */
    public int nearPercent(long day, int hour) {
        int s = slot(day, hour);
        return Math.round(100f * (near[s] + PRIOR * share(hour)) / (asked[s] + PRIOR));
    }

    /** A good time for a reminder. */
    public boolean recommended(long day, int hour) {
        return nearPercent(day, hour) >= REMIND_PERCENT;
    }

    public void answer(Answer a, long now, long day, int hour) {
        boolean isNear = a != Answer.NOT_NEAR;
        learn(isNear, day, hour);
        results += isNear ? '1' : '0';
        if (results.length() > KEEP_RESULTS) results = results.substring(results.length() - KEEP_RESULTS);
        if (isNear) {
            if (a == Answer.REFILLED) refill(now, day, hour);
            drink(now, day); // on the reminder a refill comes with a drink from the full bottle
            return;
        }
        pendingDay = Long.MIN_VALUE;
        pausedUntil = now + PAUSE_MS;
    }

    private void learn(boolean isNear, long day, int hour) {
        int s = slot(day, hour);
        asked[s]++;
        if (isNear) {
            near[s]++;
            nearHour = day * 24 + hour;
        }
        if (asked[s] > SLOT_CAP) {
            asked[s] /= 2;
            near[s] /= 2;
        }
        askedDay[s] = day;
    }

    /**
     * A drink that the user logged without being asked. Only COUNTED changes anything.
     *
     * @param notEmpty the user says that there was water left in a bottle that should be empty. Without this way
     *                 around the estimate, a bottle could never turn out to last longer than expected.
     */
    public Logged logDrink(long now, long day, int hour, boolean notEmpty) {
        if (now >= lastDrinkAt && now - lastDrinkAt < REPEAT_MS) return Logged.REPEATED;
        if (needsRefill() && !notEmpty) return Logged.EMPTY;
        drink(now, day);
        logged(day, hour);
        return Logged.COUNTED;
    }

    /** A refill that the user logged without being asked. */
    public void logRefill(long now, long day, int hour) {
        refill(now, day, hour);
        logged(day, hour);
    }

    /** Several logs in one hour are one visit to the bottle, not several proofs. */
    private void logged(long day, int hour) {
        if (hour >= FIRST_HOUR && hour < END_HOUR && nearHour != day * 24 + hour) learn(true, day, hour);
    }

    // ---------------------------------------------------------------- drinking

    /** Taken from the bottle in use. */
    void drink(long now, long day) {
        Bottle b = bottles.get(using);
        days.merge(day, drinkMl(), Integer::sum);
        days.keySet().removeIf(d -> d <= day - KEEP_DAYS);
        b.sips++;
        unsure = sure(now) ? 0 : unsureOf == using ? unsure + 1 : 1;
        unsureOf = using;
        lastDrinkAt = now;
        pendingDay = Long.MIN_VALUE;
    }

    /** The bottle in use was empty and is full again. */
    void refill(long now, long day, int hour) {
        Bottle b = bottles.get(using);
        // One drink since the last refill is a bottle topped up, unless it is so small that one drink can empty it.
        if (b.fromFull && (b.sips > 1 || b.sips == 1 && b.ml <= FIRST_GUESS_ML)) {
            b.perDrink.add(Math.max(1, b.ml / b.sips));
            if (b.perDrink.size() > KEEP_BOTTLES) b.perDrink.remove(0);
        }
        b.sips = 0;
        b.fromFull = true;
        unsure = 0;
        seen(now, day, hour);
    }

    // ---------------------------------------------------------------- which bottle

    /**
     * Guesses the bottle in use from the hours and weekdays at which each one was refilled or picked. Right after such
     * a tap there is nothing to guess, and with nothing known about this time of day the last bottle stays.
     */
    public void guessBottle(long now, long day, int hour) {
        if (bottles.size() < 2 || sure(now)) return;
        int[] votes = new int[bottles.size()];
        for (long[] u : uses) {
            int apart = Math.abs((int) u[1] - hour);
            int close = USE_HOURS - Math.min(apart, 24 - apart);
            if (close > 0) votes[(int) u[2]] += close * (Math.floorMod(u[0] - day, 7L) == 0 ? SAME_WEEKDAY : 1);
        }
        if (votes[1 - using] > votes[using]) using = 1 - using;
    }

    /** The user says which bottle it is. Drinks just logged by a wrong guess move over to it. */
    public void pickBottle(int which, long now, long day, int hour) {
        if (which != using && unsure > 0 && unsureOf == using && now - lastDrinkAt < MOVE_MS) {
            Bottle wrong = bottles.get(using);
            int moved = Math.min(unsure, wrong.sips);
            wrong.sips -= moved;
            bottles.get(which).sips += moved;
            unsureOf = which;
        }
        using = which;
        seen(now, day, hour);
    }

    private void seen(long now, long day, int hour) {
        sureAt = now;
        if (bottles.size() < 2) return;
        long[] last = uses.isEmpty() ? null : uses.get(uses.size() - 1);
        if (last != null && last[0] == day && last[1] == hour) uses.remove(uses.size() - 1); // a correction, or a second tap
        uses.add(new long[]{day, hour, using});
        if (uses.size() > KEEP_USES) uses.remove(0);
    }

    private boolean sure(long now) {
        return now >= sureAt && now - sureAt < SURE_MS;
    }

    public int bottles() {
        return bottles.size();
    }

    /** Index of the bottle in use. */
    public int using() {
        return using;
    }

    /** For an answer to a question that was asked about this bottle. */
    void use(int which) {
        using = which;
    }

    /** Changes a bottle's size, or adds the second bottle. Two bottles of one size could not be told apart. */
    public void setBottle(int which, int ml) {
        if (!sizeFits(which, ml)) throw new IllegalArgumentException(ml + " ml");
        bottleKnown = true;
        if (which == bottles.size()) {
            bottles.add(new Bottle(ml));
            return;
        }
        Bottle b = bottles.get(which);
        if (ml == b.ml) return;
        b.ml = ml; // what was learned per drink stays, but the drinks so far were from the other size
        b.sips = 0;
        b.fromFull = false;
    }

    public boolean sizeFits(int which, int ml) {
        return ml >= MIN_BOTTLE_ML && ml <= MAX_BOTTLE_ML && which < MAX_BOTTLES
                && (bottles.size() <= 1 - which || bottles.get(1 - which).ml != ml);
    }

    /** Only while there are two. */
    public void removeBottle(int which) {
        bottles.remove(which);
        using = 0;
        unsure = 0;
        uses.clear();
    }

    /**
     * Estimated ml per drink from the bottle in use: the middle value of its latest refills, so one refilled half full
     * changes little. Until it was emptied once, the other bottle's estimate serves.
     */
    public int drinkMl() {
        Bottle b = bottles.get(using);
        List<Integer> sorted = new ArrayList<>(b.perDrink);
        if (sorted.isEmpty() && bottles.size() > 1) sorted.addAll(bottles.get(1 - using).perDrink);
        if (sorted.isEmpty()) return Math.min(FIRST_GUESS_ML, b.ml);
        Collections.sort(sorted);
        int n = sorted.size();
        return Math.min(b.ml, (sorted.get((n - 1) / 2) + sorted.get(n / 2)) / 2);
    }

    /** How many emptied bottles the estimate rests on; 0 = a first guess, or taken from the other bottle. */
    public int bottlesLearned() {
        return bottles.get(using).perDrink.size();
    }

    /** The bottle in use. */
    public int bottleMl() {
        return bottleMl(using);
    }

    public int bottleMl(int which) {
        return bottles.get(which).ml;
    }

    public boolean bottleKnown() {
        return bottleKnown;
    }

    public int leftMl() {
        return Math.max(0, bottleMl() - bottles.get(using).sips * drinkMl());
    }

    /** Drinks left in the bottle, to the nearest whole one. */
    public int drinksLeft() {
        return Math.round(leftMl() / (float) drinkMl());
    }

    public boolean needsRefill() {
        return drinksLeft() == 0;
    }

    public int ml(long day) {
        return days.getOrDefault(day, 0);
    }

    /** Answers and logs that the routine rests on. Old ones fade. */
    public int learnedFrom() {
        int n = 0;
        for (int a : asked) n += a;
        return n;
    }

    /** How many of the latest answers there are, and how many of those were near the bottle: {near, all}. */
    public int[] recent() {
        int n = 0;
        for (char c : results.toCharArray()) if (c == '1') n++;
        return new int[]{n, results.length()};
    }

    // ---------------------------------------------------------------- saving

    public String encode() {
        StringBuilder sb = new StringBuilder();
        line(sb, "enabled", enabled ? 1 : 0);
        line(sb, "ring", ring ? 1 : 0);
        line(sb, "vibrate", vibrate ? 1 : 0);
        line(sb, "goal", goalMl);
        line(sb, "known", bottleKnown ? 1 : 0);
        for (int i = 0; i < bottles.size(); i++) { // the lines after a bottle are about that bottle
            Bottle b = bottles.get(i);
            line(sb, i == 0 ? "bottle" : "second", b.ml);
            line(sb, "sips", b.sips);
            line(sb, "full", b.fromFull ? 1 : 0);
            for (int ml : b.perDrink) line(sb, "per", ml);
        }
        line(sb, "using", using);
        line(sb, "sure", sureAt);
        sb.append("unsure ").append(unsure).append(' ').append(unsureOf).append('\n');
        for (long[] u : uses) sb.append("use ").append(u[0]).append(' ').append(u[1]).append(' ').append(u[2]).append('\n');
        line(sb, "last", lastDrinkAt);
        line(sb, "paused", pausedUntil);
        line(sb, "pending", pendingDay);
        line(sb, "near", nearHour);
        for (int s = 0; s < asked.length; s++) { // the weekday follows from the day of the last answer
            if (asked[s] > 0) sb.append("hour ").append(s % 24).append(' ').append(near[s]).append(' ')
                    .append(asked[s]).append(' ').append(askedDay[s]).append('\n');
        }
        for (Map.Entry<Long, Integer> d : days.entrySet()) {
            sb.append("day ").append(d.getKey()).append(' ').append(d.getValue()).append('\n');
        }
        if (!results.isEmpty()) sb.append("results ").append(results).append('\n');
        return sb.toString();
    }

    private static void line(StringBuilder sb, String key, long value) {
        sb.append(key).append(' ').append(value).append('\n');
    }

    /** Unreadable lines are skipped, so one bad line never loses the rest. */
    public static WaterLog decode(String saved) {
        WaterLog w = new WaterLog();
        if (saved == null) return w;
        Bottle b = w.bottles.get(0);
        for (String l : saved.split("\n")) {
            String[] f = l.split(" ");
            try {
                switch (f[0]) {
                    case "enabled": w.enabled = f[1].equals("1"); break;
                    case "ring": w.ring = f[1].equals("1"); break;
                    case "vibrate": w.vibrate = f[1].equals("1"); break;
                    case "goal": w.goalMl = positive(f[1]); break;
                    case "bottle": b.ml = positive(f[1]); break;
                    case "second":
                        if (w.bottles.size() == MAX_BOTTLES) break;
                        b = new Bottle(positive(f[1]));
                        w.bottles.add(b);
                        break;
                    case "known": w.bottleKnown = f[1].equals("1"); break;
                    case "sips": b.sips = Integer.parseInt(f[1]); break;
                    case "full": b.fromFull = f[1].equals("1"); break;
                    case "per": b.perDrink.add(positive(f[1])); break;
                    case "using": w.using = w.index(f[1]); break;
                    case "sure": w.sureAt = Long.parseLong(f[1]); break;
                    case "unsure": {
                        int n = Integer.parseInt(f[1]);
                        w.unsureOf = w.index(f[2]);
                        w.unsure = n;
                        break;
                    }
                    case "use": w.uses.add(new long[]{Long.parseLong(f[1]), Integer.parseInt(f[2]), w.index(f[3])}); break;
                    case "last": w.lastDrinkAt = Long.parseLong(f[1]); break;
                    case "paused": w.pausedUntil = Long.parseLong(f[1]); break;
                    case "pending": w.pendingDay = Long.parseLong(f[1]); break;
                    case "near": w.nearHour = Long.parseLong(f[1]); break;
                    case "hour": {
                        int h = Integer.parseInt(f[1]), n = Integer.parseInt(f[2]), a = Integer.parseInt(f[3]);
                        long d = Long.parseLong(f[4]);
                        if (h < 0 || h > 23) break;
                        int s = slot(d, h);
                        w.near[s] = n;
                        w.asked[s] = a;
                        w.askedDay[s] = d;
                        break;
                    }
                    case "day": w.days.put(Long.parseLong(f[1]), Integer.parseInt(f[2])); break;
                    case "results": w.results = f[1]; break;
                    default: break;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return w;
    }

    private int index(String s) {
        int i = Integer.parseInt(s);
        bottles.get(i); // refuses a bottle that is not there
        return i;
    }

    private static int positive(String s) {
        int v = Integer.parseInt(s);
        if (v <= 0) throw new IllegalArgumentException(s);
        return v;
    }

    /** "250 ml", "1 L", "1.25 L". */
    public static String amount(int ml) {
        if (ml < 1000) return ml + " ml";
        String l = String.format(java.util.Locale.US, "%.2f", ml / 1000f);
        return l.replaceAll("\\.?0+$", "") + " L";
    }
}
