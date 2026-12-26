package com.ab.pocospotlight.water;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What was drunk, what is left in the bottle, and at which hours the user is near it. Decides when to ask.
 * The amount per drink is not asked for but learned: a full bottle emptied in 5 drinks means a fifth of it each.
 * Learns only from answers to a reminder: a drink logged by hand says nothing about the times it was not logged.
 * Pure Java so it can be tested on the JVM.
 */
public final class WaterLog {

    public static final int REMIND_PERCENT = 70;
    static final int LEARN_ANSWERS = 5;      // an hour with fewer answers is still being learned, so it asks
    static final int RETRY_DAYS = 7;         // a quiet hour is asked again this often, in case the routine changed
    static final long PAUSE_MS = 30 * 60_000L; // after "Not near it" and "Refilled"
    static final long LATER_MS = 10 * 60_000L;
    private static final long MIN_GAP_MS = 45 * 60_000L, MAX_GAP_MS = 180 * 60_000L;
    private static final int HOUR_CAP = 20;  // past this many answers both counts are halved: old habits fade
    private static final int KEEP_DAYS = 30;
    private static final int KEEP_RESULTS = 10;
    private static final int KEEP_BOTTLES = 5;
    private static final int FIRST_GUESS_ML = 250; // per drink, until the first bottle was emptied
    public static final int MIN_BOTTLE_ML = 100, MAX_BOTTLE_ML = 5000;

    /** LATER only postpones the question; the others answer it. */
    public enum Answer { DRANK, REFILLED, NOT_NEAR, LATER }

    /** How it asks: a block, a block that can be postponed, or a notification. */
    public enum Style { STRICT, LATER, NOTIFY }

    public boolean enabled;
    public int goalMl = 2000;
    public Style style = Style.STRICT;
    public boolean ring, vibrate;
    private int gapMinutes;                  // at least this long between drinks; 0 = worked out from the goal
    private int startHour = 7, endHour = 23; // never asks outside these hours; 24 = midnight
    private int bottleMl = 1000;
    private boolean bottleKnown; // the user entered the size
    private int sips;            // drinks since the last refill
    private boolean fromFull;    // that refill was seen, so these drinks add up to one whole bottle
    private final List<Integer> perDrink = new ArrayList<>(); // ml per drink of the latest emptied bottles
    public long lastDrinkAt;
    private long pausedUntil;
    private long laterUntil; // the question is waiting, but not shown before this
    private long pendingDay = Long.MIN_VALUE; // the day of a question that is still waiting for its answer
    private final int[] near = new int[24], asked = new int[24];
    private final long[] askedDay = new long[24];
    private final Map<Long, Integer> days = new TreeMap<>(); // epoch day -> ml
    private String results = ""; // the latest answers, oldest first: 1 = was near, 0 = was not

    // ---------------------------------------------------------------- asking

    /** Whether to ask now. Once true it stays true that day until answer() or drink(), except while postponed. */
    public boolean due(long now, long day, int hour) {
        if (!enabled || hour < startHour || hour >= endHour) return false;
        long later = laterUntil - now;
        if (later > 0 && later <= LATER_MS) return false; // longer: the clock was set back
        if (pendingDay == day) return true;
        if (ml(day) >= goalMl) return false;
        long pause = pausedUntil - now;
        if (pause > 0 && pause <= PAUSE_MS) return false;
        long since = now - lastDrinkAt;
        if (since >= 0 && since < gapMs()) return false;
        if (!worthAsking(day, hour)) return false;
        pendingDay = day;
        return true;
    }

    private boolean worthAsking(long day, int hour) {
        return asked[hour] < LEARN_ANSWERS || nearPercent(hour) >= REMIND_PERCENT || day - askedDay[hour] >= RETRY_DAYS;
    }

    /** A question is waiting for its answer. */
    public boolean pending() {
        return pendingDay != Long.MIN_VALUE;
    }

    /** The chosen gap, or else the goal spread evenly over the hours in which it may ask. */
    public long gapMs() {
        if (gapMinutes > 0) return gapMinutes * 60_000L;
        long gap = (endHour - startHour) * 3_600_000L * drinkMl() / goalMl;
        return Math.max(MIN_GAP_MS, Math.min(MAX_GAP_MS, gap));
    }

    public int gapMinutes() {
        return gapMinutes;
    }

    /** 0 = worked out from the goal. */
    public void setGapMinutes(int minutes) {
        if (minutes < 0) throw new IllegalArgumentException(minutes + " min");
        gapMinutes = minutes;
    }

    public int startHour() {
        return startHour;
    }

    public int endHour() {
        return endHour;
    }

    public void setHours(int start, int end) {
        if (start < 0 || end > 24 || start >= end) throw new IllegalArgumentException(start + " to " + end);
        startHour = start;
        endHour = end;
    }

    /** Chance in % that the user is near the bottle at this hour: 50 with no answers, then moving to the real share. */
    public int nearPercent(int hour) {
        return Math.round(100f * (near[hour] + 1) / (asked[hour] + 2));
    }

