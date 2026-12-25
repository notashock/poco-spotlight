package com.ab.pocospotlight;

import com.ab.pocospotlight.update.AppUpdater;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Hears from Android's installer how a Spotlight update went. */
public class UpdateReceiver extends BroadcastReceiver {

    public static final String EXTRA_TAG = "tag";
    public static final String EXTRA_MANUAL = "manual";

    @Override
    public void onReceive(Context context, Intent intent) {
        AppUpdater.onInstallResult(context, intent);
    }
}
