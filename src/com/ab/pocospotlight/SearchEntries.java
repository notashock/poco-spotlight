package com.ab.pocospotlight;

import static com.ab.pocospotlight.SearchMatcher.extractInitials;

import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;

import java.util.Locale;

// Rows of the search indexes and the result list, shared by the search screen and its modules.
final class AppEntry {
    final String title;
    final String titleLower;
    final String initials;
    final String packageName;
    final Intent launchIntent;
    final boolean canUninstall;
    final String searchUrlTemplate;

    AppEntry(String title, String packageName, Intent launchIntent, boolean canUninstall) {
        this(title, packageName, launchIntent, canUninstall, null);
    }

    AppEntry(String title, String packageName, Intent launchIntent, boolean canUninstall, String searchUrlTemplate) {
        this.title = title;
        this.titleLower = title.toLowerCase(Locale.ROOT);
        this.initials = extractInitials(this.titleLower);
        this.packageName = packageName;
        this.launchIntent = launchIntent;
        this.canUninstall = canUninstall;
        this.searchUrlTemplate = searchUrlTemplate;
    }
}

final class ActionEntry {
    // Device action ids (SpotlightActivity.executeDeviceAction).
    static final int ACT_VOL_UP = 1;
    static final int ACT_VOL_DOWN = 2;
    static final int ACT_MUTE = 3;
    static final int ACT_UNMUTE = 4;
    static final int ACT_TORCH_ON = 5;
    static final int ACT_TORCH_OFF = 6;
    static final int ACT_SCREENSHOT = 7;
    static final int ACT_LOCK = 8;
    static final int ACT_NOTIFS = 9;
    static final int ACT_QUICK_SETTINGS = 10;
    static final int ACT_OPTIMIZER_LOGS = 16;
    static final int ACT_QUICKBALL = 17;
    static final int ACT_LOCAL_INDEX = 18;
    static final int ACT_EXPORT_LOG = 19;
    static final int ACT_WELLBEING = 20;
    static final int ACT_APP_INFO = 21;

    final String title;
    final String titleLower;
    final String subtitle;
    final String initials;
    final int actionId;

    ActionEntry(String title, String subtitle, int actionId) {
        this.title = title;
        this.titleLower = title.toLowerCase(Locale.ROOT);
        this.subtitle = subtitle;
        this.initials = extractInitials(this.titleLower);
        this.actionId = actionId;
    }
}

final class SettingEntry {
    final String title;
    final String titleLower;
    final String subtitle;
    final String subtitleLower;
    final String initials;
    final Intent intent;

    SettingEntry(String title, String subtitle, String action) {
        this.title = title;
        this.titleLower = title.toLowerCase(Locale.ROOT);
        this.subtitle = subtitle;
        this.subtitleLower = subtitle.toLowerCase(Locale.ROOT);
        this.initials = extractInitials(this.titleLower);
        this.intent = new Intent(action);
        this.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}

final class SearchItem {
    String title;
    String subtitle;
    String badge;
    String appPackage; // Lazy-loaded via LruCache
    String folderKey;  // Non-null for storage files/folders
    String filePath;   // Local path for delete
    Uri mediaUri;      // MediaStore URI for delete
    Uri contactUri;    // Contact URI for edit
    String contactPhone; // Contact rows: this row's number (call button)
    long waDataId;       // Contact rows: WhatsApp profile row for this exact number, 0 if not on WhatsApp
    String waNumber;     // Contact rows: WhatsApp number of this contact, opens the chat via wa.me
    boolean isDirectory;
    boolean canUninstall;
    int actionId;      // Non-zero for built-in device functions
    int iconResId;
    Drawable icon;
    Intent intent;
    AppEntry searchApp; // "Search in" rows: target app; DeviceSearch.attachIntents builds the intent
    String searchText;  // "Search in" and web rows: the text to search for
    int score;
}
