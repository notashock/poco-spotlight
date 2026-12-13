package com.ab.pocospotlight;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

public class SpotlightApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        // Pre-warm lightweight indexes in background so widget tap -> search is instant
        SpotlightActivity.prewarmIndexes(this);

        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addDataScheme("package");
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                SpotlightActivity.invalidateAppIndexes();
            }
        }, pkgFilter);
    }
}
