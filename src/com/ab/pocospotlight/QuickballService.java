package com.ab.pocospotlight;

import android.animation.ValueAnimator;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class QuickballService extends Service {

    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_QUICKBALL_ON = "quickball_enabled";
    private static final String KEY_QB_RIGHT = "quickball_right";
    private static final String KEY_QB_Y = "quickball_y";
    private static final String KEY_RECENT_ITEMS = "recent_items";

    private static final long IDLE_COLLAPSE_MS = 2200L;
    private static final long LONG_PRESS_MS = 280L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private DisplayMetrics dm;
    private SharedPreferences prefs;

    private FrameLayout touchContainer;
    private ImageView ballView;
    private GradientDrawable ballBg;
    private WindowManager.LayoutParams lp;

    private LinearLayout recentMenuView;
    private WindowManager.LayoutParams menuLp;
    private final List<View> menuItemViews = new ArrayList<>();
    private final List<String> menuIntentUris = new ArrayList<>();
    private int hoveredMenuIdx = -1;

    private int containerW;
    private int containerH;
    private int pillW;
    private int pillH;
    private int ballSize;
    private int edgeMargin;

    private boolean isOnRight = true;
    private boolean isExpandedIcon = false;
    private boolean inQuickMenu = false;
    private boolean dragged = false;

    private int startX;
    private int startY;
    private float touchStartX;
    private float touchStartY;

    private final Runnable collapseToPillRunnable = () -> morphToPill(true);
    private final Runnable longPressRunnable = this::enterQuickSwitchMenu;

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

        dm = getResources().getDisplayMetrics();
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        pillW = dp(10);
        pillH = dp(44);
        ballSize = dp(40);
        edgeMargin = dp(4);
        containerW = dp(46);
        containerH = dp(50);

        isOnRight = prefs.getBoolean(KEY_QB_RIGHT, true);
        int savedY = prefs.getInt(KEY_QB_Y, dm.heightPixels / 2);

        touchContainer = new FrameLayout(this);
        ballBg = new GradientDrawable();
        ballBg.setColor(0xD91E1916);
        ballBg.setStroke(dp(1), 0x66E8DDD3);
        ballBg.setCornerRadius(dp(20));

        ballView = new ImageView(this);
        ballView.setImageResource(R.drawable.ic_search);
        ballView.setBackground(ballBg);
        int pad = dp(10);
        ballView.setPadding(pad, pad, pad, pad);
        ballView.setElevation(dp(8));

        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(pillW, pillH);
        bLp.gravity = Gravity.CENTER_VERTICAL | (isOnRight ? Gravity.END : Gravity.START);
        touchContainer.addView(ballView, bLp);

        lp = new WindowManager.LayoutParams(
                containerW,
                containerH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = isOnRight ? (dm.widthPixels - containerW) : 0;
        lp.y = savedY;

        setupTouchBehavior();

        try {
            wm.addView(touchContainer, lp);
            applyPillVisualsImmediate();
        } catch (Exception e) {
            stopSelf();
        }
    }

    private void setupTouchBehavior() {
        touchContainer.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    handler.removeCallbacks(collapseToPillRunnable);
                    handler.removeCallbacks(longPressRunnable);
                    startX = lp.x;
                    startY = lp.y;
                    touchStartX = event.getRawX();
                    touchStartY = event.getRawY();
                    dragged = false;
                    inQuickMenu = false;
                    hoveredMenuIdx = -1;
                    morphToIcon();
                    handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float rawX = event.getRawX();
                    float rawY = event.getRawY();
                    if (inQuickMenu) {
                        updateQuickMenuHover(rawX, rawY);
                        return true;
                    }
                    int dx = Math.round(rawX - touchStartX);
                    int dy = Math.round(rawY - touchStartY);
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                        dragged = true;
                        handler.removeCallbacks(longPressRunnable);
                    }
                    if (dragged) {
                        lp.x = Math.max(0, Math.min(dm.widthPixels - containerW, startX + dx));
                        lp.y = Math.max(dp(24), Math.min(dm.heightPixels - containerH - dp(24), startY + dy));
                        wm.updateViewLayout(touchContainer, lp);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressRunnable);
                    if (inQuickMenu) {
                        int chosen = hoveredMenuIdx;
                        dismissQuickMenu();
                        if (chosen >= 0 && chosen < menuIntentUris.size()) {
                            launchRecentUri(menuIntentUris.get(chosen));
                        }
                        scheduleCollapse();
                        return true;
                    }
                    if (dragged) {
                        isOnRight = (lp.x + containerW / 2) >= (dm.widthPixels / 2);
                        lp.x = isOnRight ? (dm.widthPixels - containerW) : 0;
                        wm.updateViewLayout(touchContainer, lp);
                        updateBallGravity();
                        prefs.edit()
                                .putBoolean(KEY_QB_RIGHT, isOnRight)
                                .putInt(KEY_QB_Y, lp.y)
                                .apply();
                        scheduleCollapse();
                    } else if (event.getAction() == MotionEvent.ACTION_UP) {
                        Intent launch = new Intent(QuickballService.this, SpotlightActivity.class);
                        launch.setAction("com.ab.pocospotlight.OPEN_SEARCH");
                        launch.putExtra(SpotlightActivity.EXTRA_START_MIC, false);
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        startActivity(launch);
                        scheduleCollapse();
                    }
                    return true;
            }
            return false;
        });
    }

    private void applyPillVisualsImmediate() {
        isExpandedIcon = false;
        ballView.setImageAlpha(0);
        ballView.setAlpha(0.48f);
        FrameLayout.LayoutParams fLp = (FrameLayout.LayoutParams) ballView.getLayoutParams();
        fLp.width = pillW;
        fLp.height = pillH;
        fLp.gravity = Gravity.CENTER_VERTICAL | (isOnRight ? Gravity.END : Gravity.START);
        fLp.setMargins(0, 0, 0, 0);
        ballView.setLayoutParams(fLp);
        ballBg.setCornerRadius(dp(6));
    }

    private void updateBallGravity() {
        FrameLayout.LayoutParams fLp = (FrameLayout.LayoutParams) ballView.getLayoutParams();
        fLp.gravity = Gravity.CENTER_VERTICAL | (isOnRight ? Gravity.END : Gravity.START);
        ballView.setLayoutParams(fLp);
    }

    private void morphToIcon() {
        if (isExpandedIcon) {
            ballView.setAlpha(1.0f);
            return;
        }
        isExpandedIcon = true;
        ballView.animate().alpha(1.0f).setDuration(150).start();
        animateBallBounds(pillW, pillH, ballSize, ballSize, 255, dp(20), true);
    }

    private void morphToPill(boolean animate) {
        if (!isExpandedIcon) return;
        isExpandedIcon = false;
        if (!animate) {
            applyPillVisualsImmediate();
            return;
        }
        ballView.animate().alpha(0.48f).setDuration(180).start();
        animateBallBounds(ballSize, ballSize, pillW, pillH, 0, dp(6), false);
    }

    private void animateBallBounds(int fromW, int fromH, int toW, int toH,
                                   int toIconAlpha, int toRadius, boolean overshoot) {
        final int fromAlpha = ballView.getImageAlpha();
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(overshoot ? 200 : 180);
        anim.setInterpolator(overshoot ? new OvershootInterpolator(1.1f) : new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            FrameLayout.LayoutParams fLp = (FrameLayout.LayoutParams) ballView.getLayoutParams();
            fLp.width = Math.round(fromW + (toW - fromW) * f);
            fLp.height = Math.round(fromH + (toH - fromH) * f);
            int margin = overshoot ? Math.round(edgeMargin * f) : Math.round(edgeMargin * (1f - f));
            fLp.setMargins(isOnRight ? 0 : margin, 0, isOnRight ? margin : 0, 0);
            ballView.setLayoutParams(fLp);
            ballView.setImageAlpha(Math.max(0, Math.min(255, Math.round(fromAlpha + (toIconAlpha - fromAlpha) * f))));
            ballBg.setCornerRadius(toRadius);
        });
        anim.start();
    }

    private void scheduleCollapse() {
        handler.removeCallbacks(collapseToPillRunnable);
        handler.postDelayed(collapseToPillRunnable, IDLE_COLLAPSE_MS);
    }

    private void enterQuickSwitchMenu() {
        List<String[]> recents = loadTop3Recents();
        if (recents.isEmpty()) return;

        inQuickMenu = true;
        touchContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);

        dismissQuickMenu();
        menuItemViews.clear();
        menuIntentUris.clear();

        recentMenuView = new LinearLayout(this);
        recentMenuView.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setColor(0xEB1E1916);
        menuBg.setStroke(dp(1), 0x44E8DDD3);
        menuBg.setCornerRadius(dp(18));
        recentMenuView.setBackground(menuBg);
        recentMenuView.setPadding(dp(8), dp(8), dp(8), dp(8));
        recentMenuView.setElevation(dp(12));

        PackageManager pm = getPackageManager();
        for (int i = 0; i < recents.size(); i++) {
            String title = recents.get(i)[0];
            String pkg = recents.get(i)[1];
            String uri = recents.get(i)[2];
            menuIntentUris.add(uri);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(7), dp(10), dp(7));
            GradientDrawable rowBg = new GradientDrawable();
            rowBg.setColor(Color.TRANSPARENT);
            rowBg.setCornerRadius(dp(12));
            row.setBackground(rowBg);

            ImageView iv = new ImageView(this);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(24), dp(24));
            Drawable icon = null;
            if (!pkg.isEmpty()) {
                try {
                    icon = pm.getApplicationIcon(pkg);
                } catch (Exception ignored) {
                }
            }
            iv.setImageDrawable(icon != null ? icon : getDrawable(R.drawable.ic_search));
            row.addView(iv, ivLp);

            TextView tv = new TextView(this);
            tv.setText(title);
            tv.setTextColor(0xFFF5EDE4);
            tv.setTextSize(12);
            tv.setSingleLine(true);
            tv.setMaxWidth(dp(120));
            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tvLp.setMarginStart(dp(8));
            row.addView(tv, tvLp);

            recentMenuView.addView(row);
            menuItemViews.add(row);
        }

        recentMenuView.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST)
        );
        int menuW = recentMenuView.getMeasuredWidth();
        int menuH = recentMenuView.getMeasuredHeight();

        menuLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        menuLp.gravity = Gravity.TOP | Gravity.START;
        menuLp.x = isOnRight
                ? Math.max(dp(10), lp.x - menuW - dp(8))
                : Math.min(dm.widthPixels - menuW - dp(10), lp.x + containerW + dp(8));
        menuLp.y = Math.max(dp(28), Math.min(dm.heightPixels - menuH - dp(28),
                lp.y + containerH / 2 - menuH / 2));

        try {
            wm.addView(recentMenuView, menuLp);
            recentMenuView.setAlpha(0f);
            recentMenuView.setScaleX(0.88f);
            recentMenuView.setScaleY(0.88f);
            recentMenuView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).start();
        } catch (Exception ignored) {
            inQuickMenu = false;
        }
    }

    private void updateQuickMenuHover(float rawX, float rawY) {
        if (recentMenuView == null) return;
        int newHover = -1;
        int[] loc = new int[2];
        for (int i = 0; i < menuItemViews.size(); i++) {
            View row = menuItemViews.get(i);
            row.getLocationOnScreen(loc);
            if (rawX >= loc[0] - dp(12) && rawX <= loc[0] + row.getWidth() + dp(12)
                    && rawY >= loc[1] && rawY <= loc[1] + row.getHeight()) {
                newHover = i;
                break;
            }
        }
        if (newHover != hoveredMenuIdx) {
            hoveredMenuIdx = newHover;
            for (int i = 0; i < menuItemViews.size(); i++) {
                View row = menuItemViews.get(i);
                GradientDrawable bg = (GradientDrawable) row.getBackground();
                boolean active = (i == hoveredMenuIdx);
                bg.setColor(active ? 0x44E5A96D : Color.TRANSPARENT);
                row.setScaleX(active ? 1.04f : 1.0f);
                row.setScaleY(active ? 1.04f : 1.0f);
            }
            if (hoveredMenuIdx >= 0) {
                recentMenuView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private void dismissQuickMenu() {
        inQuickMenu = false;
        if (recentMenuView != null && wm != null) {
            try {
                wm.removeViewImmediate(recentMenuView);
            } catch (Exception ignored) {
            }
            recentMenuView = null;
        }
        menuItemViews.clear();
    }

    private List<String[]> loadTop3Recents() {
        List<String[]> out = new ArrayList<>();
        String raw = prefs.getString(KEY_RECENT_ITEMS, "");
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            String[] parts = line.split("\t", -1);
            if (parts.length >= 7 && !parts[6].isEmpty()) {
                out.add(new String[]{parts[0], parts[3], parts[6]});
                if (out.size() >= 3) break;
            }
        }
        return out;
    }

    private void launchRecentUri(String intentUri) {
        try {
            Intent i = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * dm.density);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(collapseToPillRunnable);
        handler.removeCallbacks(longPressRunnable);
        dismissQuickMenu();
        if (wm != null && touchContainer != null) {
            try {
                wm.removeViewImmediate(touchContainer);
            } catch (Exception ignored) {
            }
            touchContainer = null;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
