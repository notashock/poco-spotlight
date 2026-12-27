package com.ab.pocospotlight;

import com.ab.pocospotlight.search.*;
import com.ab.pocospotlight.index.*;
import com.ab.pocospotlight.usage.*;
import com.ab.pocospotlight.health.*;
import com.ab.pocospotlight.ui.*;
import com.ab.pocospotlight.water.WaterGate;

import static com.ab.pocospotlight.search.SearchMatcher.*;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

public class SpotlightActivity extends Activity {

    private static final int REQ_CONTACTS = 101;
    private static final int REQ_MEDIA = 102;
    private static final int REQ_AUDIO = 103;
    public static final String EXTRA_START_MIC = "com.ab.pocospotlight.EXTRA_START_MIC";
    public static final String EXTRA_DEFER_KEYBOARD = "com.ab.pocospotlight.EXTRA_DEFER_KEYBOARD";
    public static final String EXTRA_ORIGIN_X = "com.ab.pocospotlight.EXTRA_ORIGIN_X";
    public static final String EXTRA_ORIGIN_Y = "com.ab.pocospotlight.EXTRA_ORIGIN_Y";
    /** Uptime of the Quickball tap, so the log can say how long the first frame took. */
    public static final String EXTRA_TAPPED_AT = "com.ab.pocospotlight.EXTRA_TAPPED_AT";
    public static final String EXTRA_UNLOCK_URI = "com.ab.pocospotlight.EXTRA_UNLOCK_URI";
    private static final String PREFS_NAME = SearchMemory.PREFS_NAME;

    // Lightweight static app, recent, self-learning & query-result caches

    private static final ExecutorService IO_EXECUTOR = SearchIndex.IO;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger querySeq = new AtomicInteger(0);

    private View spotlightBackdrop;
    private View spotlightPanel;
    private View searchBarPill;
    private EditText searchInput;
    private TextView btnClear;
    private ImageView btnMic;
    private TextView contactsBanner;
    private TextView filesBanner;
    private ListView resultsList;
    private LinearLayout googleFallbackCard;
    private TextView googleFallbackTitle;
    private TextView googleFallbackSubtitle;
    private NowPlayingCard nowPlaying;

    private final List<SearchItem> inMemoryResults = new ArrayList<>();
    private final List<SearchItem> contactResults = new ArrayList<>();
    private final List<SearchItem> fileResults = new ArrayList<>();
    private final List<SearchItem> displayedResults = new ArrayList<>();

    private ResultAdapter adapter;
    private String currentQuery = "";
    private Runnable pendingIoTask;
    private boolean isClosing = false;
    private boolean isFetchingIo = false;
    private boolean pendingOpenCommand = false;
    private boolean waitingForPortrait = false;
    private final Runnable portraitFallbackRunnable = this::completePendingPortraitOpen;

