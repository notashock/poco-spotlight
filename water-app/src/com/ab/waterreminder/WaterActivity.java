package com.ab.waterreminder;

import com.ab.pocospotlight.R;
import com.ab.pocospotlight.ui.Look;
import com.ab.pocospotlight.water.WaterPane;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** The whole app: today's progress, the bottle, the reminder and what it has learned. */
public class WaterActivity extends Activity {

    private WaterPane pane;
    private TextView date;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Look look = new Look(this);
        getWindow().setStatusBarColor(look.bg);
        getWindow().setNavigationBarColor(look.bg);
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (!night) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(look.bg);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(look.dp(16), look.dp(28), look.dp(16), look.dp(28));
        scroll.addView(col, new ScrollView.LayoutParams(-1, -2));

        TextView title = look.text(30, look.text, true);
        title.setText(R.string.app_name);
        title.setPadding(look.dp(4), 0, 0, 0);
        col.addView(title);
        date = look.text(15, look.text2, false);
        date.setPadding(look.dp(4), look.dp(2), 0, look.dp(16));
        col.addView(date);
        pane = new WaterPane(this, look);
        col.addView(pane, new LinearLayout.LayoutParams(-1, -2));
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        date.setText(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault())));
        pane.refresh();
    }
}
