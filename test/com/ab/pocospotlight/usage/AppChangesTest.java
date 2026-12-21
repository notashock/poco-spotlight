package com.ab.pocospotlight.usage;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class AppChangesTest {
    public static void main(String[] args) {
        Map<String, String> before = new TreeMap<>();
        before.put("com.a", "Alpha");
        before.put("com.b", "Beta\twith tab");
        Map<String, String> now = new TreeMap<>();
        now.put("com.a", "Alpha");
        now.put("com.c", "Gamma");

        // Round trip, tabs in labels can't break the format.
        Map<String, String> back = AppChanges.decode(AppChanges.encode(before));
        check(back.size() == 2 && back.get("com.b").equals("Beta with tab"), "round trip " + back);
        check(AppChanges.decode(null).isEmpty() && AppChanges.decode("").isEmpty(), "empty decode");

        List<String> d = AppChanges.diff(back, now, "T");
        check(d.size() == 2, "two changes " + d);
        check(d.get(0).equals("T\tRemoved\tBeta with tab\tcom.b"), "removed first " + d.get(0));
        check(d.get(1).equals("T\tInstalled\tGamma\tcom.c"), "installed " + d.get(1));
        check(AppChanges.diff(now, now, "T").isEmpty(), "no change, no lines");

        java.util.Map<String, String> was = new java.util.TreeMap<>(), is = new java.util.TreeMap<>();
        was.put("a", "Maps"); was.put("b", "Clock"); was.put("c", "Old Name"); was.put("d", "Mail");
        is.put("e", "Clock"); is.put("c", "New Name"); is.put("d", "MAIL");
        check(AppChanges.removedTitles(was, is).toString().equals("[maps]"), "removed names, not one still in use");
        check(AppChanges.renamedTitles(was, is).toString().equals("{old name=new name}"), "renamed in an update");
        check(AppChanges.removedTitles(is, is).isEmpty() && AppChanges.renamedTitles(is, is).isEmpty(), "plain update: nothing");
        System.out.println("AppChangesTest: all checks passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
