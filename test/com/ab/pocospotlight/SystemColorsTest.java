package com.ab.pocospotlight;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * From Android 12 on, every app colour comes from the device palette, in light and dark mode. Android prefers a
 * -night file to a -v31 one, so a colour missing from values-night-v31 would quietly be the old brown in dark mode.
 * Run from the repository root.
 */
public class SystemColorsTest {
    public static void main(String[] args) throws Exception {
        int checked = 0;
        for (String file : new String[]{"colors.xml", "widget_colors.xml"}) {
            Map<String, String> base = colors("values", file);
            for (String dir : new String[]{"values-v31", "values-night-v31"}) {
                Map<String, String> system = colors(dir, file);
                if (!system.keySet().equals(base.keySet()))
                    throw new AssertionError(dir + "/" + file + " names other colours than values/" + file);
                for (Map.Entry<String, String> c : system.entrySet()) {
                    if (!fromSystem(c.getValue())) throw new AssertionError(dir + " " + c.getKey() + " is fixed: " + c.getValue());
                    checked++;
                }
            }
        }
        // Text against what it is drawn on. The number in a palette name is its darkness, whatever the wallpaper is.
        for (String dir : new String[]{"values-v31", "values-night-v31"}) {
            Map<String, String> c = colors(dir, "colors.xml");
            for (String text : new String[]{"sp_text", "sp_text_soft", "sp_text_secondary", "sp_text_tertiary", "sp_accent", "sp_water"})
                for (String under : new String[]{"sp_bg", "wb_card"}) apart(c, text, under, dir);
            apart(c, "sp_accent", "wb_tonal", dir);
            apart(c, "wb_on_accent", "sp_accent", dir);
            apart(c, "wb_on_accent", "sp_water", dir);
            apart(c, "qb_text", "qb_fill", dir);
            apart(c, "sp_accent", "qb_fill", dir);
        }
        System.out.println("SystemColorsTest: all checks passed (" + checked + " colours)");
    }

    /** From the palette, a see-through form of such a colour, or plain see-through black or white. */
    private static boolean fromSystem(String value) throws Exception {
        if (value.startsWith("@android:color/system_")) return true;
        if (value.startsWith("@color/sys_")) {
            String xml = read(new File("res/color/" + value.substring("@color/".length()) + ".xml"));
            return xml.contains("android:color=\"@color/sp_");
        }
        return value.matches("#[0-9A-Fa-f]{2}(000000|FFFFFF)");
    }

    /** 500 steps or more is a contrast of at least 4.5 : 1 in Android's palettes. */
    private static void apart(Map<String, String> c, String a, String b, String dir) {
        if (Math.abs(shade(c.get(a)) - shade(c.get(b))) < 500) throw new AssertionError(dir + ": " + a + " is hard to read on " + b);
    }

    private static int shade(String value) {
        return Integer.parseInt(value.substring(value.lastIndexOf('_') + 1));
    }

    private static Map<String, String> colors(String dir, String file) throws Exception {
        Map<String, String> out = new TreeMap<>();
        Matcher m = Pattern.compile("<color name=\"(\\w+)\">([^<]+)<").matcher(read(new File("res/" + dir + "/" + file)));
        while (m.find()) out.put(m.group(1), m.group(2));
        if (out.isEmpty()) throw new AssertionError("no colours in " + dir + "/" + file);
        return out;
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), "UTF-8");
    }
}
