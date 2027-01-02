package com.ab.pocospotlight;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Opened from Health Connect's permission screen: what the sleep data is used for. */
public class HealthAccessActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView t = new TextView(this);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        t.setPadding(pad, pad / 2, pad, pad);
        t.setTextSize(15);
        t.setText(R.string.health_access_text);
        setContentView(t);
    }
}