    private SpeechRecognizer speechRecognizer;
    private boolean isListening = false;
    private boolean forceSystemRecognizer = false;
    private boolean isUpdatingFromVoice = false;
    private static final String DEFAULT_HINT = "Search iPhone-style: apps, settings, contacts...";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyLaunchKeyboardMode(getIntent(), false);
        ensurePortraitMode();
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
        }
        setContentView(R.layout.activity_spotlight);

        spotlightBackdrop = findViewById(R.id.spotlight_backdrop);
        spotlightPanel = findViewById(R.id.spotlight_panel);
        searchBarPill = findViewById(R.id.search_bar_pill);
        searchInput = findViewById(R.id.search_input);
        btnClear = findViewById(R.id.btn_clear);
        btnMic = findViewById(R.id.btn_mic);
        contactsBanner = findViewById(R.id.contacts_perm_banner);
        filesBanner = findViewById(R.id.files_perm_banner);
        resultsList = findViewById(R.id.results_list);
        googleFallbackCard = findViewById(R.id.google_fallback_card);
        googleFallbackTitle = findViewById(R.id.google_fallback_title);
        googleFallbackSubtitle = findViewById(R.id.google_fallback_subtitle);

        nowPlaying = new NowPlayingCard(this);
        setupWindowDim();
        setupKeyboardGlide();

        adapter = new ResultAdapter();
        resultsList.setAdapter(adapter);

        findViewById(R.id.btn_cancel).setOnClickListener(v -> finish());
        findViewById(R.id.spotlight_backdrop).setOnClickListener(v -> finish());
        btnClear.setOnClickListener(v -> searchInput.setText(""));
        btnMic.setOnClickListener(v -> toggleVoiceSearch());

        contactsBanner.setOnClickListener(v ->
                requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_CONTACTS));
        filesBanner.setOnClickListener(v -> requestFileAccess());
        usageBanner = findViewById(R.id.usage_perm_banner);
        usageBanner.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));
        usageBanner.setOnLongClickListener(v -> { // "not now", for good
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean("usage_banner_hidden", true).apply();
            usageBanner.setVisibility(View.GONE);
            return true;
        });
        googleFallbackCard.setOnClickListener(v -> {
            if (!isFetchingIo) openGoogleSearch(currentQuery);
        });

        resultsList.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < displayedResults.size()) {
                launchSearchItem(displayedResults.get(position));
            }
        });

        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_NULL
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) {
                    launchTopMatch();
                }
                return true;
            }
            return false;
        });

        searchInput.setOnKeyListener((v, keyCode, event) -> {
            if ((keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                    && event.getAction() == KeyEvent.ACTION_DOWN) {
                launchTopMatch();
                return true;
            }
            return false;
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!isUpdatingFromVoice && isListening) {
                    cancelVoiceSearch();
                }
                currentQuery = s.toString().trim();
                btnClear.setVisibility(currentQuery.isEmpty() ? View.GONE : View.VISIBLE);
                onQueryChanged(currentQuery);
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        SearchIndex.ensureBuilt(this, () -> onQueryChanged(currentQuery));
        final Context appCtx = getApplicationContext();
        IO_EXECUTOR.execute(() -> {
            // Binder calls the first frame doesn't need.
            IdleIndexOptimizerService.scheduleIfNeeded(appCtx);
            QuickballService.syncIfEnabled(appCtx);
        });
        if (handleUnlockUriIntent(getIntent())) {
            return;
        }
        startSearchPortraitAware(getIntent());
    }

    private void ensurePortraitMode() {
        // The lock is an extra overlay window (2 binder calls); only needed when the app behind is landscape.
        if (isCurrentlyLandscape()) QuickballService.acquirePortraitLock(this);
        if (portraitRequested) return; // it stays set; reading it back is a system call on every open
        try {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            portraitRequested = true;
        } catch (Exception ignored) {
        }
    }

    private boolean portraitRequested;

    private boolean isCurrentlyLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private void startSearchPortraitAware(Intent intent) {
        mainHandler.removeCallbacks(portraitFallbackRunnable);
        if (isCurrentlyLandscape()) {
            waitingForPortrait = true;
            if (spotlightPanel != null) {
                spotlightPanel.animate().cancel();
                spotlightPanel.setAlpha(0f);
                spotlightPanel.setVisibility(View.INVISIBLE);
            }
            mainHandler.postDelayed(portraitFallbackRunnable, 600L);
            return;
        }
        waitingForPortrait = false;
        revealSearchUi(intent);
    }

    private void completePendingPortraitOpen() {
        if (!waitingForPortrait || isClosing || isFinishing()) return;
        waitingForPortrait = false;
        if (spotlightPanel != null) {
            spotlightPanel.setVisibility(View.VISIBLE);
        }
        revealSearchUi(getIntent());
    }

    private void revealSearchUi(Intent intent) {
        playFastPopIn(intent);
        onQueryChanged("");
        focusKeyboard();
        if (intent != null && intent.getBooleanExtra(EXTRA_START_MIC, false)) {
            mainHandler.post(this::startVoiceSearch);
        } else {
            stopVoiceSearch();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (waitingForPortrait && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            mainHandler.removeCallbacks(portraitFallbackRunnable);
            completePendingPortraitOpen();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hiddenToBack) { // back from Recents without a new intent: open fresh, as a new intent would
            hiddenToBack = false;
            isClosing = false;
            applyLaunchKeyboardMode(null, false);
            if (searchInput != null && searchInput.length() > 0) searchInput.setText("");
            startSearchPortraitAware(null);
        }
        ensurePortraitMode();
        if (opening) {
            // The card changes the layout, so while music plays it has to be there from the first frame.
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null && am.isMusicActive()) nowPlaying.resume();
            refreshAfterOpening = true; // the rest waits until the opening animation is over
        } else {
            refreshInFront();
            // Locked with search still open: redraw, so rows the lock screen hides are not left from before.
            // (An opening search has just drawn its rows for the lock state.)
            if (SearchRanker.isLocked(this)) onQueryChanged(currentQuery);
        }
        if (!waitingForPortrait) {
            focusKeyboard();
        }
    }

    /** What an open search keeps up to date. None of it is needed for the first frame: mostly system calls. */
    private void refreshInFront() {
        refreshAfterOpening = false;
        nowPlaying.resume();
        updatePermissionBanners();
        // Accessibility service also writes recent_items; reload so its entries show and aren't overwritten.
        SearchMemory.reloadRecents(this);
        SearchIndex.dropResults();
        if (SearchIndex.snap().contacts == null) {
            IO_EXECUTOR.execute(() -> SearchIndex.buildMissing(getApplicationContext()));
        }
        final Context usageCtx = getApplicationContext();
        IO_EXECUTOR.execute(() -> UsageHistory.refreshIfDue(usageCtx)); // cheap unless 6 h old or just granted
        SearchIndex.refreshAppsIfChanged(this, () -> onQueryChanged(currentQuery));
    }

    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacks(portraitFallbackRunnable);
        mainHandler.removeCallbacks(openingDone);
        opening = false;
        refreshAfterOpening = false;
        QuickballService.releasePortraitLock();
        nowPlaying.pause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !isClosing && !waitingForPortrait) {
            focusKeyboard();
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND) { // not UI_HIDDEN: that fires on every close and wipes the caches
            IconCache.forgetAll();
            SearchIndex.dropResults();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(portraitFallbackRunnable);
        QuickballService.releasePortraitLock();
        if (pendingIoTask != null) {
            mainHandler.removeCallbacks(pendingIoTask);
        }
        destroySpeechRecognizer();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        ensurePortraitMode();
        isClosing = false;
        hiddenToBack = false; // this intent reopens it below
        if (handleUnlockUriIntent(intent)) {
            return;
        }
        applyLaunchKeyboardMode(intent, true);
        if (searchInput != null) {
            if (searchInput.length() > 0) { // setText always re-runs the watcher; revealSearchUi renders anyway
                isUpdatingFromVoice = true;
                searchInput.setText("");
                isUpdatingFromVoice = false;
            }
            startSearchPortraitAware(intent);
        }
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    public void finish() {
        mainHandler.removeCallbacks(portraitFallbackRunnable);
        QuickballService.releasePortraitLock();
        if (isClosing || spotlightPanel == null) {
            hideToBack();
            return;
        }
        isClosing = true;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && searchInput != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
        float offsetY = 20f * getResources().getDisplayMetrics().density;
        stopPanelAnimations();
        animateDimTo(0, 90);
        spotlightPanel.animate()
                .alpha(0f)
                .scaleX(0.94f)
                .scaleY(0.92f)
                .translationY(offsetY)
                .setDuration(90)
                .setInterpolator(new AccelerateInterpolator(1.8f))
                .withLayer()
                .withEndAction(this::hideToBack)
                .start();
    }

    // Kept alive in the background instead of destroyed: the next open skips onCreate, and HyperOS lets an
    // icon double tap reach an existing task (for a new one it takes the second tap as "cancel launch").
    private boolean hiddenToBack;

    private void hideToBack() {
        hiddenToBack = true;
        if (!moveTaskToBack(true)) {
            hiddenToBack = false;
            super.finish();
        }
        overridePendingTransition(0, 0);
    }

    // ---- Panel glides with the keyboard instead of jumping (Android 11+) ----
    private boolean imeAnimating = false;

    private void setupKeyboardGlide() {
        if (Build.VERSION.SDK_INT < 30 || spotlightBackdrop == null) return; // older: plain adjustResize jump
        final View root = spotlightBackdrop;
        final int baseTop = root.getPaddingTop();
        final int baseBottom = root.getPaddingBottom();
        // We lay out against insets ourselves, so the system no longer resizes the window in one step.
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(android.view.WindowInsets.Type.ime());
            // Closing hides the keyboard too. Following it would lay out every row again during the closing
            // animation, for a panel that is on its way out; the next open applies the insets.
            if (isClosing) return insets;
            // Always the end state; while the keyboard animates, translation covers the difference.
            v.setPadding(v.getPaddingLeft(), baseTop + bars.top, v.getPaddingRight(),
                    baseBottom + Math.max(ime.bottom, bars.bottom));
            return insets;
        });
        root.setWindowInsetsAnimationCallback(new android.view.WindowInsetsAnimation.Callback(
                android.view.WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
            private int startPad;
            private float offset;

            @Override
            public void onPrepare(android.view.WindowInsetsAnimation animation) {
                if (isClosing || (animation.getTypeMask() & android.view.WindowInsets.Type.ime()) == 0) return;
                imeAnimating = true;
                startPad = root.getPaddingBottom();
            }

            @Override
            public android.view.WindowInsetsAnimation.Bounds onStart(
                    android.view.WindowInsetsAnimation animation, android.view.WindowInsetsAnimation.Bounds bounds) {
                if (imeAnimating) {
                    // Padding is already at the end state: start drawn where we were, then glide.
                    offset = root.getPaddingBottom() - startPad;
                    root.setTranslationY(offset);
                }
                return bounds;
            }

            @Override
            public android.view.WindowInsets onProgress(android.view.WindowInsets insets,
                                                        java.util.List<android.view.WindowInsetsAnimation> running) {
                if (!imeAnimating || isClosing) return insets;
                for (android.view.WindowInsetsAnimation a : running) {
                    if ((a.getTypeMask() & android.view.WindowInsets.Type.ime()) != 0) {
                        root.setTranslationY(offset * (1f - a.getInterpolatedFraction()));
                        break;
                    }
                }
                return insets;
            }

            @Override
            public void onEnd(android.view.WindowInsetsAnimation animation) {
                if ((animation.getTypeMask() & android.view.WindowInsets.Type.ime()) == 0) return;
                imeAnimating = false;
                if (!isClosing) root.setTranslationY(0f);
            }
        });
    }

    // ---- Swipe down anywhere on the search page to close it ----
    private static final float WINDOW_DIM = 0.72f; // background dim strength (drawn by dimDrawable)
    private float swipeStartX, swipeStartY;
    private boolean swipeCandidate, swipeDragging;
    private VelocityTracker swipeVelocity;

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (handleIconDoubleTap(ev)) return true;
        if (handleSwipeToClose(ev)) return true;
        return super.dispatchTouchEvent(ev);
    }

    private boolean handleSwipeToClose(MotionEvent ev) {
        if (spotlightPanel == null || isClosing || waitingForPortrait) return false;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                swipeStartX = ev.getRawX();
                swipeStartY = ev.getRawY();
                swipeDragging = false;
                // A list that can still scroll up keeps the gesture for scrolling.
                swipeCandidate = !isTouchOnScrollableList(ev);
                if (swipeVelocity != null) swipeVelocity.recycle();
                swipeVelocity = VelocityTracker.obtain();
                swipeVelocity.addMovement(ev);
                return false;
            case MotionEvent.ACTION_MOVE: {
                if (swipeVelocity != null) swipeVelocity.addMovement(ev);
                float dy = ev.getRawY() - swipeStartY;
                float dx = ev.getRawX() - swipeStartX;
                if (!swipeDragging) {
                    int slop = ViewConfiguration.get(this).getScaledTouchSlop();
                    if (!swipeCandidate || dy <= slop || dy < Math.abs(dx) * 1.5f) return false;
                    swipeDragging = true;
                    swipeStartY = ev.getRawY() - slop; // no jump when the drag kicks in
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel); // children stop tracking (no row click, no list scroll)
                    cancel.recycle();
                    stopPanelAnimations();
                    spotlightPanel.setLayerType(View.LAYER_TYPE_HARDWARE, null); // cheap alpha while dragging
                    dy = ev.getRawY() - swipeStartY;
                }
                applySwipeProgress(Math.max(0f, dy));
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!swipeDragging) return false;
                swipeDragging = false;
                float dy = Math.max(0f, ev.getRawY() - swipeStartY);
                float vy = 0f;
                if (swipeVelocity != null) {
                    swipeVelocity.addMovement(ev);
                    swipeVelocity.computeCurrentVelocity(1000);
                    vy = swipeVelocity.getYVelocity();
                    swipeVelocity.recycle();
                    swipeVelocity = null;
                }
                float density = getResources().getDisplayMetrics().density;
                boolean fling = vy > 900f * density;
                if (ev.getActionMasked() == MotionEvent.ACTION_UP
                        && (dy > spotlightPanel.getHeight() * 0.25f || (fling && dy > 24f * density))) {
                    closeBySwipe(vy);
                } else {
                    spotlightPanel.animate()
                            .translationY(0f).alpha(1f)
                            .setDuration(180)
                            .setInterpolator(new DecelerateInterpolator(2f))
                            .setUpdateListener(a -> setWindowDim(WINDOW_DIM * spotlightPanel.getAlpha()))
                            .withEndAction(() -> {
                                setWindowDim(WINDOW_DIM);
                                spotlightPanel.setLayerType(View.LAYER_TYPE_NONE, null);
                                // The panel's animator is shared: drop the listener so later animations don't touch the dim.
                                spotlightPanel.animate().setUpdateListener(null);
                            })
                            .start();
                }
                return true;
            }
        }
        return swipeDragging;
    }

    private boolean isTouchOnScrollableList(MotionEvent ev) {
        if (resultsList == null || resultsList.getVisibility() != View.VISIBLE) return false;
        Rect r = new Rect();
        if (!resultsList.getGlobalVisibleRect(r)) return false;
        return r.contains((int) ev.getRawX(), (int) ev.getRawY()) && resultsList.canScrollList(-1);
    }

    private void applySwipeProgress(float dy) {
        float h = Math.max(1, spotlightPanel.getHeight());
        float fraction = Math.min(1f, dy / h);
        spotlightPanel.setTranslationY(dy);
        spotlightPanel.setAlpha(1f - fraction * 0.6f);
        setWindowDim(WINDOW_DIM * (1f - fraction));
    }

    private void setWindowDim(float amount) {
        if (dimAnimator != null) dimAnimator.cancel();
        if (dimDrawable != null) dimDrawable.setAlpha(Math.round(Math.max(0f, Math.min(1f, amount)) * 255));
    }

    private void closeBySwipe(float velocityY) {
        isClosing = true;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && searchInput != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
        float target = spotlightPanel.getHeight() + spotlightPanel.getTranslationY();
        float remaining = Math.max(0f, target - spotlightPanel.getTranslationY());
        // Faster flicks finish faster; clamp so it always feels smooth.
        long duration = velocityY > 0 ? (long) Math.max(110, Math.min(240, remaining / velocityY * 1000f)) : 200;
        final float startAlpha = spotlightPanel.getAlpha();
        final float startDim = WINDOW_DIM * (1f - Math.min(1f, spotlightPanel.getTranslationY() / Math.max(1, spotlightPanel.getHeight())));
        spotlightPanel.animate().cancel();
        spotlightPanel.animate()
                .translationY(target).alpha(0f)
                .setDuration(duration)
                .setInterpolator(new DecelerateInterpolator(1.5f))
                .setUpdateListener(a -> setWindowDim(startDim * (startAlpha <= 0 ? 0 : spotlightPanel.getAlpha() / startAlpha)))
                .withEndAction(this::finish) // isClosing is set, so finish() ends immediately without its own animation
                .start();
    }

    private static final int DIM_ALPHA = Math.round(WINDOW_DIM * 255);
    private android.graphics.drawable.ColorDrawable dimDrawable;
    private android.animation.ObjectAnimator dimAnimator;

    // Dim lives on the window background: changing its alpha is a plain redraw,
    // unlike Window.setDimAmount which is a window-manager call per frame.
    private void setupWindowDim() {
        dimDrawable = new android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK);
        dimDrawable.setAlpha(0);
        getWindow().setBackgroundDrawable(dimDrawable);
    }

    private void animateDimTo(int alpha, long duration) {
        if (dimDrawable == null) return;
        if (dimAnimator != null) dimAnimator.cancel();
        dimAnimator = android.animation.ObjectAnimator.ofInt(dimDrawable, "alpha", dimDrawable.getAlpha(), alpha);
        dimAnimator.setDuration(duration);
        dimAnimator.start();
    }

    // ---- Opening: only what the first frame needs runs before it, the rest once the panel has settled ----
    private boolean opening;             // from the open request until the panel has settled
    private boolean refreshAfterOpening; // onResume left its refreshInFront() to openingDone
    private android.animation.ObjectAnimator fadeIn;
    private android.view.ViewTreeObserver.OnPreDrawListener firstFrame;
    private final Runnable openingDone = () -> {
        opening = false;
        if (refreshAfterOpening) refreshInFront();
    };

    /** Stops whatever moves the panel, and takes off what a swipe left on it: its dim listener and GPU layer. */
    private void stopPanelAnimations() {
        if (firstFrame != null) {
            spotlightPanel.getViewTreeObserver().removeOnPreDrawListener(firstFrame);
            firstFrame = null;
        }
        if (fadeIn != null) fadeIn.cancel();
        spotlightPanel.animate().cancel();
        spotlightPanel.animate().setUpdateListener(null);
        spotlightPanel.setLayerType(View.LAYER_TYPE_NONE, null);
    }

    private void playFastPopIn(Intent intent) {
        if (spotlightBackdrop == null || spotlightPanel == null) return;
        final float originX = intent != null ? intent.getFloatExtra(EXTRA_ORIGIN_X, Float.NaN) : Float.NaN;
        final float originY = intent != null ? intent.getFloatExtra(EXTRA_ORIGIN_Y, Float.NaN) : Float.NaN;
        final long tappedAt = intent != null ? intent.getLongExtra(EXTRA_TAPPED_AT, 0) : 0;
        stopPanelAnimations();
        mainHandler.removeCallbacks(openingDone);
        opening = true;
        spotlightPanel.setAlpha(0f); // hidden until it has been laid out, so no frame of the old state shows
        // Closing ignored the keyboard leaving (see setupKeyboardGlide): catch up before the first frame.
        spotlightBackdrop.setTranslationY(0f);
        spotlightBackdrop.requestApplyInsets();
        // Started when the first frame is laid out: that frame is the slow one, and an animation clock already
        // running during it would skip the start of the motion.
        firstFrame = () -> {
            spotlightPanel.getViewTreeObserver().removeOnPreDrawListener(firstFrame);
            firstFrame = null;
            startPopIn(originX, originY);
            if (tappedAt > 0) {
                android.util.Log.i("SpotlightOpen", "first frame "
                        + (android.os.SystemClock.uptimeMillis() - tappedAt) + " ms after the Quickball tap");
            }
            return true;
        };
        spotlightPanel.getViewTreeObserver().addOnPreDrawListener(firstFrame);
        spotlightPanel.invalidate();
    }

    private void startPopIn(float originX, float originY) {
        final boolean fromQuickball = !Float.isNaN(originX) && !Float.isNaN(originY);
        final long duration = fromQuickball ? 180 : 130;
        int w = spotlightPanel.getWidth();
        int h = spotlightPanel.getHeight();
        if (fromQuickball) {
            // Grow out of the Quickball: pivot at its on-screen position, clamped into the panel.
            spotlightPanel.setScaleX(1f); // the position below is read with the scale applied
            spotlightPanel.setScaleY(1f);
            spotlightPanel.setTranslationY(0f);
            int[] loc = new int[2];
            spotlightPanel.getLocationOnScreen(loc);
            spotlightPanel.setPivotX(Math.max(0f, Math.min(w, originX - loc[0])));
            spotlightPanel.setPivotY(Math.max(0f, Math.min(h, originY - loc[1])));
            spotlightPanel.setScaleX(0.7f);
            spotlightPanel.setScaleY(0.7f);
        } else {
            spotlightPanel.setPivotX(w * 0.5f);
            spotlightPanel.setPivotY(h);
            spotlightPanel.setScaleX(0.94f);
            spotlightPanel.setScaleY(0.92f);
            spotlightPanel.setTranslationY(20f * getResources().getDisplayMetrics().density);
        }
        animateDimTo(DIM_ALPHA, duration);
        // Partly visible in this very frame: from 0, the first two frames would be drawn with nothing to see.
        // The fade is done in the first part, so the shape is solid while it settles.
        spotlightPanel.setAlpha(0.4f);
        fadeIn = android.animation.ObjectAnimator.ofFloat(spotlightPanel, View.ALPHA, 0.4f, 1f);
        fadeIn.setDuration(duration * 2 / 5).start();
        spotlightPanel.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(duration)
                .setInterpolator(new android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f)) // emphasized decelerate
                .withLayer() // GPU layer: rows aren't redrawn every frame
                .start();
        // A delay, not the animation's end action: that is skipped when a swipe cancels the animation.
        mainHandler.postDelayed(openingDone, duration + 40);
    }

    private void toggleVoiceSearch() {
        if (isListening) {
            stopVoiceSearch();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        startVoiceSearch();
    }

    private void ensureRecognizerCreated() {
        if (speechRecognizer != null) return;
        final boolean usingOnDevice = !forceSystemRecognizer
                && Build.VERSION.SDK_INT >= 31
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
        if (usingOnDevice) {
            speechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
        } else {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
        }
        speechRecognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) { setListeningUi(true); }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rmsdB) {}
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() { setListeningUi(false); }
            @Override public void onEvent(int eventType, Bundle params) {}

            @Override
            public void onError(int error) {
                setListeningUi(false);
                if (usingOnDevice && error != SpeechRecognizer.ERROR_NO_MATCH
                        && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    forceSystemRecognizer = true;
                    destroySpeechRecognizer();
                    startVoiceSearch();
                    return;
                }
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    Toast.makeText(SpotlightActivity.this, "Didn't catch that", Toast.LENGTH_SHORT).show();
                } else if (error != 5 /* ERROR_CLIENT */) {
                    Toast.makeText(SpotlightActivity.this, "Voice error (" + error + ")", Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
                applyVoiceBundle(partialResults);
            }

            @Override
            public void onResults(Bundle results) {
                setListeningUi(false);
                applyVoiceBundle(results);
                if (SearchRanker.isOpenCommand(currentQuery)) {
                    pendingOpenCommand = true;
                    tryExecuteOpenCommand();
                }
            }
        });
    }

    private void startVoiceSearch() {
        setListeningUi(true);
        try {
            ensureRecognizerCreated();
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            setListeningUi(false);
            Toast.makeText(this, "Voice recognition unavailable", Toast.LENGTH_SHORT).show();
        }
    }

    private void applyVoiceBundle(Bundle bundle) {
        if (bundle == null) return;
        ArrayList<String> matches = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (matches != null && !matches.isEmpty()) {
            String spoken = matches.get(0);
            if (spoken != null && !spoken.trim().isEmpty()) {
                isUpdatingFromVoice = true;
                searchInput.setText(spoken.trim());
                searchInput.setSelection(searchInput.getText().length());
                isUpdatingFromVoice = false;
            }
        }
    }

    private void cancelVoiceSearch() {
        setListeningUi(false);
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
    }

    private void stopVoiceSearch() {
        setListeningUi(false);
        if (speechRecognizer != null) {
            try {
                speechRecognizer.stopListening();
            } catch (Exception ignored) {
            }
        }
    }

    private void setListeningUi(boolean listening) {
        isListening = listening;
        if (btnMic != null) {
            btnMic.setColorFilter(getColor(listening ? R.color.sp_accent : R.color.sp_text_soft));
            btnMic.setAlpha(listening ? 1.0f : 0.85f);
        }
        if (searchInput != null) {
            String hint = listening ? "Listening (on-device)..." : DEFAULT_HINT;
            if (!hint.contentEquals(searchInput.getHint())) searchInput.setHint(hint); // setting it lays out again
        }
    }

    private void destroySpeechRecognizer() {
        isListening = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.destroy();
            } catch (Exception ignored) {
            }
            speechRecognizer = null;
        }
    }

    // ---- Home-screen icon: one tap opens without the keyboard, a double tap opens with it ----
    private static final long ICON_DOUBLE_TAP_MS = 400;
    private boolean keyboardDeferred;
    private long iconLaunchAt;
    private boolean consumingIconTap;

    private static boolean isIconLaunch(Intent i) {
        return i != null && Intent.ACTION_MAIN.equals(i.getAction()) && i.hasCategory(Intent.CATEGORY_LAUNCHER);
    }

    private void applyLaunchKeyboardMode(Intent intent, boolean fromNewIntent) {
        long now = android.os.SystemClock.uptimeMillis();
        // Icon and Quickball taps open without the keyboard; a second tap, or a tap on the search bar, brings it.
        boolean icon = isIconLaunch(intent) || (intent != null && intent.getBooleanExtra(EXTRA_DEFER_KEYBOARD, false));
        // A second icon tap that reached the launcher before our window was up arrives as a new intent.
        if (icon && fromNewIntent && keyboardDeferred && now - iconLaunchAt < ICON_DOUBLE_TAP_MS * 2) {
            showKeyboardNow();
            return;
        }
        keyboardDeferred = icon;
        iconLaunchAt = icon ? now : 0;
        getWindow().setSoftInputMode((icon ? android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                : android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void showKeyboardNow() {
        keyboardDeferred = false;
        iconLaunchAt = 0;
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        focusKeyboard();
    }

    /** The second tap of an icon double tap lands on our window: show the keyboard and swallow the tap. */
    private boolean handleIconDoubleTap(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            consumingIconTap = false;
            if (keyboardDeferred && iconLaunchAt > 0
                    && android.os.SystemClock.uptimeMillis() - iconLaunchAt < ICON_DOUBLE_TAP_MS) {
                consumingIconTap = true;
                showKeyboardNow();
                return true;
            }
            iconLaunchAt = 0;
            if (keyboardDeferred && searchBarPill != null) {
                android.graphics.Rect r = new android.graphics.Rect();
                if (searchBarPill.getGlobalVisibleRect(r) && r.contains((int) ev.getRawX(), (int) ev.getRawY())) {
                    showKeyboardNow(); // tapping the search bar always brings the keyboard
                }
            }
            return false;
        }
        if (consumingIconTap) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) consumingIconTap = false;
            return true;
        }
        return false;
    }

    private void focusKeyboard() {
        if (keyboardDeferred) return;
        searchInput.requestFocus();
        if (!searchInput.hasWindowFocus()) return; // refused until then; onWindowFocusChanged asks again
        searchInput.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void requestFileAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            } catch (Exception ignored) {
            }
        }
        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_MEDIA);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        updatePermissionBanners();
        if (requestCode == REQ_AUDIO && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoiceSearch();
            return;
        }
        if (requestCode == REQ_CALL) {
            SearchItem item = pendingCall;
            pendingCall = null;
            boolean granted = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
            // Denied: open the dialer with the number filled in instead of doing nothing.
            if (item != null) startCall(item, granted ? Intent.ACTION_CALL : Intent.ACTION_DIAL);
            return;
        }
        onQueryChanged(currentQuery);
    }

    private void updatePermissionBanners() {
        boolean hasContacts = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        if (SpotlightApp.watchContacts(this)) SearchIndex.invalidateContacts(this); // just allowed: load and follow them
        contactsBanner.setVisibility(hasContacts ? View.GONE : View.VISIBLE);

        boolean hasFiles = (Build.VERSION.SDK_INT >= 30)
                ? Environment.isExternalStorageManager()
                : checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        filesBanner.setVisibility(hasFiles ? View.GONE : View.VISIBLE);
        // File access granted since the last sync: build the file index now, not on the next MediaStore change.
        if (hasFiles && IndexSync.isActive() && !SearchIndex.snap().filesReady()) IndexSync.filesChanged(this);

        boolean hideUsage = UsageHistory.hasAccess(this)
                || getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean("usage_banner_hidden", false);
        usageBanner.setVisibility(hideUsage ? View.GONE : View.VISIBLE);
    }

    private View usageBanner;

    private void onQueryChanged(String rawQuery) {
        if (pendingIoTask != null) {
            mainHandler.removeCallbacks(pendingIoTask);
        }
        final int seq = querySeq.incrementAndGet();
        if (fileQueryCancel != null) fileQueryCancel.cancel(); // stale MediaStore scan: stop it, don't queue behind it
        fileQueryCancel = null;

        inMemoryResults.clear();
        contactResults.clear();
        fileResults.clear();

        if (rawQuery.isEmpty()) {
            isFetchingIo = false;
            pendingOpenCommand = false;
            showEmptySuggestions();
            return;
        }
        nowPlaying.hide();

        final SearchRanker.Query q = new SearchRanker.Query(rawQuery);
        if (q.text.isEmpty()) {
            isFetchingIo = false;
            displayedResults.clear();
            resultsList.setVisibility(View.GONE);
            googleFallbackCard.setVisibility(View.GONE);
            adapter.notifyDataSetChanged();
            return;
        }

        // Stage 1 (instant, UI thread): commands, then everything held in memory.
        if (q.open) {
            inMemoryResults.addAll(SearchRanker.apps(q, SearchIndex.snap().apps, SearchMemory.learned(),
                    SearchRanker.predicted(this)));
            isFetchingIo = false;
            rebuildAndRender(q);
            return;
        }
        if (SearchRanker.addSlashCommand(rawQuery, SearchIndex.snap(), inMemoryResults)) {
            isFetchingIo = false;
            rebuildAndRender(q);
            return;
        }
        inMemoryResults.addAll(SearchRanker.onDevice(this, q));

        final boolean hasContactsPerm = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        List<ContactBook.Entry> memContacts = SearchIndex.snap().contacts;
        if (hasContactsPerm && memContacts != null) {
            contactResults.addAll(DeviceSearch.searchContactsInMemory(memContacts, q.text, q.lower, q.variants, 6));
        }
        final boolean searchContacts = hasContactsPerm && memContacts == null;
        // One letter matches half the storage and the in-memory results already cover it.
        final boolean searchFiles = q.text.trim().length() >= 2;
        isFetchingIo = (searchContacts || searchFiles) && inMemoryResults.isEmpty() && contactResults.isEmpty();
        rebuildAndRender(q);

        // Stage 2 (storage files, plus contacts from the DB only while the memory list is still loading)
        if (!searchContacts && !searchFiles) return;
        final AtomicInteger remainingTasks = new AtomicInteger((searchContacts ? 1 : 0) + (searchFiles ? 1 : 0));
        final android.os.CancellationSignal cancel = searchFiles ? new android.os.CancellationSignal() : null;
        fileQueryCancel = cancel;

        pendingIoTask = () -> {
            if (seq != querySeq.get()) return;
            if (searchContacts) {
                IO_EXECUTOR.execute(() -> {
                    if (seq != querySeq.get()) return;
                    List<SearchItem> contacts = DeviceSearch.queryContacts(this, q.text, q.lower, q.variants, 6);
                    mainHandler.post(() -> {
                        if (seq != querySeq.get()) return;
                        contactResults.clear();
                        contactResults.addAll(contacts);
                        if (remainingTasks.decrementAndGet() == 0) {
                            isFetchingIo = false;
                            rebuildAndRender(q);
                        }
                    });
                });
            }
            if (!searchFiles) return;
            IO_EXECUTOR.execute(() -> {
                if (seq != querySeq.get()) return;
                List<SearchItem> files = DeviceSearch.queryStorageFiles(this, q.text, q.lower, q.variants, 6, cancel);
                mainHandler.post(() -> {
                    if (seq != querySeq.get()) return;
                    fileResults.clear();
                    fileResults.addAll(files);
                    if (remainingTasks.decrementAndGet() == 0) {
                        isFetchingIo = false;
                        rebuildAndRender(q);
                    }
                });
            });
        };
        // The 60 ms pause batched keystrokes against MediaStore; the local index answers at once.
        boolean instant = !searchContacts && IndexSync.isActive() && SearchIndex.snap().filesReady();
        mainHandler.postDelayed(pendingIoTask, instant ? 0 : 60);
    }

    private void showEmptySuggestions() {
        List<SearchItem> suggestions = SearchRanker.emptySuggestions(this);
        displayedResults.clear();
        nowPlaying.show();
        if (suggestions.isEmpty()) {
            resultsList.setVisibility(View.GONE);
            googleFallbackCard.setVisibility(View.GONE);
            adapter.notifyDataSetChanged();
            return;
        }

        displayedResults.addAll(suggestions);
        Collections.reverse(displayedResults);
        googleFallbackCard.setVisibility(View.GONE);
        resultsList.setVisibility(View.VISIBLE);
        adapter.notifyDataSetChanged();
        resultsList.setSelection(displayedResults.size() - 1);
    }

    private void rebuildAndRender(SearchRanker.Query q) {
        displayedResults.clear();
        displayedResults.addAll(SearchRanker.rank(q, inMemoryResults, contactResults, fileResults, isFetchingIo,
                SearchIndex.snap().searchable, SearchMemory.learned()));
        DeviceSearch.attachIntents(this, displayedResults);
        if (displayedResults.isEmpty()) {
            resultsList.setVisibility(View.GONE);
            if (isFetchingIo) {
                googleFallbackTitle.setText("Fetching results...");
                googleFallbackSubtitle.setText("Searching contacts & storage for \"" + q.text + "\"");
            } else {
                googleFallbackTitle.setText("No on-device results for \"" + q.text + "\"");
                googleFallbackSubtitle.setText("Tap to search Google app for \"" + q.text + "\"");
            }
            googleFallbackCard.setVisibility(View.VISIBLE);
        } else {
            // Reversed: the best match sits at the bottom, right above the search bar.
            Collections.reverse(displayedResults);
            googleFallbackCard.setVisibility(View.GONE);
            resultsList.setVisibility(View.VISIBLE);
        }
        adapter.notifyDataSetChanged();
        if (resultsList.getVisibility() == View.VISIBLE && !displayedResults.isEmpty()) {
            resultsList.setSelection(displayedResults.size() - 1);
        }
        if (!isFetchingIo && pendingOpenCommand) {
            tryExecuteOpenCommand();
        }
    }

    private android.os.CancellationSignal fileQueryCancel;

    private void launchTopMatch() {
        if (SearchRanker.isOpenCommand(currentQuery)) {
            pendingOpenCommand = true;
            if (!isFetchingIo) {
                tryExecuteOpenCommand();
            }
            return;
        }
        for (int i = displayedResults.size() - 1; i >= 0; i--) {
            SearchItem item = displayedResults.get(i);
            if ("...".equals(item.badge)) continue;
            if ("Web".equals(item.badge)) {
                openGoogleSearch(currentQuery);
                return;
            }
            if (item.actionId != 0) {
                recordLearnedPattern(currentQuery, item);
                executeDeviceAction(item.actionId);
                return;
            }
            if (item.intent != null) {
                launchSearchItem(item);
                return;
            }
        }
        if (!currentQuery.isEmpty()) {
            openGoogleSearch(currentQuery);
        }
    }

    private void tryExecuteOpenCommand() {
        pendingOpenCommand = false;
        for (int i = displayedResults.size() - 1; i >= 0; i--) {
            SearchItem item = displayedResults.get(i);
            if ("App".equals(item.badge) && item.intent != null) {
                launchSearchItem(item);
                return;
            }
        }
    }

    private void launchSearchItem(SearchItem item) {
        if (item == null) return;
        if (item.actionId != 0) {
            recordLearnedPattern(currentQuery, item);
            executeDeviceAction(item.actionId);
            return;
        }
        if (item.intent == null) return;
        if (item.folderKey != null && !item.folderKey.isEmpty()) {
            recordRecentFolder(item.folderKey);
        }
        if (!"Web".equals(item.badge) && !"Calc".equals(item.badge) && !"...".equals(item.badge)) {
            recordRecentItem(item, currentQuery);
            recordLearnedPattern(currentQuery, item);
        }
        runAfterUnlock(() -> {
            try {
                startActivity(item.intent);
                finish();
            } catch (Exception e) {
                if (item.isDirectory) {
                    Intent fm = getPackageManager().getLaunchIntentForPackage("com.mi.android.globalFileexplorer");
                    if (fm != null) {
                        try {
                            fm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(fm);
                            finish();
                            return;
                        } catch (Exception ignored) {
                        }
                    }
                }
                if ("In-App".equals(item.badge) && item.intent.getData() != null) {
                    // App can't take the link: show the same search on the web instead of a chooser.
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, item.intent.getData())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        finish();
                        return;
                    } catch (Exception ignored) {
                    }
                }
                try {
                    Intent chooser = Intent.createChooser(item.intent, "Open " + item.title);
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(chooser);
                    finish();
                } catch (Exception ex) {
                    Toast.makeText(this, "No app available to open this item", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private boolean handleUnlockUriIntent(Intent intent) {
        if (intent == null) return false;
        String uri = intent.getStringExtra(EXTRA_UNLOCK_URI);
        if (uri == null || uri.isEmpty()) return false;
        intent.removeExtra(EXTRA_UNLOCK_URI);
        runAfterUnlock(() -> {
            try {
                Intent target = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME);
                target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(target);
            } catch (Exception ignored) {
            }
            finish();
        });
        return true;
    }

    private void runAfterUnlock(Runnable launchAction) {
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardLocked()) {
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() {
                    mainHandler.post(launchAction);
                }
            });
        } else {
            launchAction.run();
        }
    }

    private void uninstallApp(SearchItem item) {
        if (item == null || item.appPackage == null) return;
        SearchIndex.invalidateApps(this);
        Intent del = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + item.appPackage));
        del.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(del);
    }

    private void editContact(SearchItem item) {
        if (item == null || item.contactUri == null) return;
        try {
            Intent edit = new Intent(Intent.ACTION_EDIT, item.contactUri);
            edit.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(edit);
        } catch (Exception e) {
            Toast.makeText(this, "Cannot edit contact", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmAndDelete(SearchItem item) {
        if (item == null || (item.filePath == null && item.mediaUri == null)) return;
        if (!item.isDirectory || item.filePath == null) {
            showDeleteDialog(item, "Delete file?", item.title + "\n\nThis is permanent and cannot be undone.");
            return;
        }
        // Count off the UI thread: a big folder can take a while to walk.
        IO_EXECUTOR.execute(() -> {
            int n = countFiles(new File(item.filePath), 10000);
            String count = n >= 10000 ? "10,000+" : String.valueOf(n);
            mainHandler.post(() -> showDeleteDialog(item, "Delete folder?",
                    item.title + "\n\nThis deletes " + count + " file(s) inside it, including all subfolders. "
                            + "This is permanent and cannot be undone."));
        });
    }

    private void showDeleteDialog(SearchItem item, String title, String message) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Delete", (d, w) -> performDelete(item))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static int countFiles(File f, int cap) {
        if (f.isFile()) return 1;
        File[] children = f.listFiles();
        if (children == null) return 0;
        int n = 0;
        for (File c : children) {
            n += countFiles(c, cap - n);
            if (n >= cap) return cap;
        }
        return n;
    }

    private void performDelete(SearchItem item) {
        IO_EXECUTOR.execute(() -> {
            boolean deleted = false;
            if (item.filePath != null) {
                File f = new File(item.filePath);
                deleted = item.isDirectory ? deleteRecursively(f) : f.delete();
            }
            if (item.mediaUri != null) {
                try {
                    int rows = getContentResolver().delete(item.mediaUri, null, null);
                    if (rows > 0) deleted = true;
                } catch (Exception ignored) {
                }
            }
            final boolean ok = deleted;
            mainHandler.post(() -> {
                if (ok) {
                    displayedResults.remove(item);
                    fileResults.remove(item);
                    SearchIndex.dropResults();
                    adapter.notifyDataSetChanged();
                    Toast.makeText(this, "Deleted " + item.title, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "Failed to delete (grant All Files access)", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private static boolean deleteRecursively(File f) {
        if (f == null || !f.exists()) return false;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        return f.delete();
    }

    private void executeDeviceAction(int actionId) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            switch (actionId) {
                case ActionEntry.ACT_VOL_UP:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                    return;
                case ActionEntry.ACT_VOL_DOWN:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                    return;
                case ActionEntry.ACT_MUTE:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI);
                    return;
                case ActionEntry.ACT_UNMUTE:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI);
                    return;
                case ActionEntry.ACT_TORCH_ON:
                case ActionEntry.ACT_TORCH_OFF:
                    CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
                    if (cm != null && cm.getCameraIdList().length > 0) {
                        cm.setTorchMode(cm.getCameraIdList()[0], actionId == ActionEntry.ACT_TORCH_ON);
                        Toast.makeText(this, actionId == ActionEntry.ACT_TORCH_ON ? "Flashlight On" : "Flashlight Off", Toast.LENGTH_SHORT).show();
                    }
                    return;
                case ActionEntry.ACT_SCREENSHOT:
                    if (!SpotlightAccessibilityService.isEnabled()) {
                        Toast.makeText(this, "Enable Spotlight Accessibility for Screenshot", Toast.LENGTH_SHORT).show();
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        return;
                    }
                    finish();
                    mainHandler.postDelayed(SpotlightAccessibilityService::takeScreenshot, 220);
                    return;
                case ActionEntry.ACT_LOCK:
                    if (!SpotlightAccessibilityService.isEnabled()) {
                        Toast.makeText(this, "Enable Spotlight Accessibility to Lock Screen", Toast.LENGTH_SHORT).show();
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        return;
                    }
                    finish();
                    mainHandler.postDelayed(SpotlightAccessibilityService::lockScreen, 180);
                    return;
                case ActionEntry.ACT_NOTIFS:
                    if (SpotlightAccessibilityService.openNotifications()) finish();
                    else startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                case ActionEntry.ACT_QUICK_SETTINGS:
                    if (SpotlightAccessibilityService.openQuickSettings()) finish();
                    else startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                case ActionEntry.ACT_OPTIMIZER_LOGS:
                    showOptimizerLogsDialog();
                    return;
                case ActionEntry.ACT_WELLBEING:
                case ActionEntry.ACT_APP_INFO:
                    startActivity(new Intent(this, WellbeingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra(WellbeingActivity.EXTRA_TAB, actionId == ActionEntry.ACT_APP_INFO ? 1 : 0));
                    finish();
                    return;
                case ActionEntry.ACT_LOG_WATER:
                    Toast.makeText(getApplicationContext(), WaterGate.logDrink(this), Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                case ActionEntry.ACT_LOCAL_INDEX:
                    boolean indexOn = IndexSync.toggle(this);
                    SearchIndex.dropResults();
                    Toast.makeText(this, indexOn ? "Local Search Index: ON" : "Local Search Index: OFF", Toast.LENGTH_SHORT).show();
                    return;
                case ActionEntry.ACT_EXPORT_LOG:
                    Toast.makeText(this, "Saving debug log…", Toast.LENGTH_SHORT).show();
                    final Context appCtx = getApplicationContext();
                    IO_EXECUTOR.execute(() -> {
                        String where = DebugLog.export(appCtx);
                        mainHandler.post(() -> Toast.makeText(appCtx, where.startsWith("failed")
                                ? "Debug log " + where : "Debug log saved: " + where, Toast.LENGTH_LONG).show());
                    });
                    return;
                case ActionEntry.ACT_QUICKBALL:
                    boolean qbOn = QuickballService.toggle(this);
                    if (qbOn && !Settings.canDrawOverlays(this)) {
                        Toast.makeText(this, "Allow 'Display over other apps' for Quickball", Toast.LENGTH_LONG).show();
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } else {
                        Toast.makeText(this, qbOn ? "Quickball: ON" : "Quickball: OFF", Toast.LENGTH_SHORT).show();
                    }
                    return;
            }
        } catch (Exception e) {
            Toast.makeText(this, "Action unavailable", Toast.LENGTH_SHORT).show();
        }
    }

    private void showOptimizerLogsDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Idle Optimizer & Cleaner Logs")
                .setMessage(IdleIndexOptimizerService.readLogs(this))
                .setPositiveButton("Run Now", (d, w) -> IdleIndexOptimizerService.runNowAsync(this, () ->
                        mainHandler.post(() -> {
                            if (SearchMemory.refreshIdleLayer(this)) SearchIndex.dropResults();
                            showOptimizerLogsDialog();
                        })))
                .setNeutralButton("Clear", (d, w) -> {
                    IdleIndexOptimizerService.clearLogs(this);
                    Toast.makeText(this, "Logs cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void recordRecentFolder(String folderKey) {
        SearchMemory.recordFolder(this, folderKey);
    }

    private void recordRecentItem(SearchItem item, String queryUsed) {
        if (item.title == null || item.intent == null) return;
        SearchMemory.recordRecent(this, new RecentItems.Entry(item.title, item.subtitle, item.badge, item.appPackage,
                item.folderKey, queryUsed, item.intent.toUri(Intent.URI_INTENT_SCHEME)));
    }

    private void recordLearnedPattern(String query, SearchItem item) {
        if (item.title == null) return;
        int row = displayedResults.indexOf(item);
        // The list is reversed: the best match is the last row.
        if (row >= 0 && !query.isEmpty()) SearchMemory.recordPosition(this, displayedResults.size() - 1 - row);
        String appTitleLower = "";
        List<AppEntry> searchable = SearchIndex.snap().searchable;
        if (searchable != null && item.appPackage != null) {
            for (AppEntry a : searchable) if (a.packageName.equals(item.appPackage)) { appTitleLower = a.titleLower; break; }
        }
        String contactId = "Contact".equals(item.badge) ? DeviceSearch.contactId(item) : null;
        if (contactId != null) {
            SearchMemory.recordContactPick(this, query, item.title, contactId);
            SearchIndex.dropResults();
            return;
        }
        SearchMemory.recordPick(this, query, item.title, item.badge != null ? item.badge : "", item.appPackage,
                SearchRanker.isSlashCommand(query), appTitleLower);
        SearchIndex.dropResults();
    }

    private void openGoogleSearch(String query) {
        if (query == null || query.isEmpty()) return;
        runAfterUnlock(() -> {
            try {
                startActivity(DeviceSearch.buildGoogleIntent(this, query));
                finish();
            } catch (Exception ignored) {
            }
        });
    }

    private static final int REQ_CALL = 104;
    private SearchItem pendingCall;

    private Drawable whatsAppIcon() {
        return IconCache.SEARCH.get(getPackageManager(), "com.whatsapp", null);
    }

    private void callContact(SearchItem item) {
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.CALL_PHONE);
        }
        // Asked once, with the first call: lets contacts show the number you last dialled.
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("asked_call_log", false)) {
            need.add(Manifest.permission.READ_CALL_LOG);
            prefs.edit().putBoolean("asked_call_log", true).apply();
        }
        if (!need.isEmpty()) {
            pendingCall = item;
            requestPermissions(need.toArray(new String[0]), REQ_CALL);
            return;
        }
        startCall(item, Intent.ACTION_CALL);
    }

    private void startCall(SearchItem item, String action) {
        recordRecentItem(item, currentQuery);
        recordLearnedPattern(currentQuery, item);
        Intent call = new Intent(action, Uri.fromParts("tel", item.contactPhone, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
            SearchIndex.invalidateContacts(this); // reloaded, so this number becomes the one shown
        }
        runAfterUnlock(() -> {
            try {
                startActivity(call);
                finish();
            } catch (Exception e) {
                Toast.makeText(this, "Couldn't start the call", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void openWhatsAppChat(SearchItem item) {
        recordRecentItem(item, currentQuery);
        recordLearnedPattern(currentQuery, item);
        Intent profile = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, item.waDataId),
                        "vnd.android.cursor.item/vnd.com.whatsapp.profile")
                .setPackage("com.whatsapp")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // wa.me with WhatsApp's own stored number opens every chat; the contact data row fails for some contacts.
        Intent chat = item.waNumber == null ? profile
                : new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + item.waNumber.replaceAll("[^0-9]", "")))
                        .setPackage("com.whatsapp")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        runAfterUnlock(() -> {
            try {
                startActivity(chat);
                finish();
            } catch (Exception e) {
                try {
                    startActivity(profile);
                    finish();
                } catch (Exception e2) {
                    Toast.makeText(this, "Couldn't open WhatsApp", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    /** The icon a row draws from an app or carries itself; null for rows with a drawable resource. */
    private static Drawable appIcon(Context ctx, SearchItem item) {
        if (item.icon != null || item.appPackage == null || item.appPackage.isEmpty()) return item.icon;
        // Per-activity icon for apps, so Phone and Contacts (same package) look different.
        boolean app = "App".equals(item.badge) || "Suggested".equals(item.badge);
        return IconCache.SEARCH.get(ctx.getPackageManager(), item.appPackage,
                app && item.intent != null ? item.intent.getComponent() : null);
    }

    /** Background thread. Loads the icons the empty search is about to show, so drawing its rows doesn't. */
    static void warmIcons(Context ctx) {
        try {
            for (SearchItem item : SearchRanker.emptySuggestions(ctx)) appIcon(ctx, item);
        } catch (Throwable t) {
            DebugLog.e("search", "icon warm-up failed", t);
        }
    }

    private final class ResultAdapter extends BaseAdapter {
        private final Drawable fallbackIcon = getDrawable(R.drawable.ic_search);

        @Override
        public int getCount() { return displayedResults.size(); }

        @Override
        public Object getItem(int position) { return displayedResults.get(position); }

        @Override
        public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(SpotlightActivity.this).inflate(R.layout.item_result, parent, false);
            }
            SearchItem item = displayedResults.get(position);
            Drawable icon = appIcon(SpotlightActivity.this, item);
            if (icon == null && item.iconResId != 0) {
                icon = getDrawable(item.iconResId);
            }
            ((ImageView) v.findViewById(R.id.item_icon)).setImageDrawable(icon != null ? icon : fallbackIcon);
            ((TextView) v.findViewById(R.id.item_title)).setText(item.title);
            ((TextView) v.findViewById(R.id.item_subtitle)).setText(item.subtitle);
            ((TextView) v.findViewById(R.id.item_badge)).setText(item.badge);

            boolean contactRow = "Contact".equals(item.badge) && item.contactPhone != null && !item.contactPhone.isEmpty();
            ImageView btnCall = v.findViewById(R.id.btn_call);
            btnCall.setVisibility(contactRow ? View.VISIBLE : View.GONE);
            if (contactRow) {
                btnCall.setContentDescription("Call " + item.title);
                btnCall.setOnClickListener(view -> callContact(item));
            }
            ImageView btnWa = v.findViewById(R.id.btn_whatsapp);
            Drawable waIcon = (contactRow && item.waDataId > 0) ? whatsAppIcon() : null;
            btnWa.setVisibility(waIcon != null ? View.VISIBLE : View.GONE);
            if (waIcon != null) {
                btnWa.setImageDrawable(waIcon);
                btnWa.setContentDescription("WhatsApp " + item.title);
                btnWa.setOnClickListener(view -> openWhatsAppChat(item));
            }
            // The buttons say what the row is; the badge would only crowd them.
            v.findViewById(R.id.item_badge).setVisibility(contactRow ? View.GONE : View.VISIBLE);

            ImageView btnRowAction = v.findViewById(R.id.btn_row_action);
            if ("App".equals(item.badge) && item.canUninstall && item.appPackage != null) {
                btnRowAction.setVisibility(View.VISIBLE);
                btnRowAction.setImageResource(R.drawable.ic_uninstall);
                btnRowAction.setContentDescription("Uninstall " + item.title);
                btnRowAction.setOnClickListener(view -> uninstallApp(item));
            } else if (("File".equals(item.badge) || "Recent".equals(item.badge) || "Folder".equals(item.badge))
                    && (item.filePath != null || item.mediaUri != null)) {
                btnRowAction.setVisibility(View.VISIBLE);
                btnRowAction.setImageResource(R.drawable.ic_delete);
                btnRowAction.setContentDescription("Delete " + item.title);
                btnRowAction.setOnClickListener(view -> confirmAndDelete(item));
            } else if ("Contact".equals(item.badge) && item.contactUri != null) {
                btnRowAction.setVisibility(View.VISIBLE);
                btnRowAction.setImageResource(R.drawable.ic_edit);
                btnRowAction.setContentDescription("Edit " + item.title);
                btnRowAction.setOnClickListener(view -> editContact(item));
            } else {
                btnRowAction.setVisibility(View.GONE);
                btnRowAction.setOnClickListener(null);
            }

            v.setOnClickListener(view -> {
                if ("...".equals(item.badge)) return;
                if (item.actionId != 0) {
                    executeDeviceAction(item.actionId);
                } else {
                    launchSearchItem(item);
                }
            });
            return v;
        }
    }
}
