package com.ab.pocospotlight;

import android.app.Application;

public class SpotlightApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        // Pre-warm lightweight indexes in background so widget tap -> search is instant
        SpotlightActivity.prewarmIndexes(this);
    }
}
