package com.ab.pocospotlight;

/** Plain-JVM self-check for WidgetSize: common launcher sizes land in the right layout. */
public class WidgetSizeTest {
    private static void check(int w, int h, WidgetSize expected) {
        WidgetSize got = WidgetSize.of(w, h);
        if (got != expected) throw new AssertionError(w + "x" + h + ": expected " + expected + " got " + got);
    }

    public static void main(String[] args) {
        check(160, 70, WidgetSize.SMALL);
        check(330, 70, WidgetSize.WIDE);
        check(160, 160, WidgetSize.SQUARE);
        check(330, 160, WidgetSize.WIDE_TALL);
        check(250, 56, WidgetSize.WIDE);
        check(250, 110, WidgetSize.WIDE_TALL);
        check(110, 110, WidgetSize.SQUARE);
        System.out.println("WidgetSizeTest: all checks passed");
    }
}
