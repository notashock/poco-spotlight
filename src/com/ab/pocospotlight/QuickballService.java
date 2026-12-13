package com.ab.pocospotlight;

import android.animation.ValueAnimator;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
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
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.List;

public class QuickballService extends Service {

    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_QUICKBALL_ON = "quickball_enabled";
    private static final String KEY_QB_RIGHT = "quickball_right";
    private static final String KEY_QB_Y = "quickball_y";
    private static final String KEY_RECENT_ITEMS = "recent_items";

    private static final long IDLE_COLLAPSE_MS = 2800L;
    private static final long LONG_PRESS_MS = 300L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private DisplayMetrics dm;
    private SharedPreferences prefs;

    private FrameLayout touchContainer;
    private ImageView ballView;
    private GradientDrawable ballBg;
    private WindowManager.LayoutParams lp;

    private FrameLayout radialOverlay;
    private WindowManager.LayoutParams radialLp;
    private final List<ImageView> radialBubbles = new ArrayList<>();
    private final List<GradientDrawable> radialBgs = new ArrayList<>();
    private final List<String> radialIntentUris = new ArrayList<>();
    private final List<float[]> radialTargetOffsets = new ArrayList<>();
    private int hoveredIdx = -1;

    private int containerW;
    private int containerH;
    private int pillW;
    private int pillH;
    private int ballSize;
    private int edgeMargin;
    private int bubbleSize;
    private int arcRadius;

    private boolean isOnRight = true;
    private boolean isExpandedIcon = false;
    private boolean wasExpandedAtDown = false;
    private boolean inRadialMenu = false;
    private boolean isRepositioning = false;
    private boolean moved = false;

    private int startX;
    private int startY;
    private float touchStartX;
    private float touchStartY;

