package com.ab.pocospotlight.water;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/** The "Log water" shortcut on the app icon: logs one drink and shows nothing but a message. */
public final class LogWaterActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState == null) Toast.makeText(getApplicationContext(), WaterGate.logDrink(this), Toast.LENGTH_SHORT).show();
        finish();
    }
}
