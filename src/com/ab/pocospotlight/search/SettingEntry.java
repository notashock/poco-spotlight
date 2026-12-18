package com.ab.pocospotlight.search;

import static com.ab.pocospotlight.search.SearchMatcher.extractInitials;
import android.content.Intent;
import java.util.Locale;

public final class SettingEntry {
    public final String title;
    public final String titleLower;
    public final String subtitle;
    public final String subtitleLower;
    public final String initials;
    public final Intent intent;

    public SettingEntry(String title, String subtitle, String action) {
        this.title = title;
        this.titleLower = title.toLowerCase(Locale.ROOT);
        this.subtitle = subtitle;
        this.subtitleLower = subtitle.toLowerCase(Locale.ROOT);
        this.initials = extractInitials(this.titleLower);
        this.intent = new Intent(action);
        this.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