    private final Runnable collapseToPillRunnable = () -> morphToPill(true);
    private final Runnable longPressRunnable = this::enterRepositionMode;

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
        bubbleSize = dp(42);
        arcRadius = dp(60);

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
                    wasExpandedAtDown = isExpandedIcon;
                    moved = false;
                    inRadialMenu = false;
                    isRepositioning = false;
                    hoveredIdx = -1;
                    handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float rawX = event.getRawX();
                    float rawY = event.getRawY();
                    if (isRepositioning) {
                        int dx = Math.round(rawX - touchStartX);
                        int dy = Math.round(rawY - touchStartY);
                        lp.x = Math.max(0, Math.min(dm.widthPixels - containerW, startX + dx));
                        lp.y = Math.max(dp(24), Math.min(dm.heightPixels - containerH - dp(24), startY + dy));
                        wm.updateViewLayout(touchContainer, lp);
                        return true;
                    }
                    if (inRadialMenu) {
                        updateRadialHover(rawX, rawY);
                        return true;
                    }
                    float dist = (float) Math.hypot(rawX - touchStartX, rawY - touchStartY);
                    if (dist > dp(8)) {
                        moved = true;
                        handler.removeCallbacks(longPressRunnable);
                        morphToIcon();
                        openRadialArc();
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressRunnable);
                    if (isRepositioning) {
                        isRepositioning = false;
                        ballView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(140).start();
                        isOnRight = (lp.x + containerW / 2) >= (dm.widthPixels / 2);
                        lp.x = isOnRight ? (dm.widthPixels - containerW) : 0;
                        wm.updateViewLayout(touchContainer, lp);
                        updateBallGravity();
                        prefs.edit()
                                .putBoolean(KEY_QB_RIGHT, isOnRight)
                                .putInt(KEY_QB_Y, lp.y)
                                .apply();
                        scheduleCollapse();
                        return true;
                    }
                    if (inRadialMenu) {
                        int chosen = hoveredIdx;
                        String chosenUri = (chosen >= 0 && chosen < radialIntentUris.size())
                                ? radialIntentUris.get(chosen) : null;
                        closeRadialArc(() -> {
                            if (chosenUri != null) {
                                launchRecentUri(chosenUri);
                            }
                        });
                        scheduleCollapse();
                        return true;
                    }
                    if (!moved && event.getAction() == MotionEvent.ACTION_UP) {
                        if (!wasExpandedAtDown) {
                            // Single tap on Pill -> expand Quickball icon
                            morphToIcon();
                            scheduleCollapse();
                        } else {
                            // Single tap on Quickball -> open Spotlight Search
                            Intent launch = new Intent(QuickballService.this, SpotlightActivity.class);
                            launch.setAction("com.ab.pocospotlight.OPEN_SEARCH");
                            launch.putExtra(SpotlightActivity.EXTRA_START_MIC, false);
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                            startActivity(launch);
                            morphToPill(true);
                        }
                    } else {
                        scheduleCollapse();
                    }
                    return true;
            }
            return false;
        });
    }

    private void enterRepositionMode() {
        if (moved || inRadialMenu) return;
        isRepositioning = true;
        morphToIcon();
        touchContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        ballView.animate().scaleX(1.16f).scaleY(1.16f).setDuration(140).start();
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

    private void openRadialArc() {
        List<String[]> recents = loadTop3Recents();
        if (recents.isEmpty()) return;

        removeRadialOverlayImmediate();
        inRadialMenu = true;
        radialBubbles.clear();
        radialBgs.clear();
        radialIntentUris.clear();
        radialTargetOffsets.clear();

        int overlaySize = arcRadius * 2 + bubbleSize + dp(24);
        int ballCenterX = isOnRight
                ? (lp.x + containerW - edgeMargin - ballSize / 2)
                : (lp.x + edgeMargin + ballSize / 2);
        int ballCenterY = lp.y + containerH / 2;

        radialLp = new WindowManager.LayoutParams(
                overlaySize,
                overlaySize,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        radialLp.gravity = Gravity.TOP | Gravity.START;
        radialLp.x = ballCenterX - overlaySize / 2;
        radialLp.y = ballCenterY - overlaySize / 2;

        radialOverlay = new FrameLayout(this);

        // Arrange 3 items in a smooth arc around the Quickball pointing inward from the screen edge
        double[] anglesDeg = (recents.size() == 1)
                ? new double[]{0}
                : (recents.size() == 2)
                ? new double[]{-36, 36}
                : new double[]{-58, 0, 58};

        PackageManager pm = getPackageManager();
        int pad = dp(9);
        int center = overlaySize / 2 - bubbleSize / 2;

        for (int i = 0; i < recents.size(); i++) {
            String pkg = recents.get(i)[1];
            String uri = recents.get(i)[2];
            radialIntentUris.add(uri);

            double rad = Math.toRadians(anglesDeg[i]);
            float dx = (float) (Math.cos(rad) * arcRadius) * (isOnRight ? -1f : 1f);
            float dy = (float) (Math.sin(rad) * arcRadius);
            radialTargetOffsets.add(new float[]{dx, dy});

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0xEB1E1916);
            bg.setStroke(dp(1), 0x55E8DDD3);
            radialBgs.add(bg);

            ImageView bubble = new ImageView(this);
            bubble.setBackground(bg);
            bubble.setPadding(pad, pad, pad, pad);
            bubble.setElevation(dp(10));
            Drawable icon = null;
            if (!pkg.isEmpty()) {
                try {
                    icon = pm.getApplicationIcon(pkg);
                } catch (Exception ignored) {
                }
            }
            bubble.setImageDrawable(icon != null ? icon : getDrawable(R.drawable.ic_search));

            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(bubbleSize, bubbleSize);
            bLp.gravity = Gravity.TOP | Gravity.START;
            bLp.leftMargin = center;
            bLp.topMargin = center;
            radialOverlay.addView(bubble, bLp);
            radialBubbles.add(bubble);

            // Start right inside the Quickball icon and spring out along the arc
            bubble.setAlpha(0f);
            bubble.setScaleX(0.25f);
            bubble.setScaleY(0.25f);
            bubble.setTranslationX(0f);
            bubble.setTranslationY(0f);
            bubble.animate()
                    .translationX(dx)
                    .translationY(dy)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setStartDelay(i * 25L)
                    .setDuration(220)
                    .setInterpolator(new OvershootInterpolator(1.2f))
                    .start();
        }

        try {
            wm.addView(radialOverlay, radialLp);
        } catch (Exception ignored) {
            inRadialMenu = false;
        }
    }

    private void updateRadialHover(float rawX, float rawY) {
        if (radialOverlay == null || radialBubbles.isEmpty()) return;
        int newHover = -1;
        float bestDist = dp(42);
        int[] loc = new int[2];
        for (int i = 0; i < radialBubbles.size(); i++) {
            ImageView b = radialBubbles.get(i);
            b.getLocationOnScreen(loc);
            float cx = loc[0] + b.getWidth() / 2f;
            float cy = loc[1] + b.getHeight() / 2f;
            float d = (float) Math.hypot(rawX - cx, rawY - cy);
            if (d < bestDist) {
                bestDist = d;
                newHover = i;
            }
        }
        if (newHover != hoveredIdx) {
            hoveredIdx = newHover;
            for (int i = 0; i < radialBubbles.size(); i++) {
                ImageView b = radialBubbles.get(i);
                GradientDrawable bg = radialBgs.get(i);
                boolean active = (i == hoveredIdx);
                bg.setStroke(dp(active ? 2 : 1), active ? 0xFFE5A96D : 0x55E8DDD3);
                bg.setColor(active ? 0xFF2B221D : 0xEB1E1916);
                b.animate()
                        .scaleX(active ? 1.22f : 1.0f)
                        .scaleY(active ? 1.22f : 1.0f)
                        .setDuration(110)
                        .start();
            }
            if (hoveredIdx >= 0 && radialOverlay != null) {
                radialOverlay.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private void closeRadialArc(Runnable onClosed) {
        inRadialMenu = false;
        if (radialOverlay == null || radialBubbles.isEmpty()) {
            removeRadialOverlayImmediate();
            if (onClosed != null) onClosed.run();
            return;
        }
        int lastIdx = radialBubbles.size() - 1;
        for (int i = 0; i < radialBubbles.size(); i++) {
            ImageView b = radialBubbles.get(i);
            final boolean isLast = (i == lastIdx);
            b.animate()
                    .translationX(0f)
                    .translationY(0f)
                    .scaleX(0.2f)
                    .scaleY(0.2f)
                    .alpha(0f)
                    .setDuration(150)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(isLast ? () -> {
                        removeRadialOverlayImmediate();
                        if (onClosed != null) onClosed.run();
                    } : null)
                    .start();
        }
    }

    private void removeRadialOverlayImmediate() {
        inRadialMenu = false;
        if (radialOverlay != null && wm != null) {
            try {
                wm.removeViewImmediate(radialOverlay);
            } catch (Exception ignored) {
            }
            radialOverlay = null;
        }
        radialBubbles.clear();
        radialBgs.clear();
        radialTargetOffsets.clear();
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
        removeRadialOverlayImmediate();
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
