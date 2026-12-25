package com.ab.pocospotlight;

import java.io.File;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** No widget may use the system's update timer: it wakes a sleeping phone. Run from the repository root. */
public class WidgetWakeupTest {
    public static void main(String[] args) throws Exception {
        Pattern period = Pattern.compile("android:updatePeriodMillis=\"(\\d+)\"");
        int widgets = 0;
        for (File f : new File("res/xml").listFiles()) {
            String xml = new String(Files.readAllBytes(f.toPath()), "UTF-8");
            if (!xml.contains("<appwidget-provider")) continue;
            widgets++;
            Matcher m = period.matcher(xml);
            if (m.find() && !m.group(1).equals("0"))
                throw new AssertionError(f.getName() + " wakes the phone every " + m.group(1) + " ms; use WidgetTimer");
        }
        if (widgets == 0) throw new AssertionError("no widgets found in res/xml");
        System.out.println("WidgetWakeupTest: all checks passed (" + widgets + " widgets)");
    }
}