    public void answer(Answer a, long now, long day, int hour) {
        if (a == Answer.LATER) {
            laterUntil = now + LATER_MS;
            return;
        }
        boolean isNear = a != Answer.NOT_NEAR;
        asked[hour]++;
        if (isNear) near[hour]++;
        if (asked[hour] > HOUR_CAP) {
            asked[hour] /= 2;
            near[hour] /= 2;
        }
        askedDay[hour] = day;
        results += isNear ? '1' : '0';
        if (results.length() > KEEP_RESULTS) results = results.substring(results.length() - KEEP_RESULTS);
        if (a == Answer.DRANK) {
            drink(now, day);
            return;
        }
        if (a == Answer.REFILLED) refill();
        pendingDay = Long.MIN_VALUE;
        pausedUntil = now + PAUSE_MS;
    }

    // ---------------------------------------------------------------- drinking

    public void drink(long now, long day) {
        days.merge(day, drinkMl(), Integer::sum);
        days.keySet().removeIf(d -> d <= day - KEEP_DAYS);
        sips++;
        lastDrinkAt = now;
        pendingDay = Long.MIN_VALUE;
    }

    /** The bottle was empty and is full again. */
    public void refill() {
        if (fromFull && sips > 0) {
            perDrink.add(Math.max(1, bottleMl / sips));
            if (perDrink.size() > KEEP_BOTTLES) perDrink.remove(0);
        }
        sips = 0;
        fromFull = true;
    }

    /** Estimated ml per drink: the middle value of the latest bottles, so one refilled half full changes little. */
    public int drinkMl() {
        if (perDrink.isEmpty()) return Math.min(FIRST_GUESS_ML, bottleMl);
        List<Integer> sorted = new ArrayList<>(perDrink);
        Collections.sort(sorted);
        int n = sorted.size();
        return Math.min(bottleMl, (sorted.get((n - 1) / 2) + sorted.get(n / 2)) / 2);
    }

    /** How many emptied bottles the estimate rests on; 0 = still a guess. */
    public int bottlesLearned() {
        return perDrink.size();
    }

    public int bottleMl() {
        return bottleMl;
    }

    public boolean bottleKnown() {
        return bottleKnown;
    }

    /** What was learned per drink stays. The drinks so far were from the other bottle, so they teach nothing. */
    public void setBottle(int ml) {
        if (ml < MIN_BOTTLE_ML || ml > MAX_BOTTLE_ML) throw new IllegalArgumentException(ml + " ml");
        bottleKnown = true;
        if (ml == bottleMl) return;
        bottleMl = ml;
        sips = 0;
        fromFull = false;
    }

    public int leftMl() {
        return Math.max(0, bottleMl - sips * drinkMl());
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

    public int answers() {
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
        line(sb, "goal", goalMl);
        sb.append("style ").append(style.name()).append('\n');
        line(sb, "ring", ring ? 1 : 0);
        line(sb, "vibrate", vibrate ? 1 : 0);
        line(sb, "gap", gapMinutes);
        sb.append("hours ").append(startHour).append(' ').append(endHour).append('\n');
        line(sb, "bottle", bottleMl);
        line(sb, "known", bottleKnown ? 1 : 0);
        line(sb, "sips", sips);
        line(sb, "full", fromFull ? 1 : 0);
        for (int ml : perDrink) line(sb, "per", ml);
        line(sb, "last", lastDrinkAt);
        line(sb, "paused", pausedUntil);
        line(sb, "later", laterUntil);
        line(sb, "pending", pendingDay);
        for (int h = 0; h < 24; h++) {
            if (asked[h] > 0) sb.append("hour ").append(h).append(' ').append(near[h]).append(' ')
                    .append(asked[h]).append(' ').append(askedDay[h]).append('\n');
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
        for (String l : saved.split("\n")) {
            String[] f = l.split(" ");
            try {
                switch (f[0]) {
                    case "enabled": w.enabled = f[1].equals("1"); break;
                    case "goal": w.goalMl = positive(f[1]); break;
                    case "style": w.style = Style.valueOf(f[1]); break;
                    case "ring": w.ring = f[1].equals("1"); break;
                    case "vibrate": w.vibrate = f[1].equals("1"); break;
                    case "gap": w.setGapMinutes(Integer.parseInt(f[1])); break;
                    case "hours": w.setHours(Integer.parseInt(f[1]), Integer.parseInt(f[2])); break;
                    case "bottle": w.bottleMl = positive(f[1]); break;
                    case "known": w.bottleKnown = f[1].equals("1"); break;
                    case "sips": w.sips = Integer.parseInt(f[1]); break;
                    case "full": w.fromFull = f[1].equals("1"); break;
                    case "per": w.perDrink.add(positive(f[1])); break;
                    case "last": w.lastDrinkAt = Long.parseLong(f[1]); break;
                    case "paused": w.pausedUntil = Long.parseLong(f[1]); break;
                    case "later": w.laterUntil = Long.parseLong(f[1]); break;
                    case "pending": w.pendingDay = Long.parseLong(f[1]); break;
                    case "hour": {
                        int h = Integer.parseInt(f[1]), n = Integer.parseInt(f[2]), a = Integer.parseInt(f[3]);
                        long d = Long.parseLong(f[4]);
                        w.near[h] = n;
                        w.asked[h] = a;
                        w.askedDay[h] = d;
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
