package com.ab.pocospotlight.search;

import com.ab.pocospotlight.*;

import static com.ab.pocospotlight.search.SearchMatcher.extractInitials;
import java.util.Locale;

public final class ActionEntry {
    // Device action ids (SpotlightActivity.executeDeviceAction).
    public static final int ACT_VOL_UP = 1;
    public static final int ACT_VOL_DOWN = 2;
    public static final int ACT_MUTE = 3;
    public static final int ACT_UNMUTE = 4;
    public static final int ACT_TORCH_ON = 5;
    public static final int ACT_TORCH_OFF = 6;
    public static final int ACT_SCREENSHOT = 7;
    public static final int ACT_LOCK = 8;
    public static final int ACT_NOTIFS = 9;
    public static final int ACT_QUICK_SETTINGS = 10;
    public static final int ACT_OPTIMIZER_LOGS = 16;
    public static final int ACT_QUICKBALL = 17;
    public static final int ACT_LOCAL_INDEX = 18;
    public static final int ACT_EXPORT_LOG = 19;
    public static final int ACT_WELLBEING = 20;
    public static final int ACT_APP_INFO = 21;
    public static final int ACT_LIVE_GOOGLE = 22;

    public final String title;
    public final String titleLower;
    public final String subtitle;
    public final String initials;
    public final int actionId;

    public ActionEntry(String title, String subtitle, int actionId) {
        this.title = title;
        this.titleLower = title.toLowerCase(Locale.ROOT);
        this.subtitle = subtitle;
        this.initials = extractInitials(this.titleLower);
        this.actionId = actionId;
    }
}
