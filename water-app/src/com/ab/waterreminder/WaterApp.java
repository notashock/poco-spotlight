package com.ab.waterreminder;

import com.ab.pocospotlight.water.WaterGate;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

public class WaterApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                WaterGate.check();
            }
        }, new IntentFilter(Intent.ACTION_USER_PRESENT)); // for a locked phone there is WaterAlarm
    }
}
