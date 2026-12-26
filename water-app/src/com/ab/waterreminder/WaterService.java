package com.ab.waterreminder;

import com.ab.pocospotlight.water.WaterGate;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/** Lets the block stay on top of every app, and keeps the process there for the next unlock. */
public class WaterService extends AccessibilityService {

    @Override
    protected void onServiceConnected() {
        WaterGate.attach(this, new Intent(this, WaterActivity.class));
    }

    @Override
    public boolean onUnbind(Intent intent) {
        WaterGate.detach();
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        WaterGate.onWindow(event.getPackageName());
    }

    @Override
    public void onInterrupt() {}
}
