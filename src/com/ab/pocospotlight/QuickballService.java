package com.ab.pocospotlight;

import com.ab.pocospotlight.index.SearchIndex;
import com.ab.pocospotlight.usage.SwitchPredictor;
import com.ab.pocospotlight.usage.SwitchSuggestions;
import com.ab.pocospotlight.search.*;
import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.ui.IconCache;
import com.ab.pocospotlight.ui.Look;

import android.app.KeyguardManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.SystemClock;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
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
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class QuickballService extends Service {

    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_QUICKBALL_ON = "quickball_enabled";
    private static final String KEY_QB_RIGHT = "quickball_right";
    private static final String KEY_QB_Y = "quickball_y";
    private static final String KEY_QB_Y_FRAC = "quickball_y_frac";

    private static final long IDLE_COLLAPSE_MS = 2800L;
    private static final long LONG_PRESS_MS = 300L;
    private static final long RELEASE_SETTLE_MS = 90L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private DisplayMetrics dm;
    private SharedPreferences prefs;

    private FrameLayout touchContainer;
    private ImageView arcView;
    private ImageView ballView;
    private GradientDrawable ballBg;
    private WindowManager.LayoutParams lp;

    private FrameLayout radialOverlay;
    private WindowManager.LayoutParams radialLp;
    private final List<ImageView> radialBubbles = new ArrayList<>();
    private final List<GradientDrawable> radialBgs = new ArrayList<>();
    private final List<String> radialIntentUris = new ArrayList<>();
    private final List<String> radialTitles = new ArrayList<>();
    private final List<String> radialBadges = new ArrayList<>();
    private final List<Double> radialAngles = new ArrayList<>();
    private TextView hoverLabelView;
    private int hoveredIdx = -1;
    private int prevHoveredIdx = -1;
    private long hoverChangedAt;

    private int containerW;
    private int containerH;
    private int arcW;
    private int arcH;
    private int ballSize;
    private int edgeMargin;
    private int bubbleSize;
    private int arcRadius;

    private boolean isOnRight = true;
    private boolean isExpandedIcon = false;
    private boolean inRadialMenu = false;
    private boolean isRepositioning = false;
    private boolean moved = false;

    private int startX;
    private int startY;
    private float touchStartX;
    private float touchStartY;

    private final Runnable collapseToArcRunnable = () -> morphToArc(true);
    private final Runnable longPressRunnable = this::enterRepositionMode;

    private static View sPortraitLockView;
    private static WindowManager sPortraitLockWm;

    @SuppressWarnings("deprecation")
    public static boolean isLandscape(Context ctx) {
        if (ctx.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
            return true;
        }
        try {
            WindowManager w = (WindowManager) ctx.getSystemService(WINDOW_SERVICE);
            if (w != null) {
                DisplayMetrics metrics = new DisplayMetrics();
                w.getDefaultDisplay().getRealMetrics(metrics);
                return metrics.widthPixels > metrics.heightPixels;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static void acquirePortraitLock(Context ctx) {
        if (ctx == null || sPortraitLockView != null) return;
        if (!Settings.canDrawOverlays(ctx) && !SpotlightAccessibilityService.isEnabled()) return;
        try {
            Context appCtx = ctx.getApplicationContext();
            WindowManager w = (WindowManager) appCtx.getSystemService(WINDOW_SERVICE);
            if (w == null) return;
            View v = new View(appCtx);
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    1,
                    1,
                    SpotlightAccessibilityService.getOverlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            p.gravity = Gravity.TOP | Gravity.START;
            p.x = 0;
            p.y = 0;
            p.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
            w.addView(v, p);
            sPortraitLockView = v;
            sPortraitLockWm = w;
        } catch (Exception ignored) {
            sPortraitLockView = null;
            sPortraitLockWm = null;
        }
    }

    public static void releasePortraitLock() {
        if (sPortraitLockView != null && sPortraitLockWm != null) {
            try {
                sPortraitLockWm.removeViewImmediate(sPortraitLockView);
            } catch (Exception ignored) {
            }
        }
        sPortraitLockView = null;
        sPortraitLockWm = null;
    }

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_QUICKBALL_ON, false);
    }

    public static void syncIfEnabled(Context ctx) {
        if (isEnabled(ctx) && (Settings.canDrawOverlays(ctx) || SpotlightAccessibilityService.isEnabled())) {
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
        SpotlightAccessibilityService.setQuickballTracking(next);
        if (next) {
            if (Settings.canDrawOverlays(ctx) || SpotlightAccessibilityService.isEnabled()) {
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
        boolean hasAccessOverlay = SpotlightAccessibilityService.isEnabled();
        if (!hasAccessOverlay && !Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        Context overlayCtx = SpotlightAccessibilityService.getOverlayContext(this);
        wm = (WindowManager) overlayCtx.getSystemService(WINDOW_SERVICE);
        if (wm == null) {
            stopSelf();
            return;
        }

        refreshRealMetrics();
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        // Match MIUI Quickball proportions from screen recording
        arcW = dp(24);
        arcH = dp(50);
        ballSize = dp(42);
        edgeMargin = dp(16);
        containerW = dp(64);
        containerH = dp(56);
        bubbleSize = dp(40);
        arcRadius = dp(68);

        isOnRight = prefs.getBoolean(KEY_QB_RIGHT, true);
        float yFrac = prefs.getFloat(KEY_QB_Y_FRAC, -1f);
        int savedY = (yFrac >= 0f && yFrac <= 1f)
                ? Math.round(yFrac * dm.heightPixels)
                : prefs.getInt(KEY_QB_Y, dm.heightPixels / 3);
        savedY = clampY(savedY);

        touchContainer = new FrameLayout(this);

        // 1. MIUI-style slim curved edge crescent arc
        arcView = new ImageView(this);
        arcView.setImageResource(isOnRight ? R.drawable.ic_qb_arc_right : R.drawable.ic_qb_arc_left);
        FrameLayout.LayoutParams arcLp = new FrameLayout.LayoutParams(arcW, arcH);
        arcLp.gravity = Gravity.CENTER_VERTICAL | (isOnRight ? Gravity.END : Gravity.START);
        touchContainer.addView(arcView, arcLp);

        // 2. Expanded frosted espresso Quickball ring + search icon
        ballBg = new GradientDrawable();
        ballBg.setShape(GradientDrawable.OVAL);
        colorBall();

        ballView = new ImageView(this);
        ballView.setImageResource(R.drawable.ic_qb_circle);
        ballView.setBackground(ballBg);
        int pad = dp(10);
        ballView.setPadding(pad, pad, pad, pad);
        ballView.setElevation(dp(8));
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(ballSize, ballSize);
        bLp.gravity = Gravity.CENTER_VERTICAL | (isOnRight ? Gravity.END : Gravity.START);
        bLp.setMargins(isOnRight ? 0 : edgeMargin, 0, isOnRight ? edgeMargin : 0, 0);
        touchContainer.addView(ballView, bLp);

        lp = new WindowManager.LayoutParams(
                arcW, // collapsed: only the visible arc takes touches (see setWindowWidth)
                containerH,
                SpotlightAccessibilityService.getOverlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                PixelFormat.TRANSLUCENT
        );
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        lp.gravity = Gravity.TOP | (isOnRight ? Gravity.END : Gravity.START);
        lp.x = 0;
        lp.y = savedY;
        disableMoveAnimation(lp);

        setupTouchBehavior();

        try {
            wm.addView(touchContainer, lp);
            applyArcVisualsImmediate();
        } catch (Exception e) {
            stopSelf();
        }
    }

    private void setupTouchBehavior() {
        touchContainer.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    handler.removeCallbacks(collapseToArcRunnable);
                    handler.removeCallbacks(longPressRunnable);
                    startX = isOnRight ? (dm.widthPixels - containerW) : 0;
                    startY = lp.y;
                    touchStartX = event.getRawX();
                    touchStartY = event.getRawY();
                    moved = false;
                    inRadialMenu = false;
                    isRepositioning = false;
                    hoveredIdx = -1;
                    prevHoveredIdx = -1;
                    hoverChangedAt = 0;
                    handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                    // A tap, a swipe and a hold all start by opening the ball. Doing it now answers the finger at
                    // once, and resizing the window is over before the tap has search to open.
                    morphToBall();
                    if (IconCache.SEARCH.isEmpty()) { // first open since the app started: use the time until the tap ends
                        SearchIndex.IO.execute(() -> SpotlightActivity.warmIcons(getApplicationContext()));
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float rawX = event.getRawX();
                    float rawY = event.getRawY();
                    if (isRepositioning) {
                        int dx = Math.round(rawX - touchStartX);
                        int dy = Math.round(rawY - touchStartY);
                        lp.gravity = Gravity.TOP | Gravity.START;
                        lp.x = Math.max(0, Math.min(dm.widthPixels - containerW, startX + dx));
                        lp.y = clampY(startY + dy);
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
                        morphToBall();
                        openRadialArc();
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressRunnable);
                    if (isRepositioning) {
                        isRepositioning = false;
                        ballView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(140).start();
                        isOnRight = event.getRawX() >= (dm.widthPixels / 2f);
                        lp.gravity = Gravity.TOP | (isOnRight ? Gravity.END : Gravity.START);
                        lp.x = 0;
                        wm.updateViewLayout(touchContainer, lp);
                        updateSideAlignment();
                        prefs.edit()
                                .putBoolean(KEY_QB_RIGHT, isOnRight)
                                .putInt(KEY_QB_Y, lp.y)
                                .putFloat(KEY_QB_Y_FRAC, lp.y / (float) Math.max(1, dm.heightPixels))
                                .apply();
                        scheduleCollapse();
                        return true;
                    }
                    if (inRadialMenu) {
                        // A lifting finger slides a little: a bubble-to-other change just before release is that slide.
                        boolean slid = prevHoveredIdx >= 0 && SystemClock.uptimeMillis() - hoverChangedAt < RELEASE_SETTLE_MS;
                        int chosen = slid ? prevHoveredIdx : hoveredIdx;
                        // A cancel (system took the touch) never launches.
                        if (event.getAction() == MotionEvent.ACTION_CANCEL) chosen = -1;
                        String chosenUri = (chosen >= 0 && chosen < radialIntentUris.size())
                                ? radialIntentUris.get(chosen) : null;
                        // Launch first, close the arc alongside: no waiting on the close animation.
                        if (chosenUri != null) {
                            launchRecentUri(chosenUri, radialBubbles.get(chosen));
                        }
                        closeRadialArc(null);
                        // One closing motion: the ball folds into the edge arc with the bubbles,
                        // instead of springing back to a circle and collapsing again 2.8 s later.
                        handler.removeCallbacks(collapseToArcRunnable);
                        ballView.animate().cancel();
                        ballView.setRotation(0f);
                        morphToArc(true);
                        return true;
                    }
                    if (!moved && event.getAction() == MotionEvent.ACTION_UP) {
                        launchSearchPortraitFirst(event.getEventTime());
                    } else if (!moved) {
                        morphToArc(true); // the system took the touch, as for a back swipe
                    } else {
                        scheduleCollapse();
                    }
                    return true;
            }
            return false;
        });
    }

    private void launchSearchPortraitFirst(long tappedAt) {
        if (!isLandscape(this)) { // nothing to rotate, so no lock window to add either
            startSpotlightNow(tappedAt);
            return;
        }
        acquirePortraitLock(this);
        final long deadline = System.currentTimeMillis() + 550L;
        Runnable waitForPortrait = new Runnable() {
            @Override
            public void run() {
                if (!isLandscape(QuickballService.this) || System.currentTimeMillis() >= deadline) {
                    handler.postDelayed(() -> startSpotlightNow(tappedAt), 60L);
                } else {
                    handler.postDelayed(this, 30L);
                }
            }
        };
        handler.postDelayed(waitForPortrait, 30L);
    }

    private void startSpotlightNow(long tappedAt) {
        Intent launch = new Intent(QuickballService.this, SpotlightActivity.class);
        launch.setAction("com.ab.pocospotlight.OPEN_SEARCH");
        launch.putExtra(SpotlightActivity.EXTRA_START_MIC, false);
        launch.putExtra(SpotlightActivity.EXTRA_DEFER_KEYBOARD, true);
        launch.putExtra(SpotlightActivity.EXTRA_TAPPED_AT, tappedAt);
        // Ball centre on screen, so search can grow out of it: where the open ball rests, as it may still be
        // moving there. Skipped in landscape: the activity opens in portrait, where this would be elsewhere.
        if (!isLandscape(this)) {
            launch.putExtra(SpotlightActivity.EXTRA_ORIGIN_X, (float) ballCenterX());
            launch.putExtra(SpotlightActivity.EXTRA_ORIGIN_Y, lp.y + containerH / 2f);
        }
        // Search animates itself; a system animation on top would only delay and blur it.
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(launch);
        handler.postDelayed(() -> morphToArc(true), 260L);
    }

    private int ballCenterX() {
        return isOnRight ? dm.widthPixels - edgeMargin - ballSize / 2 : edgeMargin + ballSize / 2;
    }

    private void enterRepositionMode() {
        if (moved || inRadialMenu) return;
        isRepositioning = true;
        morphToBall();
        touchContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        ballView.animate().scaleX(1.18f).scaleY(1.18f).setDuration(150).start();
    }

    // Resizing the window moves its left edge, and the system animates that move: the arc jumped
    // left and slid back after every collapse. PRIVATE_FLAG_NO_MOVE_ANIMATION (hidden) turns that off.
    private static void disableMoveAnimation(WindowManager.LayoutParams p) {
        try {
            java.lang.reflect.Field f = WindowManager.LayoutParams.class.getField("privateFlags");
            f.setInt(p, f.getInt(p) | 0x00000040);
        } catch (Throwable t) {
            DebugLog.e("quickball", "no-move-animation flag unavailable", t);
        }
    }

    // Collapsed, the window is only as wide as the visible arc: the empty rest must not take taps meant for the app below.
    private void setWindowWidth(int w) {
        if (lp == null || lp.width == w) return;
        lp.width = w;
        if (touchContainer != null && touchContainer.isAttachedToWindow()) {
            try {
                wm.updateViewLayout(touchContainer, lp);
            } catch (Exception ignored) {
            }
        }
    }

    private void applyArcVisualsImmediate() {
        isExpandedIcon = false;
        setWindowWidth(arcW);
        arcView.setAlpha(0.82f);
        arcView.setScaleX(1f);
        arcView.setScaleY(1f);
        arcView.setTranslationX(0f);
        ballView.setAlpha(0f);
        ballView.setScaleX(0.35f);
        ballView.setScaleY(0.35f);
        ballView.setTranslationX(isOnRight ? dp(16) : -dp(16));
    }

    private void updateSideAlignment() {
        arcView.setImageResource(isOnRight ? R.drawable.ic_qb_arc_right : R.drawable.ic_qb_arc_left);
        FrameLayout.LayoutParams arcLp = (FrameLayout.LayoutParams) arcView.getLayoutParams();
        arcLp.gravity = Gravity.CENTER_VERTICAL | (isOnRight ? Gravity.END : Gravity.START);
        arcView.setLayoutParams(arcLp);

        FrameLayout.LayoutParams bLp = (FrameLayout.LayoutParams) ballView.getLayoutParams();
        bLp.gravity = Gravity.CENTER_VERTICAL | (isOnRight ? Gravity.END : Gravity.START);
        bLp.setMargins(isOnRight ? 0 : edgeMargin, 0, isOnRight ? edgeMargin : 0, 0);
        ballView.setLayoutParams(bLp);
    }

    private void morphToBall() {
        if (isExpandedIcon) return;
        isExpandedIcon = true;
        setWindowWidth(containerW);
        arcView.animate()
                .alpha(0f)
                .scaleX(0.6f)
                .scaleY(0.6f)
                .translationX(isOnRight ? -dp(10) : dp(10))
                .setDuration(140)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        ballView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .setDuration(220)
                .setInterpolator(new OvershootInterpolator(1.25f))
                .start();
    }

    private void morphToArc(boolean animate) {
        if (!isExpandedIcon) return;
        isExpandedIcon = false;
        if (!animate) {
            applyArcVisualsImmediate();
            return;
        }
        ballView.animate()
                .alpha(0f)
                .scaleX(0.35f)
                .scaleY(0.35f)
                .translationX(isOnRight ? dp(16) : -dp(16))
                .setDuration(170)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        arcView.animate()
                .alpha(0.82f)
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .setDuration(200)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (!isExpandedIcon) setWindowWidth(arcW);
                })
                .start();
    }

    private void scheduleCollapse() {
        handler.removeCallbacks(collapseToArcRunnable);
        handler.postDelayed(collapseToArcRunnable, IDLE_COLLAPSE_MS);
    }

    private void openRadialArc() {
        List<String[]> recents = loadTop5Recents();
        if (recents.isEmpty()) return;

        removeRadialOverlayImmediate();
        inRadialMenu = true;
        radialBubbles.clear();
        radialBgs.clear();
        radialIntentUris.clear();
        radialTitles.clear();
        radialBadges.clear();
        radialAngles.clear();

        int overlayW = arcRadius + bubbleSize + dp(168);
        int overlayH = arcRadius * 2 + bubbleSize + dp(48);
        int ballCenterX = ballCenterX();
        int ballCenterY = lp.y + containerH / 2;

        radialLp = new WindowManager.LayoutParams(
                overlayW,
                overlayH,
                SpotlightAccessibilityService.getOverlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                PixelFormat.TRANSLUCENT
        );
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            radialLp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        radialLp.gravity = Gravity.TOP | Gravity.START;
        radialLp.x = isOnRight
                ? Math.max(0, ballCenterX - (overlayW - bubbleSize / 2 - dp(12)))
                : Math.min(dm.widthPixels - overlayW, ballCenterX - bubbleSize / 2 - dp(12));
        radialLp.y = Math.max(dp(8), Math.min(dm.heightPixels - overlayH - dp(8), ballCenterY - overlayH / 2));

        radialOverlay = new FrameLayout(this);

        // Most recent app (i = 0) sits at bottom (+90 deg) up to 5th (-90 deg)
        double[] anglesDeg;
        int n = recents.size();
        if (n == 1) anglesDeg = new double[]{0};
        else if (n == 2) anglesDeg = new double[]{45, -45};
        else if (n == 3) anglesDeg = new double[]{65, 0, -65};
        else if (n == 4) anglesDeg = new double[]{78, 26, -26, -78};
        else anglesDeg = new double[]{90, 45, 0, -45, -90};

        PackageManager pm = getPackageManager();
        int pad = dp(7);
        int originX = isOnRight ? (overlayW - bubbleSize - dp(12)) : dp(12);
        int originY = overlayH / 2 - bubbleSize / 2;

        for (int i = 0; i < n; i++) {
            String title = recents.get(i)[0];
            String badge = recents.get(i)[1];
            String pkg = recents.get(i)[2];
            String uri = recents.get(i)[3];
            radialTitles.add(title);
            radialBadges.add(badge);
            radialIntentUris.add(uri);
            radialAngles.add(anglesDeg[i]);

            double rad = Math.toRadians(anglesDeg[i]);
            float dx = (float) (Math.cos(rad) * arcRadius) * (isOnRight ? -1f : 1f);
            float dy = (float) (Math.sin(rad) * arcRadius);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(color(R.color.qb_fill, 0.92f));
            bg.setStroke(dp(1), color(R.color.qb_line, 0.33f));
            radialBgs.add(bg);

            ImageView bubble = new ImageView(this);
            bubble.setBackground(bg);
            bubble.setPadding(pad, pad, pad, pad);
            bubble.setElevation(dp(10));
            Drawable icon = null;
            if (!pkg.isEmpty()) {
                icon = IconCache.QUICKBALL.get(pm, pkg, launcherEntry(badge, uri));
            }
            if (icon != null) {
                bubble.setImageDrawable(icon);
            } else {
                bubble.setImageResource(pickRecentFallbackIcon(badge));
            }

            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(bubbleSize, bubbleSize);
            bLp.gravity = Gravity.TOP | Gravity.START;
            bLp.leftMargin = originX;
            bLp.topMargin = originY;
            radialOverlay.addView(bubble, bLp);
            radialBubbles.add(bubble);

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
                    .setStartDelay(i * 18L)
                    .setDuration(210)
                    .setInterpolator(new OvershootInterpolator(1.2f))
                    .start();
        }

        hoverLabelView = new TextView(this);
        GradientDrawable lblBg = new GradientDrawable();
        lblBg.setColor(color(R.color.qb_fill, 0.94f));
        lblBg.setStroke(dp(1), color(R.color.qb_line, 0.33f));
        lblBg.setCornerRadius(dp(12));
        hoverLabelView.setBackground(lblBg);
        hoverLabelView.setTextColor(getColor(R.color.qb_text));
        hoverLabelView.setTextSize(11);
        hoverLabelView.setSingleLine(true);
        hoverLabelView.setEllipsize(TextUtils.TruncateAt.END);
        hoverLabelView.setMaxWidth(dp(145));
        hoverLabelView.setPadding(dp(10), dp(5), dp(10), dp(5));
        hoverLabelView.setElevation(dp(12));
        hoverLabelView.setVisibility(View.GONE);
        FrameLayout.LayoutParams lblLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lblLp.gravity = Gravity.TOP | (isOnRight ? Gravity.START : Gravity.END);
        lblLp.topMargin = dp(8);
        lblLp.leftMargin = dp(6);
        lblLp.rightMargin = dp(6);
        radialOverlay.addView(hoverLabelView, lblLp);

        try {
            wm.addView(radialOverlay, radialLp);
            setBallOpenState(true);
        } catch (Exception ignored) {
            inRadialMenu = false;
        }
    }

    private void setBallOpenState(boolean radialOpen) {
        if (ballView == null) return;
        ballView.animate().cancel();
        if (radialOpen) {
            ballView.setImageResource(R.drawable.ic_qb_close);
            ballView.setRotation(-90f);
            ballView.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .rotation(0f)
                    .scaleX(0.82f)
                    .scaleY(0.82f)
                    .setDuration(180)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } else {
            ballView.setImageResource(R.drawable.ic_qb_circle);
            ballView.setRotation(-90f);
            ballView.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .rotation(0f)
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(200)
                    .setInterpolator(new OvershootInterpolator(1.15f))
                    .start();
        }
    }

    private int pickRecentFallbackIcon(String badge) {
        if ("Folder".equals(badge)) return R.drawable.ic_folder;
        if ("Setting".equals(badge)) return R.drawable.ic_setting;
        if ("Contact".equals(badge) || "Chat".equals(badge)) return R.drawable.ic_contact;
        if ("File".equals(badge) || "Recent".equals(badge)) return R.drawable.ic_file_generic;
        return R.drawable.ic_search;
    }

    /** The launcher entry an app bubble opens, so its icon matches the home screen; null for other bubbles. */
    private static android.content.ComponentName launcherEntry(String badge, String intentUri) {
        if (!"App".equals(badge) && !"Suggested".equals(badge)) return null;
        try {
            return Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME).getComponent();
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    /** Bubble whose angle is nearest the finger, or -1 if the finger is too close to the ball. */
    private int pickBubbleAt(float rawX, float rawY, int minDist, double maxDiffDeg) {
        float ballCenterX = isOnRight
                ? (dm.widthPixels - edgeMargin - ballSize / 2f)
                : (edgeMargin + ballSize / 2f);
        float ballCenterY = lp.y + containerH / 2f;
        float inwardX = isOnRight ? (ballCenterX - rawX) : (rawX - ballCenterX);
        float dy = rawY - ballCenterY;
        if (Math.hypot(inwardX, dy) < minDist || inwardX < -dp(14)) return -1;
        double fingerDeg = Math.toDegrees(Math.atan2(dy, inwardX));
        int best = -1;
        double bestDiff = maxDiffDeg;
        for (int i = 0; i < radialAngles.size(); i++) {
            double diff = Math.abs(fingerDeg - radialAngles.get(i));
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    private void updateRadialHover(float rawX, float rawY) {
        if (radialOverlay == null || radialBubbles.isEmpty() || radialAngles.isEmpty()) return;
        // Half way out before a bubble lights up, so a short drag or a drift near the ball opens nothing.
        int newHover = pickBubbleAt(rawX, rawY, arcRadius / 2, 38.0);
        if (newHover != hoveredIdx) {
            prevHoveredIdx = hoveredIdx;
            hoverChangedAt = SystemClock.uptimeMillis();
            hoveredIdx = newHover;
            int fill = color(R.color.qb_fill, 0.92f), line = color(R.color.qb_line, 0.33f);
            int activeFill = getColor(R.color.qb_fill_active), activeLine = getColor(R.color.qb_accent);
            for (int i = 0; i < radialBubbles.size(); i++) {
                ImageView b = radialBubbles.get(i);
                GradientDrawable bg = radialBgs.get(i);
                boolean active = (i == hoveredIdx);
                bg.setStroke(dp(active ? 2 : 1), active ? activeLine : line);
                bg.setColor(active ? activeFill : fill);
                b.animate()
                        .scaleX(active ? 1.22f : 1.0f)
                        .scaleY(active ? 1.22f : 1.0f)
                        .setDuration(100)
                        .start();
            }
            if (hoverLabelView != null) {
                if (hoveredIdx >= 0 && hoveredIdx < radialBadges.size()) {
                    String badge = radialBadges.get(hoveredIdx);
                    boolean isSearchedItem = !"App".equals(badge) && !"Suggested".equals(badge);
                    if (isSearchedItem) {
                        hoverLabelView.setText(radialTitles.get(hoveredIdx));
                        hoverLabelView.setVisibility(View.VISIBLE);
                    } else {
                        hoverLabelView.setVisibility(View.GONE);
                    }
                } else {
                    hoverLabelView.setVisibility(View.GONE);
                }
            }
            if (hoveredIdx >= 0 && radialOverlay != null) {
                radialOverlay.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private void closeRadialArc(Runnable onClosed) {
        inRadialMenu = false;
        setBallOpenState(false);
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
        radialTitles.clear();
        radialBadges.clear();
        radialAngles.clear();
        hoverLabelView = null;
    }

    private List<String[]> loadTop5Recents() {
        String currentFg = SpotlightAccessibilityService.getCurrentForegroundPkg();
        List<String[]> predicted = SwitchSuggestions.bubbles(currentFg);
        if (predicted != null) return predicted;
        List<String[]> out = new ArrayList<>();
        for (RecentItems.Entry r : RecentItems.decode(prefs.getString(RecentItems.PREF_KEY, ""))) {
            if (r.intentUri.isEmpty() || !r.isApp() || r.appPackage.equals(currentFg)
                    || SwitchPredictor.HIDDEN.contains(r.appPackage)) continue;
            out.add(new String[]{r.title, r.badge, r.appPackage, r.intentUri});
            if (out.size() >= 5) break;
        }
        return out;
    }

    private void launchRecentUri(String intentUri, View from) {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                Intent bridge = new Intent(this, SpotlightActivity.class);
                bridge.putExtra(SpotlightActivity.EXTRA_UNLOCK_URI, intentUri);
                bridge.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(bridge);
                return;
            }
            Intent i = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // Known now, before the window event arrives: a quick second swipe must not offer this app again.
            SpotlightAccessibilityService.noteForeground(
                    i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage());
            // The app grows out of its bubble, which also reads faster than the default window animation.
            android.os.Bundle opts = (from != null && from.isAttachedToWindow())
                    ? android.app.ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.getWidth(), from.getHeight()).toBundle()
                    : null;
            startActivity(i, opts);
        } catch (Exception ignored) {
        }
    }

    private int clampY(int y) {
        int minY = isLandscape() ? dp(14) : dp(28);
        int maxY = Math.max(minY, dm.heightPixels - containerH - minY);
        return Math.max(minY, Math.min(maxY, y));
    }

    private boolean isLandscape() {
        return dm != null && dm.widthPixels > dm.heightPixels;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshRealMetrics();
        if (wm != null && touchContainer != null && lp != null) {
            float yFrac = prefs.getFloat(KEY_QB_Y_FRAC, -1f);
            int targetY = (yFrac >= 0f && yFrac <= 1f)
                    ? Math.round(yFrac * dm.heightPixels)
                    : lp.y;
            lp.gravity = Gravity.TOP | (isOnRight ? Gravity.END : Gravity.START);
            lp.x = 0;
            lp.y = clampY(targetY);
            try {
                wm.updateViewLayout(touchContainer, lp);
            } catch (Exception ignored) {
            }
            if (inRadialMenu) {
                removeRadialOverlayImmediate();
                setBallOpenState(false);
                morphToArc(false);
            }
            // After a new wallpaper or dark mode, the views still hold the old colours.
            colorBall();
            ballView.setImageResource(R.drawable.ic_qb_circle);
            arcView.setImageResource(isOnRight ? R.drawable.ic_qb_arc_right : R.drawable.ic_qb_arc_left);
        }
    }

    private void colorBall() {
        ballBg.setColor(color(R.color.qb_fill, 0.85f));
        ballBg.setStroke(dp(1), color(R.color.qb_line, 0.53f));
    }

    private int color(int res, float alpha) {
        return Look.withAlpha(getColor(res), alpha);
    }

    @SuppressWarnings("deprecation")
    private void refreshRealMetrics() {
        dm = new DisplayMetrics();
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(dm);
        } else {
            dm = getResources().getDisplayMetrics();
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
        handler.removeCallbacks(collapseToArcRunnable);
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
