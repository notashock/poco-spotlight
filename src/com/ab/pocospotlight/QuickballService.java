package com.ab.pocospotlight;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;

public class QuickballService extends Service {

    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_QUICKBALL_ON = "quickball_enabled";
    private static final String KEY_QB_RIGHT = "quickball_right";
    private static final String KEY_QB_Y = "quickball_y";

    private WindowManager wm;
    private ImageView ballView;
    private WindowManager.LayoutParams lp;

    private int startX;
    private int startY;
    private float touchStartX;
    private float touchStartY;
    private boolean dragged;

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_QUICKBALL_ON, false);
    }

    public static void syncIfEnabled(Context ctx) {
        if (isEnabled(ctx) && Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startService(new Intent(ctx, QuickballService.class));
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean toggle(Context ctx) {
        boolean next = !isEnabled(ctx);
        ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_QUICKBALL_ON, next)
                .apply();
        if (next) {
            if (Settings.canDrawOverlays(ctx)) {
                ctx.startService(new Intent(ctx, QuickballService.class));
            }
        } else {
            ctx.stopService(new Intent(ctx, QuickballService.class));
        }
        return next;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) {
            stopSelf();
            return;
        }

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int sizePx = Math.round(40 * dm.density);
        int padPx = Math.round(10 * dm.density);
        int marginPx = Math.round(6 * dm.density);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        boolean onRight = prefs.getBoolean(KEY_QB_RIGHT, true);
        int savedY = prefs.getInt(KEY_QB_Y, dm.heightPixels / 2);

        ballView = new ImageView(this);
        ballView.setImageResource(R.drawable.ic_search);
        ballView.setBackgroundResource(R.drawable.bg_quickball);
        ballView.setPadding(padPx, padPx, padPx, padPx);
        ballView.setAlpha(0.76f);
        ballView.setElevation(10 * dm.density);

        lp = new WindowManager.LayoutParams(
                sizePx,
                sizePx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = onRight ? (dm.widthPixels - sizePx - marginPx) : marginPx;
        lp.y = savedY;

        ballView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        touchStartX = event.getRawX();
                        touchStartY = event.getRawY();
                        dragged = false;
                        ballView.setAlpha(1.0f);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(event.getRawX() - touchStartX);
                        int dy = Math.round(event.getRawY() - touchStartY);
                        if (Math.abs(dx) > 8 || Math.abs(dy) > 8) {
                            dragged = true;
                        }
                        if (dragged) {
                            lp.x = Math.max(0, Math.min(dm.widthPixels - sizePx, startX + dx));
                            lp.y = Math.max(marginPx * 4, Math.min(dm.heightPixels - sizePx - marginPx * 4, startY + dy));
                            wm.updateViewLayout(ballView, lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        ballView.setAlpha(0.76f);
                        if (dragged) {
                            boolean snapRight = (lp.x + sizePx / 2) >= (dm.widthPixels / 2);
                            lp.x = snapRight ? (dm.widthPixels - sizePx - marginPx) : marginPx;
                            wm.updateViewLayout(ballView, lp);
                            prefs.edit()
                                    .putBoolean(KEY_QB_RIGHT, snapRight)
                                    .putInt(KEY_QB_Y, lp.y)
                                    .apply();
                        } else {
                            Intent launch = new Intent(QuickballService.this, SpotlightActivity.class);
                            launch.setAction("com.ab.pocospotlight.OPEN_SEARCH");
                            launch.putExtra(SpotlightActivity.EXTRA_START_MIC, false);
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                            startActivity(launch);
                        }
                        return true;
                }
                return false;
            }
        });

        try {
            wm.addView(ballView, lp);
        } catch (Exception e) {
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (wm != null && ballView != null) {
            try {
                wm.removeViewImmediate(ballView);
            } catch (Exception ignored) {
            }
            ballView = null;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
