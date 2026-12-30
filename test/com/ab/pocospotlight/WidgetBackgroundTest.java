package com.ab.pocospotlight;

import java.io.File;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every widget starts on a solid card, whose colour is set for light and dark mode, before and after Android 12,
 * except the apps widget, which has no card. Run from the repository root.
 */
public class WidgetBackgroundTest {
    public static void main(String[] args) throws Exception {
        int layouts = 0;
        for (File f : new File("res/layout").listFiles()) {
            if (!f.getName().startsWith("widget_")) continue;
            layouts++;
            if (f.getName().equals("widget_time_apps.xml")) {
                if (read(f).contains("android:background")) throw new AssertionError("the apps widget has a background");
                continue;
            }
            String card = find(read(f), "android:background=\"@drawable/(\\w+)\"", f.getName()); // the root's comes first
            String color = find(read(new File("res/drawable/" + card + ".xml")), "<solid android:color=\"([^\"]+)\"", card);
            String named = "<color name=\"" + color.substring("@color/".length()) + "\">([^<]+)<";
            for (String dir : new String[]{"values", "values-night", "values-v31", "values-night-v31"})
                opaque(find(read(new File("res/" + dir + "/widget_colors.xml")), named, dir + " " + color), f.getName() + " " + dir);
        }
        if (layouts == 0) throw new AssertionError("no widget layouts found");
        System.out.println("WidgetBackgroundTest: all checks passed (" + layouts + " layouts)");
    }

    private static void opaque(String color, String where) {
        if (color.startsWith("@android:color/system_")) return; // the device palette is opaque
        if (color.length() != 7 && !color.toUpperCase().startsWith("#FF"))
            throw new AssertionError(where + " is see-through: " + color);
    }

    private static String find(String xml, String regex, String where) {
        Matcher m = Pattern.compile(regex).matcher(xml);
        if (!m.find()) throw new AssertionError("nothing matches in " + where);
        return m.group(1);
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), "UTF-8");
    }
}
