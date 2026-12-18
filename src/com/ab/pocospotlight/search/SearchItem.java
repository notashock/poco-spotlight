package com.ab.pocospotlight.search;

import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;

public final class SearchItem {
    public String title;
    public String subtitle;
    public String badge;
    public String appPackage; // Lazy-loaded via LruCache
    public String folderKey;  // Non-null for storage files/folders
    public String filePath;   // Local path for delete
    public Uri mediaUri;      // MediaStore URI for delete
    public Uri contactUri;    // Contact URI for edit
    public String contactPhone; // Contact rows: this row's number (call button)
    public long waDataId;       // Contact rows: WhatsApp profile row for this exact number, 0 if not on WhatsApp
    public String waNumber;     // Contact rows: WhatsApp number of this contact, opens the chat via wa.me
    public boolean isDirectory;
    public boolean canUninstall;
    public int actionId;      // Non-zero for built-in device functions
    public int iconResId;
    public Drawable icon;
    public Intent intent;
    public AppEntry searchApp; // "Search in" rows: target app; DeviceSearch.attachIntents builds the intent
    public String searchText;  // "Search in" and web rows: the text to search for
    public int score;
}
