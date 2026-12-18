package com.ab.pocospotlight.search;

import static com.ab.pocospotlight.search.SearchMatcher.extractInitials;
import android.content.Intent;
import java.util.Locale;

public final class AppEntry {
    public final String title;
    public final String titleLower;
    public final String initials;
    public final String packageName;
    public final Intent launchIntent;
    public final boolean canUninstall;
    public final String searchUrlTemplate;

    public AppEntry(String title, String packageName, Intent launchIntent, boolean canUninstall) {
        this(title, packageName, launchIntent, canUninstall, null);
    }

    public AppEntry(String title, String packageName, Intent launchIntent, boolean canUninstall, String searchUrlTemplate) {
        this.title = title;
        this.titleLower = title.toLowerCase(Locale.ROOT);
        this.initials = extractInitials(this.titleLower);
        this.packageName = packageName;
        this.launchIntent = launchIntent;
        this.canUninstall = canUninstall;
        this.searchUrlTemplate = searchUrlTemplate;
    }
}
