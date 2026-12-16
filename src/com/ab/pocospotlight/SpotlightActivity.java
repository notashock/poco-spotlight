package com.ab.pocospotlight;

import static com.ab.pocospotlight.SearchMatcher.*;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.app.SearchManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.database.Cursor;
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
import android.provider.AlarmClock;
import android.provider.ContactsContract;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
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
import android.webkit.MimeTypeMap;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class SpotlightActivity extends Activity {

    private static final int REQ_CONTACTS = 101;
    private static final int REQ_MEDIA = 102;
    private static final int REQ_AUDIO = 103;
    private static final int MAX_RESULTS = 12;
    public static final String EXTRA_START_MIC = "com.ab.pocospotlight.EXTRA_START_MIC";
    public static final String EXTRA_ORIGIN_X = "com.ab.pocospotlight.EXTRA_ORIGIN_X";
    public static final String EXTRA_ORIGIN_Y = "com.ab.pocospotlight.EXTRA_ORIGIN_Y";
    public static final String EXTRA_UNLOCK_URI = "com.ab.pocospotlight.EXTRA_UNLOCK_URI";
    private static final String PREFS_NAME = "spotlight_prefs";
    private static final String KEY_RECENT_FOLDERS = "recent_folders";
    private static final String KEY_RECENT_ITEMS = "recent_items";
    private static final String KEY_LEARNED_HITS = "learned_hits";
    private static final String KEY_LEARNED_ASSOC = "learned_assoc";
    private static final String KEY_INAPP_TERMS = "learned_inapp_terms"; // "word=>package" -> picks
    private static volatile Map<String, Integer> sInAppTerms = null;
    private static final String KEY_PREFERRED_CHAT = "preferred_chat_number";
    private static final int MAX_RECENT_FOLDERS = 10;
    private static final int MAX_RECENT_ITEMS = 15;
    private static final int MAX_LEARNED_ENTRIES = 100;

    // Lightweight static app, recent, self-learning & query-result caches
    private static volatile List<AppEntry> sAppIndex = null;
    private static volatile List<AppEntry> sSearchableApps = null;
    private static volatile List<AppEntry> sMediaPlayApps = null;
    private static volatile List<ChatContactEntry> sChatContacts = null;
    private static volatile List<SettingEntry> sSettingIndex = null;
    private static volatile List<ActionEntry> sActionIndex = null;
    private static volatile List<String> sRecentFolders = null;
    private static volatile List<RecentEntry> sRecentItems = null;
    private static volatile Map<String, Integer> sLearnedHits = null;
    private static volatile Map<String, Integer> sLearnedAssoc = null;
    private static volatile Map<String, String> sPreferredChatNumber = null;
    private static volatile String sIdleInAppRecs = null;
    private static volatile Map<String, Integer> sIdleAppBoosts = null;
    private static volatile long sIdleLoadedAtMs = -1L;
    private static volatile boolean sPackagesDirty = false;
    private static volatile int sLastLauncherCount = -1;
    private static final LruCache<String, List<SearchItem>> sQueryCache = new LruCache<>(24);

    private static final ExecutorService IO_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "spotlight-io");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private static final class ChatContactEntry {
        final String displayName;
        final String displayNameLower;
        final String initials;
        final String phone;
        final String phoneDigits;
        final long whatsappDataId;
        final long contactId;

        ChatContactEntry(long contactId, String displayName, String phone, long whatsappDataId) {
            this.contactId = contactId;
            this.displayName = displayName;
            this.displayNameLower = displayName.toLowerCase(Locale.ROOT);
            this.initials = extractInitials(this.displayNameLower);
            this.phone = phone;
            this.phoneDigits = stripDigitsAndSpaces(phone);
            this.whatsappDataId = whatsappDataId;
        }
    }

    private static final class AppEntry {
        final String title;
        final String titleLower;
        final String initials;
        final String packageName;
        final Intent launchIntent;
        final boolean canUninstall;
        final String searchUrlTemplate;

        AppEntry(String title, String packageName, Intent launchIntent, boolean canUninstall) {
            this(title, packageName, launchIntent, canUninstall, null);
        }

        AppEntry(String title, String packageName, Intent launchIntent, boolean canUninstall, String searchUrlTemplate) {
            this.title = title;
            this.titleLower = title.toLowerCase(Locale.ROOT);
            this.initials = extractInitials(this.titleLower);
            this.packageName = packageName;
            this.launchIntent = launchIntent;
            this.canUninstall = canUninstall;
            this.searchUrlTemplate = searchUrlTemplate;
        }
    }

    private static final class ActionEntry {
        final String title;
        final String titleLower;
        final String subtitle;
        final String initials;
        final int actionId;

        ActionEntry(String title, String subtitle, int actionId) {
            this.title = title;
            this.titleLower = title.toLowerCase(Locale.ROOT);
            this.subtitle = subtitle;
            this.initials = extractInitials(this.titleLower);
            this.actionId = actionId;
        }
    }

    private static final class SettingEntry {
        final String title;
        final String titleLower;
        final String subtitle;
        final String subtitleLower;
        final String initials;
        final Intent intent;

        SettingEntry(String title, String subtitle, String action) {
            this.title = title;
            this.titleLower = title.toLowerCase(Locale.ROOT);
            this.subtitle = subtitle;
            this.subtitleLower = subtitle.toLowerCase(Locale.ROOT);
            this.initials = extractInitials(this.titleLower);
            this.intent = new Intent(action);
            this.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
    }

    private static final class RecentEntry {
        final String title;
        final String titleLower;
        final String initials;
        final String subtitle;
        final String badge;
        final String appPackage;
        final String folderKey;
        final String queryLower;
        final String intentUri;

        RecentEntry(String title, String subtitle, String badge, String appPackage,
                    String folderKey, String queryUsed, String intentUri) {
            this.title = title;
            this.titleLower = title.toLowerCase(Locale.ROOT);
            this.initials = extractInitials(this.titleLower);
            this.subtitle = subtitle != null ? subtitle : "";
            this.badge = badge != null ? badge : "";
            this.appPackage = appPackage;
            this.folderKey = folderKey;
            this.queryLower = queryUsed != null ? queryUsed.toLowerCase(Locale.ROOT) : "";
            this.intentUri = intentUri;
        }
    }

    private static final class SearchItem {
        String title;
        String subtitle;
        String badge;
        String appPackage; // Lazy-loaded via LruCache
        String folderKey;  // Non-null for storage files/folders
        String filePath;   // Local path for delete
        Uri mediaUri;      // MediaStore URI for delete
        Uri contactUri;    // Contact URI for edit
        String contactPhone; // Contact rows: this row's number (call button)
        long waDataId;       // Contact rows: WhatsApp profile row for this exact number, 0 if not on WhatsApp
        boolean isDirectory;
        boolean canUninstall;
        int actionId;      // Non-zero for built-in device functions
        int iconResId;
        Drawable icon;
        Intent intent;
        int score;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger querySeq = new AtomicInteger(0);
    private static final LruCache<String, Drawable> iconCache = new LruCache<>(64);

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
    private View mediaControlCard;
    private ImageView btnMediaPlayPause;
    private SeekBar mediaVolumeSeek;
    private TextView mediaVolumePct;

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
        mediaControlCard = findViewById(R.id.media_control_card);
        btnMediaPlayPause = findViewById(R.id.btn_media_play_pause);
        mediaVolumeSeek = findViewById(R.id.media_volume_seek);
        mediaVolumePct = findViewById(R.id.media_volume_pct);

        setupMediaControlsBar();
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

        ensureIndexesLoaded();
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
        try {
            if (getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            }
        } catch (Exception ignored) {
        }
    }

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
        listenForVolume(true);
        ensurePortraitMode();
        updatePermissionBanners();
        // Accessibility service also writes recent_items; reload so its entries show and aren't overwritten.
        sRecentItems = loadRecentItems();
        sQueryCache.evictAll();
        if (sChatContacts == null) {
            IO_EXECUTOR.execute(() -> buildMissingIndexes(getApplicationContext()));
        }
        refreshAppIndexesIfChanged();
        if (!waitingForPortrait) {
            focusKeyboard();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacks(portraitFallbackRunnable);
        QuickballService.releasePortraitLock();
        releaseMediaSession();
        listenForVolume(false);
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
            iconCache.evictAll();
            sQueryCache.evictAll();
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
            super.finish();
            overridePendingTransition(0, 0);
            return;
        }
        isClosing = true;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && searchInput != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
        float offsetY = 20f * getResources().getDisplayMetrics().density;
        animateDimTo(0, 90);
        spotlightPanel.animate().cancel();
        spotlightPanel.animate()
                .alpha(0f)
                .scaleX(0.94f)
                .scaleY(0.92f)
                .translationY(offsetY)
                .setDuration(90)
                .setInterpolator(new AccelerateInterpolator(1.8f))
                .withLayer()
                .withEndAction(() -> {
                    SpotlightActivity.super.finish();
                    overridePendingTransition(0, 0);
                })
                .start();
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
                if ((animation.getTypeMask() & android.view.WindowInsets.Type.ime()) == 0) return;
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
                if (!imeAnimating) return insets;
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
                root.setTranslationY(0f);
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
                    spotlightPanel.animate().cancel();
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

    private void playFastPopIn(Intent intent) {
        if (spotlightBackdrop == null || spotlightPanel == null) return;
        final float originX = intent != null ? intent.getFloatExtra(EXTRA_ORIGIN_X, Float.NaN) : Float.NaN;
        final float originY = intent != null ? intent.getFloatExtra(EXTRA_ORIGIN_Y, Float.NaN) : Float.NaN;
        final boolean fromQuickball = !Float.isNaN(originX) && !Float.isNaN(originY);
        final float offsetY = 20f * getResources().getDisplayMetrics().density;
        final long duration = fromQuickball ? 220 : 120;
        spotlightPanel.animate().cancel();
        spotlightPanel.setAlpha(0f); // hidden until the first post, so no frame of the old state shows
        animateDimTo(DIM_ALPHA, duration);
        spotlightPanel.post(() -> {
            int w = spotlightPanel.getWidth();
            int h = spotlightPanel.getHeight();
            if (fromQuickball) {
                // Grow out of the Quickball: pivot at its on-screen position, clamped into the panel.
                int[] loc = new int[2];
                spotlightPanel.getLocationOnScreen(loc);
                spotlightPanel.setPivotX(Math.max(0f, Math.min(w, originX - loc[0])));
                spotlightPanel.setPivotY(Math.max(0f, Math.min(h, originY - loc[1])));
                spotlightPanel.setScaleX(0.6f);
                spotlightPanel.setScaleY(0.6f);
                spotlightPanel.setTranslationY(0f);
            } else {
                spotlightPanel.setPivotX(w * 0.5f);
                spotlightPanel.setPivotY(h);
                spotlightPanel.setScaleX(0.94f);
                spotlightPanel.setScaleY(0.92f);
                spotlightPanel.setTranslationY(offsetY);
            }
            spotlightPanel.setAlpha(0f);
            spotlightPanel.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(duration)
                    .setInterpolator(new DecelerateInterpolator(2.0f))
                    .withLayer() // GPU layer for the fade: rows aren't redrawn every frame
                    .start();
        });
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

    private void prewarmSpeechRecognizer() {
        if (isClosing || speechRecognizer != null) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        try {
            ensureRecognizerCreated();
        } catch (Exception ignored) {
        }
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
                if (isOpenCommand(currentQuery)) {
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
            btnMic.setColorFilter(listening ? 0xFFE5A96D : 0xFFE8DDD3);
            btnMic.setAlpha(listening ? 1.0f : 0.85f);
        }
        if (searchInput != null) {
            searchInput.setHint(listening ? "Listening (on-device)..." : DEFAULT_HINT);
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
        boolean icon = isIconLaunch(intent);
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
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            // Denied: open the dialer with the number filled in instead of doing nothing.
            if (item != null) startCall(item, granted ? Intent.ACTION_CALL : Intent.ACTION_DIAL);
            return;
        }
        onQueryChanged(currentQuery);
    }

    private void updatePermissionBanners() {
        boolean hasContacts = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        contactsBanner.setVisibility(hasContacts ? View.GONE : View.VISIBLE);

        boolean hasFiles = (Build.VERSION.SDK_INT >= 30)
                ? Environment.isExternalStorageManager()
                : checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        filesBanner.setVisibility(hasFiles ? View.GONE : View.VISIBLE);
    }

    public static void invalidateAppIndexes() {
        sPackagesDirty = true;
        sQueryCache.evictAll();
    }

    private void refreshAppIndexesIfChanged() {
        IO_EXECUTOR.execute(() -> {
            PackageManager pm = getPackageManager();
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            int count = pm.queryIntentActivities(mainIntent, 0).size();
            if (sPackagesDirty || sAppIndex == null || (sLastLauncherCount >= 0 && count != sLastLauncherCount)) {
                sPackagesDirty = false;
                sLastLauncherCount = count;
                sAppIndex = buildAppIndexStatic(this);
                sSearchableApps = buildSearchableAppsStatic(this);
                sMediaPlayApps = buildMediaPlayAppsStatic(this);
                sQueryCache.evictAll();
                mainHandler.post(() -> onQueryChanged(currentQuery));
            } else if (sLastLauncherCount < 0) {
                sLastLauncherCount = count;
            }
        });
    }

    public static void prewarmIndexes(Context appCtx) {
        final Context ctx = appCtx.getApplicationContext();
        IO_EXECUTOR.execute(() -> {
            if (sRecentFolders == null) sRecentFolders = loadRecentFoldersStatic(ctx);
            if (sRecentItems == null) sRecentItems = loadRecentItemsStatic(ctx);
            if (sLearnedHits == null) sLearnedHits = loadCountMapStatic(ctx, KEY_LEARNED_HITS);
            if (sLearnedAssoc == null) sLearnedAssoc = loadCountMapStatic(ctx, KEY_LEARNED_ASSOC);
            if (sPreferredChatNumber == null) sPreferredChatNumber = loadStringMapStatic(ctx, KEY_PREFERRED_CHAT);
            loadIdleLayerIfUpdated(ctx);
            if (sActionIndex == null) sActionIndex = buildActionIndexStatic();
            buildMissingIndexes(ctx);
        });
    }

    // One lock so the app prewarm and the activity never build the same index twice in parallel.
    private static synchronized void buildMissingIndexes(Context ctx) {
        if (sSettingIndex == null) sSettingIndex = buildSettingShortcutsStatic(ctx.getPackageManager());
        if (sAppIndex == null) sAppIndex = buildAppIndexStatic(ctx);
        if (sSearchableApps == null) sSearchableApps = buildSearchableAppsStatic(ctx);
        if (sMediaPlayApps == null) sMediaPlayApps = buildMediaPlayAppsStatic(ctx);
        if (sChatContacts == null) sChatContacts = buildChatContactsStatic(ctx);
    }

    /** Called when the contacts database changes; the list is rebuilt on the next resume. */
    public static void invalidateChatContacts() {
        sChatContacts = null;
    }

    private void ensureIndexesLoaded() {
        if (sRecentFolders == null) sRecentFolders = loadRecentFoldersStatic(this);
        if (sRecentItems == null) sRecentItems = loadRecentItemsStatic(this);
        if (sLearnedHits == null) sLearnedHits = loadCountMapStatic(this, KEY_LEARNED_HITS);
        if (sLearnedAssoc == null) sLearnedAssoc = loadCountMapStatic(this, KEY_LEARNED_ASSOC);
        if (sPreferredChatNumber == null) sPreferredChatNumber = loadStringMapStatic(this, KEY_PREFERRED_CHAT);
        loadIdleLayerIfUpdated(this);
        if (sActionIndex == null) sActionIndex = buildActionIndexStatic();
        if (sSettingIndex == null || sAppIndex == null || sSearchableApps == null
                || sMediaPlayApps == null || sChatContacts == null) {
            IO_EXECUTOR.execute(() -> {
                buildMissingIndexes(getApplicationContext());
                mainHandler.post(() -> onQueryChanged(currentQuery));
            });
        }
    }

    private static List<AppEntry> buildSearchableAppsStatic(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        String selfPkg = ctx.getPackageName();
        Set<String> seenPkgs = new HashSet<>();
        List<AppEntry> list = new ArrayList<>();

        // Search links checked on a real phone to open the app's results for the query. Dropped because
        // the app ignores the query or can't open the link: Apple Music, Myntra, BigBasket, Zomato,
        // Instamart, Netflix, Prime Video.
        String[][] urlTargets = new String[][]{
                {"com.google.android.youtube", "https://www.youtube.com/results?search_query=%s"},
                {"com.google.android.apps.youtube.music", "https://music.youtube.com/search?q=%s"},
                {"com.android.vending", "market://search?q=%s"},
                {"in.amazon.mShop.android.shopping", "https://www.amazon.in/s?k=%s"},
                {"com.amazon.mShop.android.shopping", "https://www.amazon.com/s?k=%s"},
                {"com.flipkart.android", "https://www.flipkart.com/search?q=%s"},
                {"com.meesho.supply", "https://www.meesho.com/search?q=%s"},
                {"com.ril.ajio", "https://www.ajio.com/search/?text=%s"},
                {"com.fsn.nds", "https://www.nykaa.com/search/result/?q=%s"},
                {"com.grofers.customerapp", "https://blinkit.com/s/?q=%s"},
                {"com.zeptoconsumerapp", "https://www.zeptonow.com/search?query=%s"},
                {"com.jpl.jiomart", "https://www.jiomart.com/search/%s"},
                {"in.swiggy.android", "https://www.swiggy.com/search?query=%s"},
                {"com.tatacliq", "https://www.tatacliq.com/search/?searchCategory=all&text=%s"},
                {"com.reddit.frontpage", "https://www.reddit.com/search/?q=%s"},
                {"com.linkedin.android", "https://www.linkedin.com/search/results/all/?keywords=%s"}
        };
        for (String[] target : urlTargets) {
            String pkg = target[0];
            String urlTemplate = target[1];
            if (seenPkgs.contains(pkg)) continue;
            if (pm.getLaunchIntentForPackage(pkg) == null) continue;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                String label = pm.getApplicationLabel(ai).toString();
                if (!label.isEmpty()) {
                    seenPkgs.add(pkg);
                    list.add(new AppEntry(label, pkg, null, false, urlTemplate));
                }
            } catch (Exception ignored) {
            }
        }

        Intent searchIntent = new Intent(Intent.ACTION_SEARCH);
        List<ResolveInfo> infos = pm.queryIntentActivities(searchIntent, 0);
        for (ResolveInfo info : infos) {
            if (info.activityInfo == null) continue;
            String pkg = info.activityInfo.packageName;
            if (selfPkg.equals(pkg)
                    || "com.google.android.googlequicksearchbox".equals(pkg)
                    || pkg.contains("ctsshim")
                    || "com.google.android.gms".equals(pkg)
                    || "com.android.updater".equals(pkg)
                    || "com.xiaomi.account".equals(pkg)
                    || "com.miui.cloudservice".equals(pkg)) continue;
            // Settings/help screens also register for SEARCH; aiming at one exact activity avoids a chooser.
            String cls = info.activityInfo.name;
            if (cls.contains("Preference") || cls.contains("Settings") || cls.contains("Help")) continue;
            if (!seenPkgs.add(pkg)) continue;
            String label = info.loadLabel(pm).toString();
            if (label.isEmpty()) continue;
            Intent i = new Intent(Intent.ACTION_SEARCH);
            i.setClassName(pkg, cls);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            list.add(new AppEntry(label, pkg, i, false));
        }

        list.sort((a, b) -> Integer.compare(searchablePriority(a.packageName), searchablePriority(b.packageName)));
        return list;
    }

    private static int searchablePriority(String pkg) {
        if (pkg.contains("youtube.music") || pkg.contains("apple.android.music") || pkg.contains("spotify")) return 0;
        if (pkg.contains("amazon") || pkg.contains("flipkart") || pkg.contains("meesho")
                || pkg.contains("myntra") || pkg.contains("bigbasket") || pkg.contains("grofers")
                || pkg.contains("zepto") || pkg.contains("ajio") || pkg.contains("fsn.nds")
                || pkg.contains("jiomart") || pkg.contains("swiggy") || pkg.contains("zomato")
                || pkg.contains("tatacliq") || pkg.contains("youtube")) return 1;
        if (pkg.equals("com.android.vending") || pkg.contains("netflix") || pkg.contains("avod")) return 2;
        if (pkg.contains("reddit") || pkg.contains("linkedin") || pkg.contains("docs")) return 3;
        return 10;
    }

    private static List<AppEntry> buildMediaPlayAppsStatic(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Intent mediaIntent = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
        List<ResolveInfo> infos = pm.queryIntentActivities(mediaIntent, 0);
        String selfPkg = ctx.getPackageName();
        Set<String> seenPkgs = new HashSet<>();
        List<AppEntry> list = new ArrayList<>();
        for (ResolveInfo info : infos) {
            if (info.activityInfo == null) continue;
            String pkg = info.activityInfo.packageName;
            if (selfPkg.equals(pkg) || !seenPkgs.add(pkg)) continue;
            String label = info.loadLabel(pm).toString();
            if (label.isEmpty()) continue;
            Intent i = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
            i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            list.add(new AppEntry(label, pkg, i, false));
        }
        list.sort((a, b) -> Integer.compare(searchablePriority(a.packageName), searchablePriority(b.packageName)));
        return list;
    }

    private static List<AppEntry> buildAppIndexStatic(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(mainIntent, 0);
        String selfPkg = ctx.getPackageName();
        Set<String> seenComponents = new HashSet<>();
        List<AppEntry> list = new ArrayList<>(infos.size());
        for (ResolveInfo info : infos) {
            String pkg = info.activityInfo.packageName;
            String cls = info.activityInfo.name;
            // One entry per launcher icon, not per package: Phone and Contacts share com.android.contacts.
            if (selfPkg.equals(pkg) || !seenComponents.add(pkg + "/" + cls)) continue;
            Intent launch = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(pkg, cls);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            int flags = info.activityInfo.applicationInfo.flags;
            boolean canUninstall = (flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            list.add(new AppEntry(info.loadLabel(pm).toString(), pkg, launch, canUninstall));
        }
        Collections.sort(list, Comparator.comparing(a -> a.titleLower));
        return list;
    }

    private static final int ACT_VOL_UP = 1;
    private static final int ACT_VOL_DOWN = 2;
    private static final int ACT_MUTE = 3;
    private static final int ACT_UNMUTE = 4;
    private static final int ACT_TORCH_ON = 5;
    private static final int ACT_TORCH_OFF = 6;
    private static final int ACT_SCREENSHOT = 7;
    private static final int ACT_LOCK = 8;
    private static final int ACT_NOTIFS = 9;
    private static final int ACT_QUICK_SETTINGS = 10;
    private static final int ACT_PAYZAPP_GUARD = 15;
    private static final int ACT_OPTIMIZER_LOGS = 16;
    private static final int ACT_QUICKBALL = 17;

    private static List<ActionEntry> buildActionIndexStatic() {
        List<ActionEntry> list = new ArrayList<>(13);
        list.add(new ActionEntry("Volume Up", "Increase media volume", ACT_VOL_UP));
        list.add(new ActionEntry("Volume Down", "Decrease media volume", ACT_VOL_DOWN));
        list.add(new ActionEntry("Mute Volume", "Mute media audio", ACT_MUTE));
        list.add(new ActionEntry("Unmute Volume", "Restore media audio", ACT_UNMUTE));
        list.add(new ActionEntry("Flashlight On", "Turn on camera torch", ACT_TORCH_ON));
        list.add(new ActionEntry("Flashlight Off", "Turn off camera torch", ACT_TORCH_OFF));
        list.add(new ActionEntry("Take Screenshot", "Capture current screen", ACT_SCREENSHOT));
        list.add(new ActionEntry("Lock Screen", "Turn off screen & lock", ACT_LOCK));
        list.add(new ActionEntry("Notifications", "Pull down notification shade", ACT_NOTIFS));
        list.add(new ActionEntry("Quick Settings", "Open control center tiles", ACT_QUICK_SETTINGS));
        list.add(new ActionEntry("PayZapp Pixelboard Guard", "Auto-disable Pixelboard in PayZapp (toggle)", ACT_PAYZAPP_GUARD));
        list.add(new ActionEntry("Optimizer Logs", "View idle self-cleaner & LLM logs", ACT_OPTIMIZER_LOGS));
        list.add(new ActionEntry("Quickball", "Floating edge button for 1-tap Spotlight (toggle)", ACT_QUICKBALL));
        return list;
    }

    private static List<ChatContactEntry> buildChatContactsStatic(Context ctx) {
        List<ChatContactEntry> list = new ArrayList<>();
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return list;
        }
        ContentResolver cr = ctx.getContentResolver();
        Map<Long, String> namesByContactId = new java.util.LinkedHashMap<>();
        Map<Long, List<String>> phonesByContactId = new HashMap<>();
        try (Cursor c = cr.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                },
                null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    long contactId = c.getLong(0);
                    String name = c.getString(1);
                    String phone = c.getString(2);
                    if (name != null && !name.isEmpty()) {
                        namesByContactId.putIfAbsent(contactId, name.trim());
                    }
                    if (phone != null && !phone.trim().isEmpty()) {
                        String trimmedPhone = phone.trim();
                        String norm = normalizePhoneTail(trimmedPhone);
                        List<String> listForContact = phonesByContactId.computeIfAbsent(contactId, k -> new ArrayList<>());
                        boolean dup = false;
                        for (int i = 0; i < listForContact.size(); i++) {
                            if (normalizePhoneTail(listForContact.get(i)).equals(norm)) {
                                // Prefer the version with country code '+' if one has it
                                if (trimmedPhone.startsWith("+") && !listForContact.get(i).startsWith("+")) {
                                    listForContact.set(i, trimmedPhone);
                                }
                                dup = true;
                                break;
                            }
                        }
                        if (!dup) {
                            listForContact.add(trimmedPhone);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // Match WhatsApp profile rows by CONTACT_ID and phone digits
        Map<Long, Map<String, Long>> waDataByContactAndTail = new HashMap<>();
        Map<Long, Map<String, String>> waNumByContactAndTail = new HashMap<>();
        try (Cursor c = cr.query(
                ContactsContract.Data.CONTENT_URI,
                new String[]{
                        ContactsContract.Data._ID,
                        ContactsContract.Data.CONTACT_ID,
                        ContactsContract.Data.DISPLAY_NAME,
                        ContactsContract.Data.DATA1
                },
                ContactsContract.Data.MIMETYPE + " = ?",
                new String[]{"vnd.android.cursor.item/vnd.com.whatsapp.profile"},
                null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    long dataId = c.getLong(0);
                    long contactId = c.getLong(1);
                    String name = c.getString(2);
                    String data1 = c.getString(3);
                    if (name != null && !name.isEmpty()) {
                        namesByContactId.putIfAbsent(contactId, name.trim());
                    }
                    String waNum = "";
                    if (data1 != null) {
                        int at = data1.indexOf('@');
                        waNum = (at > 0) ? data1.substring(0, at) : data1;
                    }
                    String tail = normalizePhoneTail(waNum);
                    if (!tail.isEmpty()) {
                        waDataByContactAndTail.computeIfAbsent(contactId, k -> new HashMap<>()).putIfAbsent(tail, dataId);
                        waNumByContactAndTail.computeIfAbsent(contactId, k -> new HashMap<>()).putIfAbsent(tail, waNum);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        for (Map.Entry<Long, String> entry : namesByContactId.entrySet()) {
            long contactId = entry.getKey();
            String name = entry.getValue();
            List<String> phones = phonesByContactId.get(contactId);
            Map<String, Long> waMap = waDataByContactAndTail.get(contactId);
            Map<String, String> waNumMap = waNumByContactAndTail.get(contactId);
            Set<String> emittedTails = new HashSet<>();
            if (phones != null) {
                for (String ph : phones) {
                    String tail = normalizePhoneTail(ph);
                    emittedTails.add(tail);
                    long waId = (waMap != null && waMap.containsKey(tail)) ? waMap.get(tail) : -1L;
                    list.add(new ChatContactEntry(contactId, name, ph, waId));
                }
            }
            if (waMap != null) {
                for (Map.Entry<String, Long> we : waMap.entrySet()) {
                    if (emittedTails.add(we.getKey())) {
                        String waNum = (waNumMap != null) ? waNumMap.get(we.getKey()) : we.getKey();
                        list.add(new ChatContactEntry(contactId, name, waNum, we.getValue()));
                    }
                }
            }
        }
        return list;
    }

    private static String normalizePhoneTail(String phone) {
        if (phone == null) return "";
        String d = phone.replaceAll("[^0-9]", "");
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    private static List<SettingEntry> buildSettingShortcutsStatic(PackageManager pm) {
        List<SettingEntry> list = new ArrayList<>(56);

        // Connectivity & Network
        addVerifiedSetting(pm, list, "Wi-Fi", "Wireless network & saved networks", Settings.ACTION_WIFI_SETTINGS);
        addVerifiedSetting(pm, list, "Bluetooth", "Paired devices & audio", Settings.ACTION_BLUETOOTH_SETTINGS);
        addVerifiedSetting(pm, list, "Airplane Mode", "Wireless & network radios", Settings.ACTION_AIRPLANE_MODE_SETTINGS);
        addVerifiedSetting(pm, list, "Mobile Network & SIM", "SIM cards, 5G, roaming", Settings.ACTION_NETWORK_OPERATOR_SETTINGS);
        addVerifiedSetting(pm, list, "APN & Access Points", "Carrier APN settings", Settings.ACTION_APN_SETTINGS);
        addVerifiedSetting(pm, list, "Data Usage", "Mobile & Wi-Fi data stats", "android.settings.DATA_USAGE_SETTINGS");
        addVerifiedSetting(pm, list, "Data Saver", "Restrict background data", "android.settings.DATA_SAVER_SETTINGS");
        addVerifiedSetting(pm, list, "VPN", "VPN profiles & private connections", Settings.ACTION_VPN_SETTINGS);
        addVerifiedSetting(pm, list, "Hotspot & Tethering", "Portable hotspot & USB tethering", "android.settings.TETHER_SETTINGS");
        addVerifiedSetting(pm, list, "NFC & Contactless", "NFC payments & Android Beam", Settings.ACTION_NFC_SETTINGS);
        addVerifiedSetting(pm, list, "Cast & Wireless Display", "Screen mirroring", Settings.ACTION_CAST_SETTINGS);
        addVerifiedSetting(pm, list, "Wireless & Private DNS", "Network & internet", Settings.ACTION_WIRELESS_SETTINGS);

        // Display & Appearance
        addVerifiedSetting(pm, list, "Display & Brightness", "Refresh rate 120hz 60hz reading mode font screen", Settings.ACTION_DISPLAY_SETTINGS);
        addVerifiedSetting(pm, list, "Dark Mode", "Dark theme night mode schedule", "android.settings.DARK_THEME_SETTINGS");
        addVerifiedSetting(pm, list, "Adaptive Brightness", "Auto brightness screen level", "android.settings.ADAPTIVE_BRIGHTNESS_SETTINGS");
        addVerifiedSetting(pm, list, "Auto-Rotate Screen", "Screen orientation rotation portrait landscape", "android.settings.AUTO_ROTATE_SETTINGS");
        addVerifiedSetting(pm, list, "Always-On Display", "AOD daydream ambient screen saver", Settings.ACTION_DREAM_SETTINGS);
        addVerifiedSetting(pm, list, "Home Screen & Launcher", "Default launcher poco home layout", Settings.ACTION_HOME_SETTINGS);

        // Sound, Notifications & DND
        addVerifiedSetting(pm, list, "Sound & Vibration", "Volume ringtone haptics media alarm", Settings.ACTION_SOUND_SETTINGS);
        addVerifiedSetting(pm, list, "Do Not Disturb", "DND zen mode silence rules", "android.settings.ZEN_MODE_SETTINGS");
        addVerifiedSetting(pm, list, "App Notifications", "Notification badges alerts channels", Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS);
        addVerifiedSetting(pm, list, "Notification Access", "Notification listeners", Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);

        // Battery & Storage
        addVerifiedSetting(pm, list, "Battery", "Power usage charging stats", Intent.ACTION_POWER_USAGE_SUMMARY);
        addVerifiedSetting(pm, list, "Battery Saver", "Power saving ultra mode", Settings.ACTION_BATTERY_SAVER_SETTINGS);
        addVerifiedSetting(pm, list, "Battery Optimization", "Unrestricted background apps", Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        addVerifiedSetting(pm, list, "Storage", "Internal storage space cleaner files", Settings.ACTION_INTERNAL_STORAGE_SETTINGS);

        // Apps & Permissions
        addVerifiedSetting(pm, list, "Apps", "Installed applications permissions", Settings.ACTION_APPLICATION_SETTINGS);
        addVerifiedSetting(pm, list, "Manage All Apps", "App info clear cache uninstall storage", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS);
        addVerifiedSetting(pm, list, "Default Apps", "Default browser dialer assistant launcher", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS);
        addVerifiedSetting(pm, list, "Cloned Apps / Dual Apps", "Dual app instances parallel", "android.settings.MANAGE_CLONED_APPS_SETTINGS");
        addVerifiedSetting(pm, list, "Display Over Other Apps", "Overlay floating window permission", Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
        addVerifiedSetting(pm, list, "Install Unknown Apps", "Sideload APK permissions", Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
        addVerifiedSetting(pm, list, "All Files Access", "Storage manager permissions", Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
        addVerifiedSetting(pm, list, "Usage Access", "Apps with usage data access", Settings.ACTION_USAGE_ACCESS_SETTINGS);
        addVerifiedSetting(pm, list, "Modify System Settings", "Write system settings access", Settings.ACTION_MANAGE_WRITE_SETTINGS);

        // Security, Biometrics & Privacy
        addVerifiedSetting(pm, list, "Security & Privacy", "Lock screen encryption biometrics", Settings.ACTION_SECURITY_SETTINGS);
        addVerifiedSetting(pm, list, "Privacy", "Permissions privacy dashboard", Settings.ACTION_PRIVACY_SETTINGS);
        addVerifiedSetting(pm, list, "Lock Screen", "Screen lock PIN password pattern sleep", "android.settings.LOCK_SCREEN_SETTINGS");
        addVerifiedSetting(pm, list, "Fingerprint", "Fingerprint unlock enrolled fingers", "android.settings.FINGERPRINT_SETTINGS");
        addVerifiedSetting(pm, list, "Face Unlock", "Face recognition settings", "android.settings.FACE_SETTINGS");
        addVerifiedSetting(pm, list, "Location & GPS", "App location access GPS", Settings.ACTION_LOCATION_SOURCE_SETTINGS);

        // System, Accessibility & Accounts
        addVerifiedSetting(pm, list, "Accessibility", "TalkBack display size captions downloaded apps", Settings.ACTION_ACCESSIBILITY_SETTINGS);
        addVerifiedSetting(pm, list, "Color & Motion", "Color correction remove animations", "android.settings.ACCESSIBILITY_COLOR_MOTION_SETTINGS");
        addVerifiedSetting(pm, list, "Color Inversion", "Invert display colors", "android.settings.COLOR_INVERSION_SETTINGS");
        addVerifiedSetting(pm, list, "One-Handed Mode", "One-handed gesture settings", "android.settings.action.ONE_HANDED_SETTINGS");
        addVerifiedSetting(pm, list, "Languages & Input", "Keyboard gboard spell checker", Settings.ACTION_INPUT_METHOD_SETTINGS);
        addVerifiedSetting(pm, list, "Locale & Languages", "App system languages", Settings.ACTION_LOCALE_SETTINGS);
        addVerifiedSetting(pm, list, "Date & Time", "Time zone 24-hour format", Settings.ACTION_DATE_SETTINGS);
        addVerifiedSetting(pm, list, "Accounts & Sync", "Google Xiaomi auto-sync", Settings.ACTION_SYNC_SETTINGS);
        addVerifiedSetting(pm, list, "Add Account", "Sign in to a new account", "android.settings.ADD_ACCOUNT_SETTINGS");
        addVerifiedSetting(pm, list, "Backup & Reset", "Factory reset backup", Settings.ACTION_PRIVACY_SETTINGS);
        addVerifiedSetting(pm, list, "Printing", "Print services", Settings.ACTION_PRINT_SETTINGS);
        addVerifiedSetting(pm, list, "Device Name", "Rename your phone", "android.settings.DEVICE_NAME_EDIT");
        addVerifiedSetting(pm, list, "About Phone", "HyperOS MIUI version specs IMEI system update", Settings.ACTION_DEVICE_INFO_SETTINGS);
        addVerifiedSetting(pm, list, "Developer Options", "USB debugging adb oem unlock animation scales", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        addVerifiedSetting(pm, list, "System Settings", "All device settings", Settings.ACTION_SETTINGS);
        addVerifiedSetting(pm, list, "Clock & Alarms", "Alarms, timer & stopwatch", AlarmClock.ACTION_SHOW_ALARMS);

        return list;
    }

    private static void addVerifiedSetting(PackageManager pm, List<SettingEntry> list, String title, String subtitle, String action) {
        Intent test = new Intent(action);
        if (pm.resolveActivity(test, 0) != null) {
            list.add(new SettingEntry(title, subtitle, action));
        }
    }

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
        if (mediaControlCard != null) {
            mediaControlCard.setVisibility(View.GONE);
        }

        final boolean openCmd = isOpenCommand(rawQuery);
        final String query = openCmd ? stripOpenPrefix(rawQuery) : rawQuery;
        if (query.isEmpty()) {
            isFetchingIo = false;
            displayedResults.clear();
            resultsList.setVisibility(View.GONE);
            googleFallbackCard.setVisibility(View.GONE);
            adapter.notifyDataSetChanged();
            return;
        }

        // Stage 1 (0 ms, instant on UI thread): Cache check -> Play/Chat cmd + Math + Apps + Actions + Settings + Recent
        String qLower = query.toLowerCase(Locale.ROOT);
        List<String> qVariants = expandNumberVariants(qLower);

        if (openCmd) {
            List<AppEntry> apps = sAppIndex;
            if (apps != null) {
                for (AppEntry app : apps) {
                    int s = scoreMatchVariants(app.titleLower, app.initials, qVariants);
                    if (s >= 0) {
                        SearchItem item = new SearchItem();
                        item.title = app.title;
                        item.subtitle = "Application";
                        item.badge = "App";
                        item.appPackage = app.packageName;
                        item.canUninstall = app.canUninstall;
                        item.intent = app.launchIntent;
                        int learned = getLearnedBoost(qLower, app.titleLower, "App") + getIdleAppBoost(app.titleLower);
                        // Exact name ("phone" -> Phone) always wins over learned favourites like PhonePe.
                        item.score = app.titleLower.equals(qLower) ? 0 : computeRankScore(s, 100, learned);
                        inMemoryResults.add(item);
                    }
                }
            }
            isFetchingIo = false;
            rebuildAndRender(query);
            return;
        }

        if (tryAddSlashAppSearch(rawQuery)) {
            isFetchingIo = false;
            rebuildAndRender(query);
            return;
        }

        tryAddPlayCommandResults(rawQuery);
        tryAddConversationResults(rawQuery, qLower);

        List<SearchItem> cached = sQueryCache.get(qLower);
        if (cached != null) {
            inMemoryResults.addAll(cached);
        } else {
            Set<String> seenKeys = new HashSet<>();

            String mathResult = tryEvalMath(query);
            if (mathResult != null) {
                SearchItem calc = new SearchItem();
                calc.title = "= " + mathResult;
                calc.subtitle = query;
                calc.badge = "Calc";
                calc.iconResId = R.drawable.ic_calc;
                calc.score = 0;
                inMemoryResults.add(calc);
            }

            // 1. TOP PRIORITY: Apps (categoryWeight = 100)
            List<AppEntry> apps = sAppIndex;
            if (apps != null) {
                for (AppEntry app : apps) {
                    int s = scoreMatchVariants(app.titleLower, app.initials, qVariants);
                    if (s >= 0) {
                        SearchItem item = new SearchItem();
                        item.title = app.title;
                        item.subtitle = "Application";
                        item.badge = "App";
                        item.appPackage = app.packageName;
                        item.canUninstall = app.canUninstall;
                        item.intent = app.launchIntent;
                        int learned = getLearnedBoost(qLower, app.titleLower, "App") + getIdleAppBoost(app.titleLower);
                        // Exact name ("phone" -> Phone) always wins over learned favourites like PhonePe.
                        item.score = app.titleLower.equals(qLower) ? 0 : computeRankScore(s, 100, learned);
                        inMemoryResults.add(item);
                        seenKeys.add(app.packageName + "|App");
                    }
                }
            }

            // 1b. BUILT-IN DEVICE FUNCTIONS (Volume, Flashlight, Screenshot, Lock, etc. - categoryWeight = 150)
            List<ActionEntry> actions = sActionIndex;
            if (actions != null) {
                for (ActionEntry act : actions) {
                    int s = scoreMatchVariants(act.titleLower, act.initials, qVariants);
                    if (s >= 0) {
                        SearchItem item = new SearchItem();
                        item.title = act.title;
                        item.subtitle = act.subtitle;
                        item.badge = "Action";
                        item.actionId = act.actionId;
                        item.iconResId = R.drawable.ic_action;
                        int learned = getLearnedBoost(qLower, act.titleLower, "Action");
                        item.score = computeRankScore(s, 150, learned);
                        inMemoryResults.add(item);
                    }
                }
            }

            // 2. SETTINGS (categoryWeight = 300; Contacts sit at 200 in Stage 2)
            List<SettingEntry> settings = sSettingIndex;
            if (settings != null) {
                for (SettingEntry st : settings) {
                    if (seenKeys.contains(st.titleLower + "|Setting")) continue;
                    int s = scoreMatchVariants(st.titleLower, st.initials, qVariants);
                    if (s < 0) {
                        int subScore = scoreMatchVariants(st.subtitleLower, "", qVariants);
                        if (subScore >= 0) s = 1 + Math.min(2, subScore);
                    }
                    if (s >= 0) {
                        SearchItem item = new SearchItem();
                        item.title = st.title;
                        item.subtitle = st.subtitle;
                        item.badge = "Setting";
                        item.iconResId = R.drawable.ic_setting;
                        item.intent = st.intent;
                        int learned = getLearnedBoost(qLower, st.titleLower, "Setting");
                        item.score = computeRankScore(s, 300, learned);
                        inMemoryResults.add(item);
                        seenKeys.add(st.titleLower + "|Setting");
                    }
                }
            }

            // 3. RECENTLY OPENED NON-APP ITEMS (400+ for recent files/things)
            List<RecentEntry> recents = sRecentItems;
            if (recents != null) {
                for (int i = 0; i < recents.size(); i++) {
                    RecentEntry r = recents.get(i);
                    if (seenKeys.contains(r.titleLower + "|" + r.badge)) continue;
                    int s = scoreMatchVariants(r.titleLower, r.initials, qVariants);
                    if (s < 0 && !r.queryLower.isEmpty()) {
                        s = scoreMatchVariants(r.queryLower, "", qVariants);
                    }
                    if (s >= 0) {
                        try {
                            Intent intent = Intent.parseUri(r.intentUri, Intent.URI_INTENT_SCHEME);
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            SearchItem item = new SearchItem();
                            item.title = r.title;
                            item.subtitle = r.subtitle;
                            item.badge = r.badge.isEmpty() ? "Recent" : r.badge;
                            item.appPackage = r.appPackage;
                            item.folderKey = r.folderKey;
                            item.iconResId = pickIconForRecent(r.badge, r.title);
                            item.intent = intent;
                            int learned = getLearnedBoost(qLower, r.titleLower, item.badge);
                            int catWeight = "Contact".equals(item.badge) ? 200 : (400 + i * 5);
                            item.score = computeRankScore(s, catWeight, learned);
                            inMemoryResults.add(item);
                            seenKeys.add(r.titleLower + "|" + item.badge);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }

            if (!inMemoryResults.isEmpty() && sAppIndex != null && sSettingIndex != null) {
                sQueryCache.put(qLower, new ArrayList<>(inMemoryResults));
            }
        }

        final boolean hasContactsPerm = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        List<ChatContactEntry> memContacts = sChatContacts;
        if (hasContactsPerm && memContacts != null) {
            contactResults.addAll(searchContactsInMemory(memContacts, query, qLower, qVariants, 6));
        }
        final boolean searchContacts = hasContactsPerm && memContacts == null;
        // One letter matches half the storage and the in-memory results already cover it.
        final boolean searchFiles = query.trim().length() >= 2;
        isFetchingIo = (searchContacts || searchFiles) && inMemoryResults.isEmpty() && contactResults.isEmpty();
        rebuildAndRender(query);

        // Stage 2 (Storage Files, plus Contacts from the DB only while the memory list is still loading)
        if (!searchContacts && !searchFiles) return;
        final AtomicInteger remainingTasks = new AtomicInteger((searchContacts ? 1 : 0) + (searchFiles ? 1 : 0));
        final android.os.CancellationSignal cancel = searchFiles ? new android.os.CancellationSignal() : null;
        fileQueryCancel = cancel;

        pendingIoTask = () -> {
            if (seq != querySeq.get()) return;
            if (searchContacts) {
                IO_EXECUTOR.execute(() -> {
                    if (seq != querySeq.get()) return;
                    List<SearchItem> contacts = queryContacts(query, qLower, qVariants, 6);
                    mainHandler.post(() -> {
                        if (seq != querySeq.get()) return;
                        contactResults.clear();
                        contactResults.addAll(contacts);
                        if (remainingTasks.decrementAndGet() == 0) {
                            isFetchingIo = false;
                            rebuildAndRender(query);
                        }
                    });
                });
            }
            if (!searchFiles) return;
            IO_EXECUTOR.execute(() -> {
                if (seq != querySeq.get()) return;
                List<SearchItem> files = queryStorageFiles(query, qLower, qVariants, 6, cancel);
                mainHandler.post(() -> {
                    if (seq != querySeq.get()) return;
                    fileResults.clear();
                    fileResults.addAll(files);
                    if (remainingTasks.decrementAndGet() == 0) {
                        isFetchingIo = false;
                        rebuildAndRender(query);
                    }
                });
            });
        };
        mainHandler.postDelayed(pendingIoTask, 60);
    }

    private void showEmptySuggestions() {
        List<SearchItem> suggestions = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> seenAppPkgs = new HashSet<>();
        Map<String, Integer> hits = sLearnedHits;

        final int maxSuggestions = 6;
        int appCount = 0;
        List<AppEntry> apps = sAppIndex;
        // Apps usually opened at this hour lead; the rest follow by overall use.
        List<String> nowApps = TimeOfDayUsage.top(TimeOfDayUsage.parse(getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .getString(TimeOfDayUsage.PREF_KEY, "")),
                java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), maxSuggestions,
                java.util.Collections.singleton(getPackageName()));
        if (apps == null || apps.isEmpty()) {
            // Cold start: the full app list is still loading. Fill from the hour's apps directly
            // (a few package lookups) so the list doesn't grow from 3 rows to 6 a moment later.
            PackageManager pm = getPackageManager();
            for (String pkg : nowApps) {
                if (appCount >= maxSuggestions) break;
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch == null || !seenAppPkgs.add(pkg)) continue;
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                SearchItem item = new SearchItem();
                try {
                    item.title = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
                } catch (Exception e) {
                    continue;
                }
                item.subtitle = "Suggested app";
                item.badge = "Suggested";
                item.appPackage = pkg;
                item.intent = launch;
                item.score = appCount;
                suggestions.add(item);
                appCount++;
            }
        } else {
            List<AppEntry> rankedApps = new ArrayList<>(apps);
            rankedApps.sort((a, b) -> {
                int ta = nowApps.indexOf(a.packageName), tb = nowApps.indexOf(b.packageName);
                if (ta != tb) return Integer.compare(ta < 0 ? Integer.MAX_VALUE : ta, tb < 0 ? Integer.MAX_VALUE : tb);
                int ca = ((hits != null && hits.containsKey(a.titleLower + "|App"))
                        ? hits.get(a.titleLower + "|App") : 0) + getIdleAppBoost(a.titleLower);
                int cb = ((hits != null && hits.containsKey(b.titleLower + "|App"))
                        ? hits.get(b.titleLower + "|App") : 0) + getIdleAppBoost(b.titleLower);
                return Integer.compare(cb, ca);
            });
            for (AppEntry app : rankedApps) {
                if (appCount >= maxSuggestions) break;
                if (!seenAppPkgs.add(app.packageName)) continue;
                SearchItem item = new SearchItem();
                item.title = app.title;
                item.subtitle = "Suggested app";
                item.badge = "Suggested";
                item.appPackage = app.packageName;
                item.canUninstall = app.canUninstall;
                item.intent = app.launchIntent;
                item.score = appCount;
                suggestions.add(item);
                appCount++;
            }
        }

        List<RecentEntry> recents = sRecentItems;
        if (recents != null) {
            int recentCount = 0;
            for (RecentEntry r : recents) {
                if (recentCount >= 3) break;
                String badge = r.badge.isEmpty() ? "Recent" : r.badge;
                boolean isAppRecent = "App".equals(badge) || "Suggested".equals(badge);
                if (isAppRecent && r.appPackage != null && !r.appPackage.isEmpty()
                        && !seenAppPkgs.add(r.appPackage)) {
                    continue;
                }
                if (!seen.add(r.titleLower + "|" + badge)) continue;
                try {
                    Intent intent = Intent.parseUri(r.intentUri, Intent.URI_INTENT_SCHEME);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    SearchItem item = new SearchItem();
                    item.title = r.title;
                    item.subtitle = r.subtitle.isEmpty() ? "Recent" : r.subtitle;
                    item.badge = badge;
                    item.appPackage = r.appPackage;
                    item.folderKey = r.folderKey;
                    item.iconResId = pickIconForRecent(r.badge, r.title);
                    item.intent = intent;
                    item.score = 100 + recentCount;
                    suggestions.add(item);
                    recentCount++;
                } catch (Exception ignored) {
                }
            }
        }

        // Cap the list: keep the recents, drop the lowest-ranked suggested apps (they come first in the list).
        while (suggestions.size() > maxSuggestions && appCount > 0) {
            suggestions.remove(--appCount);
        }

        displayedResults.clear();
        syncMediaVolumeBar();
        if (mediaControlCard != null) {
            mediaControlCard.setVisibility(View.VISIBLE);
        }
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

    private void rebuildAndRender(String query) {
        List<SearchItem> merged = new ArrayList<>(
                inMemoryResults.size() + contactResults.size() + fileResults.size() + 1);
        Set<String> seen = new HashSet<>(inMemoryResults.size() * 2);
        Set<String> seenAppPkgs = new HashSet<>();
        for (SearchItem item : inMemoryResults) {
            if ("App".equals(item.badge) && item.appPackage != null) {
                if (seenAppPkgs.add(item.appPackage + "|" + item.title)) {
                    merged.add(item);
                }
                continue;
            }
            if (seen.add(item.title.toLowerCase(Locale.ROOT) + "|" + item.badge)) {
                merged.add(item);
            }
        }
        for (SearchItem item : contactResults) {
            if (seen.add(item.title.toLowerCase(Locale.ROOT) + "|" + item.badge)) {
                merged.add(item);
            }
        }
        for (SearchItem item : fileResults) {
            String key = item.title.toLowerCase(Locale.ROOT) + "|File";
            String recentKey = item.title.toLowerCase(Locale.ROOT) + "|Recent";
            if (!seen.contains(key) && !seen.contains(recentKey)) {
                seen.add(key);
                merged.add(item);
            }
        }

        Collections.sort(merged, Comparator.comparingInt(a -> a.score));
        if (merged.size() > MAX_RESULTS) {
            merged.subList(MAX_RESULTS, merged.size()).clear();
        }

        displayedResults.clear();
        displayedResults.addAll(merged);

        boolean openCmd = isOpenCommand(currentQuery);
        boolean slashCmd = isSlashCommand(currentQuery);
        boolean isLongSearch = query.length() >= 14 || query.trim().contains(" ");
        if (!openCmd && !slashCmd && query.length() >= 2) {
            List<AppEntry> searchable = sSearchableApps;
            if (searchable != null && !searchable.isEmpty()) {
                List<SearchItem> inAppScored = new ArrayList<>();
                String qLower = query.toLowerCase(Locale.ROOT);
                String[] qTokens = qLower.split("\\s+");
                Map<String, Integer> hits = sLearnedHits;
                String idleInAppRaw = (sIdleInAppRecs != null) ? sIdleInAppRecs : "";
                Map<String, Integer> termAffinity = inAppTermAffinity(qLower);
                String qCategory = queryCategory(qLower);
                for (AppEntry app : searchable) {
                    // Apps reached only through ACTION_SEARCH mostly drop the query and just open (Reddit,
                    // Prime Video, Netflix on this phone), so they stay out of the suggestions; "/app" still reaches them.
                    if (app.searchUrlTemplate == null) continue;
                    int prio = searchablePriority(app.packageName);
                    if (prio > 3 && appCategory(app.packageName) == null
                            && !termAffinity.containsKey(app.packageName)) continue;
                    prio = Math.min(prio, 3);
                    boolean appMentioned = mentionsApp(qTokens, app.titleLower);
                    String effectiveQuery = appMentioned ? stripAppMention(query, app.titleLower) : query;
                    SearchItem inApp = new SearchItem();
                    inApp.title = "Search in " + app.title + " for \"" + effectiveQuery + "\"";
                    inApp.subtitle = appMentioned ? "Matched app • Search inside " + app.title : "Search inside " + app.title;
                    inApp.badge = "In-App";
                    inApp.appPackage = app.packageName;
                    inApp.intent = buildInAppSearchIntent(app, effectiveQuery);
                    int appInAppHits = (hits != null && hits.containsKey("inapp:" + app.packageName))
                            ? hits.get("inapp:" + app.packageName) : 0;
                    int idleBoost = idleInAppRaw.contains(app.packageName) ? 12 : 0;
                    // What this app was picked for before with these words, and whether the words fit the app.
                    Integer affinityObj = termAffinity.get(app.packageName);
                    int affinity = affinityObj != null ? affinityObj : 0;
                    if (qCategory != null && qCategory.equals(appCategory(app.packageName))) affinity += 120;
                    int learned = Math.min(80, appInAppHits * 6) + idleBoost + affinity;
                    // Strong learned/content fit: ranks above the web row, still below real on-device matches.
                    inApp.score = appMentioned
                            ? computeRankScore(prio * 2, 180, learned)
                            : affinity >= 150
                            ? computeRankScore(0, 600, Math.min(200, learned))
                            : computeRankScore(prio * 4, 800, Math.min(120, learned));
                    inAppScored.add(inApp);
                }
                Collections.sort(inAppScored, Comparator.comparingInt(a -> a.score));
                int limit = Math.min(3, inAppScored.size());
                for (int i = 0; i < limit; i++) {
                    displayedResults.add(inAppScored.get(i));
                }
            }
        }

        if (displayedResults.isEmpty()) {
            resultsList.setVisibility(View.GONE);
            if (isFetchingIo) {
                googleFallbackTitle.setText("Fetching results...");
                googleFallbackSubtitle.setText("Searching contacts & storage for \"" + query + "\"");
            } else {
                googleFallbackTitle.setText("No on-device results for \"" + query + "\"");
                googleFallbackSubtitle.setText("Tap to search Google app for \"" + query + "\"");
            }
            googleFallbackCard.setVisibility(View.VISIBLE);
        } else {
            if (!openCmd) {
                SearchItem web = new SearchItem();
                web.title = "Search Google for \"" + query + "\"";
                web.subtitle = isFetchingIo ? "Checking device • Tap for Google app" : "Open in Google app";
                web.badge = "Web";
                web.icon = getDrawable(R.drawable.ic_web);
                web.intent = buildGoogleIntent(query);
                web.score = isLongSearch ? 650 : 999;
                displayedResults.add(web);
            }

            Collections.sort(displayedResults, Comparator.comparingInt(a -> a.score));
            // Reverse so lowest-score (highest-priority) match sits at the bottom right above the search bar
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

    /**
     * Two-tier score: match quality tier dominates (exact/prefix -> substring -> initials -> fuzzy),
     * then category priority (1: Apps 100, 2: Contacts 200, 3: Settings 300, 4: Recent/Files 400+),
     * refined by learned usage boost.
     */
    // Contacts from the in-memory list (already loaded for chat commands): no DB round trip per keystroke.
    private List<SearchItem> searchContactsInMemory(List<ChatContactEntry> all, String query, String qLower,
                                                    List<String> qVariants, int limit) {
        List<SearchItem> out = new ArrayList<>();
        Set<String> seenContacts = new HashSet<>();
        String digitsOnly = stripDigitsAndSpaces(query);
        for (ChatContactEntry e : all) {
            int s = scoreMatchVariants(e.displayNameLower, e.initials, qVariants);
            if (s < 0 && !digitsOnly.isEmpty() && e.phoneDigits.contains(digitsOnly)) {
                s = e.phoneDigits.startsWith(digitsOnly) ? 1 : 2;
            }
            if (s < 0 || !seenContacts.add(e.contactId + "|" + e.phoneDigits)) continue;
            Uri contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, String.valueOf(e.contactId));
            SearchItem item = new SearchItem();
            item.title = e.displayName;
            item.subtitle = e.phone != null ? e.phone : "";
            item.badge = "Contact";
            item.contactUri = contactUri;
            item.contactPhone = e.phone;
            item.waDataId = Math.max(0, e.whatsappDataId);
            item.iconResId = R.drawable.ic_contact;
            item.intent = new Intent(Intent.ACTION_VIEW, contactUri);
            item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            item.score = computeRankScore(s, 200, getLearnedBoost(qLower, e.displayNameLower, "Contact"));
            out.add(item);
        }
        Collections.sort(out, Comparator.comparingInt(a -> a.score));
        if (out.size() > limit) {
            out.subList(limit, out.size()).clear();
        }
        return out;
    }

    private List<SearchItem> queryContacts(String query, String qLower, List<String> qVariants, int limit) {
        List<SearchItem> out = new ArrayList<>();
        Set<String> seenContacts = new HashSet<>();
        Cursor c = null;
        try {
            // Build OR clause across number-word variants + phone number (including stripped digits)
            StringBuilder where = new StringBuilder();
            List<String> args = new ArrayList<>();
            for (String v : qVariants) {
                if (where.length() > 0) where.append(" OR ");
                where.append(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME).append(" LIKE ?");
                args.add(buildLikePattern(v));
            }
            String digitsOnly = stripDigitsAndSpaces(query);
            if (!digitsOnly.isEmpty()) {
                where.append(" OR ").append(ContactsContract.CommonDataKinds.Phone.NUMBER).append(" LIKE ?");
                args.add(buildLikePattern(digitsOnly));
            } else {
                where.append(" OR ").append(ContactsContract.CommonDataKinds.Phone.NUMBER).append(" LIKE ?");
                args.add("%" + query + "%");
            }

            c = getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    where.toString(),
                    args.toArray(new String[0]),
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            );
            if (c != null) {
                // Rank every row: the loose LIKE plus A-Z order would otherwise drop the best matches.
                while (c.moveToNext()) {
                    long contactId = c.getLong(0);
                    String name = c.getString(1);
                    String number = c.getString(2);
                    if (name == null) continue;
                    String numDigits = stripDigitsAndSpaces(number);
                    String dedupeKey = contactId + "|" + numDigits;
                    if (!seenContacts.add(dedupeKey)) continue;

                    String nameLower = name.toLowerCase(Locale.ROOT);
                    int s = scoreMatchVariants(nameLower, extractInitials(nameLower), qVariants);
                    if (s < 0 && !digitsOnly.isEmpty() && numDigits.contains(digitsOnly)) {
                        s = numDigits.startsWith(digitsOnly) ? 1 : 2;
                    }
                    if (s < 0) s = 4;

                    Uri contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, String.valueOf(contactId));
                    SearchItem item = new SearchItem();
                    item.title = name;
                    item.subtitle = number != null ? number : "";
                    item.badge = "Contact";
                    item.contactUri = contactUri;
                    item.contactPhone = number;
                    item.iconResId = R.drawable.ic_contact;
                    item.intent = new Intent(Intent.ACTION_VIEW, contactUri);
                    item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    item.score = computeRankScore(s, 200, getLearnedBoost(qLower, nameLower, "Contact"));
                    out.add(item);
                }
            }
            Collections.sort(out, Comparator.comparingInt(a -> a.score));
            if (out.size() > limit) {
                out.subList(limit, out.size()).clear();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    private android.os.CancellationSignal fileQueryCancel;

    private List<SearchItem> queryStorageFiles(String query, String qLower, List<String> qVariants, int limit,
                                               android.os.CancellationSignal cancel) {
        List<SearchItem> out = new ArrayList<>();
        Cursor c = null;
        final int queryLimit = 24;
        try {
            Uri filesUri = MediaStore.Files.getContentUri("external");
            String[] projection = new String[]{
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.MIME_TYPE,
                    MediaStore.Files.FileColumns.RELATIVE_PATH,
                    MediaStore.Files.FileColumns.DATA
            };
            StringBuilder nameOr = new StringBuilder("(");
            List<String> selArgsList = new ArrayList<>();
            for (int i = 0; i < qVariants.size(); i++) {
                if (i > 0) nameOr.append(" OR ");
                nameOr.append(MediaStore.Files.FileColumns.DISPLAY_NAME).append(" LIKE ?");
                selArgsList.add(buildFileLikePattern(qVariants.get(i)));
            }
            nameOr.append(") AND (")
                    .append(MediaStore.Files.FileColumns.RELATIVE_PATH).append(" IS NULL OR ")
                    .append(MediaStore.Files.FileColumns.RELATIVE_PATH).append(" NOT LIKE ?)");
            selArgsList.add("Android/%");
            String selection = nameOr.toString();
            String[] selArgs = selArgsList.toArray(new String[0]);

            if (Build.VERSION.SDK_INT >= 30) {
                Bundle args = new Bundle();
                args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
                args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selArgs);
                args.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,
                        new String[]{MediaStore.Files.FileColumns.DATE_MODIFIED});
                args.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,
                        ContentResolver.QUERY_SORT_DIRECTION_DESCENDING);
                args.putInt(ContentResolver.QUERY_ARG_LIMIT, queryLimit);
                c = getContentResolver().query(filesUri, projection, args, cancel);
            } else {
                c = getContentResolver().query(
                        filesUri, projection, selection, selArgs,
                        MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC LIMIT " + queryLimit, cancel);
            }

            List<String> recentFolders = sRecentFolders;
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    String mime = c.getString(2);
                    String relPath = c.getString(3);
                    String filePath = c.getString(4);
                    if (name == null || name.isEmpty()) continue;
                    if (isInsideAndroidFolder(relPath, filePath)) continue;

                    File localFile = (filePath != null && !filePath.isEmpty()) ? new File(filePath) : null;
                    boolean isDir = (localFile != null && localFile.isDirectory());

                    Uri mediaUri = ContentUris.withAppendedId(filesUri, id);
                    Intent viewIntent;
                    int iconRes;
                    String badge;

                    if (isDir) {
                        badge = "Folder";
                        iconRes = R.drawable.ic_folder;
                        viewIntent = buildFolderIntent(filePath);
                    } else {
                        String resolvedMime = resolveMimeType(name, mime);
                        Uri openUri;
                        if (localFile != null && localFile.canRead()) {
                            openUri = SpotlightFileProvider.getUriForPath(filePath);
                        } else if (resolvedMime.startsWith("image/")) {
                            openUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                        } else if (resolvedMime.startsWith("video/")) {
                            openUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                        } else if (resolvedMime.startsWith("audio/")) {
                            openUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                        } else {
                            openUri = mediaUri;
                        }
                        viewIntent = new Intent(Intent.ACTION_VIEW);
                        viewIntent.setDataAndType(openUri, resolvedMime);
                        viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        iconRes = pickFileIconRes(name, resolvedMime);
                        badge = null;
                    }

                    String folderKey = normalizeFolderKey(relPath, filePath);
                    String nameLower = name.toLowerCase(Locale.ROOT);
                    int s = scoreMatchVariants(nameLower, "", qVariants);
                    int matchScore = (s >= 0) ? s : 5;
                    int recentIdx = (recentFolders != null && folderKey != null) ? recentFolders.indexOf(folderKey) : -1;
                    if (badge == null) {
                        badge = (recentIdx == 0) ? "Recent" : "File";
                    }
                    int learned = getLearnedBoost(qLower, nameLower, badge);

                    SearchItem item = new SearchItem();
                    item.title = name;
                    item.subtitle = (relPath != null && !relPath.isEmpty()) ? relPath : (isDir ? filePath : "Storage");
                    item.badge = badge;
                    item.folderKey = folderKey;
                    item.filePath = filePath;
                    item.mediaUri = mediaUri;
                    item.isDirectory = isDir;
                    item.iconResId = iconRes;
                    item.intent = viewIntent;
                    int catWeight = (recentIdx >= 0) ? (400 + recentIdx * 10) : (isDir ? 480 : 500);
                    item.score = computeRankScore(matchScore, catWeight, learned);
                    out.add(item);
                }
            }
            Collections.sort(out, Comparator.comparingInt(a -> a.score));
            if (out.size() > limit) {
                out.subList(limit, out.size()).clear();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    private void launchTopMatch() {
        if (isOpenCommand(currentQuery)) {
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

    private static boolean isOpenCommand(String raw) {
        if (raw == null) return false;
        String l = raw.trim().toLowerCase(Locale.ROOT);
        return l.startsWith("open ") || l.startsWith("launch ") || l.startsWith("show ");
    }

    private static String stripOpenPrefix(String raw) {
        String t = raw.trim();
        String l = t.toLowerCase(Locale.ROOT);
        if (l.startsWith("open ")) return t.substring(5).trim();
        if (l.startsWith("launch ")) return t.substring(7).trim();
        if (l.startsWith("show ")) return t.substring(5).trim();
        return t;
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

    private Intent buildFolderIntent(String folderPath) {
        try {
            String extRoot = Environment.getExternalStorageDirectory().getAbsolutePath();
            String rel = folderPath.startsWith(extRoot) ? folderPath.substring(extRoot.length()) : folderPath;
            if (rel.startsWith("/")) rel = rel.substring(1);
            Uri docUri = DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:" + rel);
            Intent i = new Intent(Intent.ACTION_VIEW, docUri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return i;
        } catch (Exception e) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse("file://" + folderPath), "resource/folder");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        }
    }

    private void uninstallApp(SearchItem item) {
        if (item == null || item.appPackage == null) return;
        sAppIndex = null;
        sQueryCache.evictAll();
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
                    sQueryCache.evictAll();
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
                case ACT_VOL_UP:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                    return;
                case ACT_VOL_DOWN:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                    return;
                case ACT_MUTE:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI);
                    return;
                case ACT_UNMUTE:
                    if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI);
                    return;
                case ACT_TORCH_ON:
                case ACT_TORCH_OFF:
                    CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
                    if (cm != null && cm.getCameraIdList().length > 0) {
                        cm.setTorchMode(cm.getCameraIdList()[0], actionId == ACT_TORCH_ON);
                        Toast.makeText(this, actionId == ACT_TORCH_ON ? "Flashlight On" : "Flashlight Off", Toast.LENGTH_SHORT).show();
                    }
                    return;
                case ACT_SCREENSHOT:
                    if (!SpotlightAccessibilityService.isEnabled()) {
                        Toast.makeText(this, "Enable Spotlight Accessibility for Screenshot", Toast.LENGTH_SHORT).show();
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        return;
                    }
                    finish();
                    mainHandler.postDelayed(SpotlightAccessibilityService::takeScreenshot, 220);
                    return;
                case ACT_LOCK:
                    if (!SpotlightAccessibilityService.isEnabled()) {
                        Toast.makeText(this, "Enable Spotlight Accessibility to Lock Screen", Toast.LENGTH_SHORT).show();
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        return;
                    }
                    finish();
                    mainHandler.postDelayed(SpotlightAccessibilityService::lockScreen, 180);
                    return;
                case ACT_NOTIFS:
                    if (SpotlightAccessibilityService.openNotifications()) finish();
                    else startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                case ACT_QUICK_SETTINGS:
                    if (SpotlightAccessibilityService.openQuickSettings()) finish();
                    else startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                case ACT_PAYZAPP_GUARD:
                    boolean nowOn = SpotlightAccessibilityService.togglePayZappGuard(this);
                    if (nowOn && !SpotlightAccessibilityService.isEnabled()) {
                        Toast.makeText(this, "Guard ON — Enable Spotlight Accessibility Service", Toast.LENGTH_LONG).show();
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } else if (nowOn && !SpotlightAccessibilityService.hasWriteSecureSettings(this)) {
                        Toast.makeText(this, "Guard ON — Grant WRITE_SECURE_SETTINGS via ADB", Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(this, nowOn ? "PayZapp Pixelboard Guard: ON" : "PayZapp Pixelboard Guard: OFF", Toast.LENGTH_SHORT).show();
                    }
                    return;
                case ACT_OPTIMIZER_LOGS:
                    showOptimizerLogsDialog();
                    return;
                case ACT_QUICKBALL:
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
                            loadIdleLayerIfUpdated(this);
                            showOptimizerLogsDialog();
                        })))
                .setNeutralButton("Clear", (d, w) -> {
                    IdleIndexOptimizerService.clearLogs(this);
                    Toast.makeText(this, "Logs cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private android.media.session.MediaController mediaController;
    private boolean mediaAccess;
    private final android.media.session.MediaController.Callback mediaCallback =
            new android.media.session.MediaController.Callback() {
                @Override
                public void onMetadataChanged(android.media.MediaMetadata metadata) { bindMediaSession(); }

                @Override
                public void onPlaybackStateChanged(android.media.session.PlaybackState state) { updatePlayPauseIcon(); }

                @Override
                public void onSessionDestroyed() { refreshMediaSession(); }
            };

    private void setupMediaControlsBar() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        findViewById(R.id.media_art).setClipToOutline(true);
        findViewById(R.id.btn_media_prev).setOnClickListener(v -> {
            if (mediaController != null) mediaController.getTransportControls().skipToPrevious();
            else dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        });
        if (btnMediaPlayPause != null) {
            btnMediaPlayPause.setOnClickListener(v -> {
                boolean wasPlaying = isMediaPlaying(am);
                if (mediaController != null) {
                    if (wasPlaying) mediaController.getTransportControls().pause();
                    else mediaController.getTransportControls().play();
                } else {
                    dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                    // No session to follow: re-read the real state once the player has reacted.
                    mainHandler.postDelayed(this::updatePlayPauseIcon, 350);
                    mainHandler.postDelayed(this::updatePlayPauseIcon, 900);
                }
                // With a session the icon changes only when the player reports it (mediaCallback).
            });
        }
        findViewById(R.id.btn_media_next).setOnClickListener(v -> {
            if (mediaController != null) mediaController.getTransportControls().skipToNext();
            else dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT);
        });
        findViewById(R.id.media_volume_icon).setOnClickListener(v -> {
            if (am != null) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
            syncVolumeUi(); // the volume broadcast confirms it too
        });
        View.OnClickListener openPlayer = v -> {
            if (!mediaAccess) {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
            android.app.PendingIntent pi = mediaController != null ? mediaController.getSessionActivity() : null;
            if (pi != null) {
                try {
                    pi.send();
                    finish();
                } catch (Exception ignored) {
                }
            }
        };
        findViewById(R.id.media_art).setOnClickListener(openPlayer);
        findViewById(R.id.media_info).setOnClickListener(openPlayer);

        if (mediaVolumeSeek != null && am != null) {
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            mediaVolumeSeek.setMax(Math.max(1, max));
            syncMediaVolumeBar();
            mediaVolumeSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (fromUser) {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0);
                    }
                    if (mediaVolumePct != null) {
                        int pct = Math.round((progress * 100f) / Math.max(1, seekBar.getMax()));
                        mediaVolumePct.setText(pct + "%");
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {}

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {}
            });
        }
    }

    private void syncMediaVolumeBar() {
        syncVolumeUi();
        refreshMediaSession();
    }

    private void syncVolumeUi() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null || mediaVolumeSeek == null) return;
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        boolean muted = am.isStreamMute(AudioManager.STREAM_MUSIC);
        int cur = muted ? 0 : am.getStreamVolume(AudioManager.STREAM_MUSIC);
        mediaVolumeSeek.setMax(max);
        mediaVolumeSeek.setProgress(cur);
        if (mediaVolumePct != null) {
            mediaVolumePct.setText(muted ? "Muted" : Math.round((cur * 100f) / max) + "%");
        }
        ImageView icon = findViewById(R.id.media_volume_icon);
        if (icon != null) {
            icon.setImageResource(muted || cur == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume);
            icon.setContentDescription(muted ? "Unmute" : "Mute");
        }
    }

    // Hardware keys, other apps and the system panel change volume too; follow them while search is open.
    private final android.content.BroadcastReceiver volumeReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            syncVolumeUi();
        }
    };
    private boolean volumeReceiverOn;

    private void listenForVolume(boolean on) {
        if (on == volumeReceiverOn) return;
        volumeReceiverOn = on;
        if (on) {
            android.content.IntentFilter f = new android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(volumeReceiver, f, Context.RECEIVER_EXPORTED); // system broadcast; carries no data we trust
            else registerReceiver(volumeReceiver, f);
        } else {
            unregisterReceiver(volumeReceiver);
        }
    }

    /** Picks the playing (else most recent) media session and follows it while search is open. */
    private void refreshMediaSession() {
        android.media.session.MediaController next = null;
        try {
            android.media.session.MediaSessionManager msm = getSystemService(android.media.session.MediaSessionManager.class);
            android.content.ComponentName listener = new android.content.ComponentName(this, MediaListenerService.class);
            List<android.media.session.MediaController> sessions = msm.getActiveSessions(listener);
            mediaAccess = true;
            if (!sessionsListenerOn) { // another app starting playback switches the card to it
                msm.addOnActiveSessionsChangedListener(sessionsListener, listener, mainHandler);
                sessionsListenerOn = true;
            }
            for (android.media.session.MediaController c : sessions) {
                android.media.session.PlaybackState st = c.getPlaybackState();
                if (st != null && st.getState() == android.media.session.PlaybackState.STATE_PLAYING) { next = c; break; }
                if (next == null) next = c;
            }
        } catch (SecurityException e) {
            mediaAccess = false; // notification access not granted yet
        } catch (Exception ignored) {
        }
        if (mediaController == null || next == null
                || !mediaController.getSessionToken().equals(next.getSessionToken())) {
            if (mediaController != null) mediaController.unregisterCallback(mediaCallback);
            mediaController = next;
            if (next != null) next.registerCallback(mediaCallback, mainHandler);
        }
        bindMediaSession();
    }

    private boolean sessionsListenerOn;
    private final android.media.session.MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            controllers -> refreshMediaSession();

    private void releaseMediaSession() {
        if (sessionsListenerOn) {
            getSystemService(android.media.session.MediaSessionManager.class).removeOnActiveSessionsChangedListener(sessionsListener);
            sessionsListenerOn = false;
        }
        if (mediaController != null) {
            mediaController.unregisterCallback(mediaCallback);
            mediaController = null;
        }
    }

    private void bindMediaSession() {
        if (mediaControlCard == null) return;
        ImageView art = findViewById(R.id.media_art);
        TextView title = findViewById(R.id.media_title);
        TextView artist = findViewById(R.id.media_artist);
        android.media.MediaMetadata md = mediaController != null ? mediaController.getMetadata() : null;
        android.graphics.Bitmap bmp = null;
        if (md != null) {
            bmp = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (bmp == null) bmp = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
            if (bmp == null) bmp = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            CharSequence t = md.getText(android.media.MediaMetadata.METADATA_KEY_TITLE);
            CharSequence a = md.getText(android.media.MediaMetadata.METADATA_KEY_ARTIST);
            title.setText(t != null && t.length() > 0 ? t : "Unknown track");
            artist.setText(a != null ? a : "");
        } else if (!mediaAccess) {
            title.setText("Show what's playing");
            artist.setText("Tap to allow notification access");
        } else {
            title.setText("Nothing playing");
            artist.setText("");
        }
        int pad = bmp != null ? 0 : Math.round(14 * getResources().getDisplayMetrics().density);
        art.setPadding(pad, pad, pad, pad);
        if (bmp != null) art.setImageBitmap(bmp);
        else art.setImageResource(R.drawable.ic_file_audio);
        tintMediaCard(bmp);
        updatePlayPauseIcon();
    }

    // Card takes a muted shade of the cover, like a now-playing tile.
    private void tintMediaCard(android.graphics.Bitmap bmp) {
        if (!(mediaControlCard.getBackground() instanceof android.graphics.drawable.GradientDrawable)) return;
        android.graphics.drawable.GradientDrawable bg =
                (android.graphics.drawable.GradientDrawable) mediaControlCard.getBackground().mutate();
        int base = 0xE6241711;
        if (bmp == null) { bg.setColor(base); return; }
        int avg = android.graphics.Bitmap.createScaledBitmap(bmp, 1, 1, true).getPixel(0, 0);
        float k = 0.35f;
        int r = Math.round(0x24 * (1 - k) + android.graphics.Color.red(avg) * k);
        int g = Math.round(0x17 * (1 - k) + android.graphics.Color.green(avg) * k);
        int b = Math.round(0x11 * (1 - k) + android.graphics.Color.blue(avg) * k);
        bg.setColor(android.graphics.Color.argb(0xE6, r, g, b));
    }

    private boolean isMediaPlaying(AudioManager am) {
        android.media.session.PlaybackState st = mediaController != null ? mediaController.getPlaybackState() : null;
        if (st != null) return st.getState() == android.media.session.PlaybackState.STATE_PLAYING;
        return am != null && am.isMusicActive();
    }

    private void updatePlayPauseIcon() {
        if (btnMediaPlayPause == null) return;
        boolean playing = isMediaPlaying((AudioManager) getSystemService(AUDIO_SERVICE));
        btnMediaPlayPause.setImageResource(playing ? R.drawable.ic_media_pause : R.drawable.ic_media_play);
    }

    private void dispatchMediaKey(AudioManager am, int keyCode) {
        if (am == null) return;
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
    }

    private static boolean isInsideAndroidFolder(String relPath, String filePath) {
        if (relPath != null) {
            String r = relPath.toLowerCase(Locale.ROOT);
            if (r.equals("android") || r.startsWith("android/")) {
                return true;
            }
        }
        if (filePath != null) {
            String p = filePath.toLowerCase(Locale.ROOT);
            if (p.contains("/android/") || p.endsWith("/android")) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeFolderKey(String relPath, String filePath) {
        if (relPath != null && !relPath.isEmpty()) {
            return relPath.toLowerCase(Locale.ROOT);
        }
        if (filePath != null) {
            int slash = filePath.lastIndexOf('/');
            if (slash > 0) {
                return filePath.substring(0, slash + 1).toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static List<String> loadRecentFoldersStatic(Context ctx) {
        List<String> list = new ArrayList<>();
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String raw = prefs.getString(KEY_RECENT_FOLDERS, "");
        if (!raw.isEmpty()) {
            for (String part : raw.split("\n")) {
                if (!part.isEmpty()) list.add(part);
            }
        }
        return list;
    }

    private List<String> loadRecentFolders() {
        return loadRecentFoldersStatic(this);
    }

    private void recordRecentFolder(String folderKey) {
        List<String> list = (sRecentFolders != null) ? new ArrayList<>(sRecentFolders) : loadRecentFolders();
        list.remove(folderKey);
        list.add(0, folderKey);
        if (list.size() > MAX_RECENT_FOLDERS) {
            list.subList(MAX_RECENT_FOLDERS, list.size()).clear();
        }
        sRecentFolders = list;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i));
        }
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_RECENT_FOLDERS, sb.toString())
                .apply();
    }

    private static List<RecentEntry> loadRecentItemsStatic(Context ctx) {
        List<RecentEntry> list = new ArrayList<>();
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String raw = prefs.getString(KEY_RECENT_ITEMS, "");
        // Builds compiled without -encoding UTF-8 saved "•"/"—" garbled; repair those saved rows on read.
        raw = raw.replace("â€¢", "•").replace("â€”", "—");
        if (!raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                if (line.isEmpty()) continue;
                String[] parts = line.split("\t", -1);
                if (parts.length >= 7) {
                    list.add(new RecentEntry(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5], parts[6]));
                }
            }
        }
        return list;
    }

    private List<RecentEntry> loadRecentItems() {
        return loadRecentItemsStatic(this);
    }

    private void recordRecentItem(SearchItem item, String queryUsed) {
        if (item.title == null || item.intent == null) return;
        String intentUri = item.intent.toUri(Intent.URI_INTENT_SCHEME);
        RecentEntry entry = new RecentEntry(
                cleanField(item.title),
                cleanField(item.subtitle),
                cleanField(item.badge),
                cleanField(item.appPackage),
                cleanField(item.folderKey),
                cleanField(queryUsed),
                cleanField(intentUri)
        );
        List<RecentEntry> list = loadRecentItems(); // fresh read: the accessibility service writes this key too
        boolean entryIsApp = "App".equals(entry.badge) || "Suggested".equals(entry.badge);
        for (int i = list.size() - 1; i >= 0; i--) {
            RecentEntry ex = list.get(i);
            boolean exIsApp = "App".equals(ex.badge) || "Suggested".equals(ex.badge);
            if ((entryIsApp && exIsApp && !entry.appPackage.isEmpty() && entry.appPackage.equals(ex.appPackage))
                    || (ex.titleLower.equals(entry.titleLower) && ex.badge.equals(entry.badge))) {
                list.remove(i);
            }
        }
        list.add(0, entry);
        if (list.size() > MAX_RECENT_ITEMS) {
            list.subList(MAX_RECENT_ITEMS, list.size()).clear();
        }
        sRecentItems = list;

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            RecentEntry r = list.get(i);
            sb.append(r.title).append('\t')
              .append(r.subtitle).append('\t')
              .append(r.badge).append('\t')
              .append(r.appPackage != null ? r.appPackage : "").append('\t')
              .append(r.folderKey != null ? r.folderKey : "").append('\t')
              .append(r.queryLower).append('\t')
              .append(r.intentUri);
        }
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_RECENT_ITEMS, sb.toString())
                .apply();
    }

    private static String cleanField(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }

    private int getLearnedBoost(String qLower, String titleLower, String badge) {
        int boost = 0;
        String itemKey = titleLower + "|" + badge;
        Map<String, Integer> hits = sLearnedHits;
        if (hits != null) {
            Integer c = hits.get(itemKey);
            if (c != null && c > 0) {
                boost += Math.min(180, c * 18);
            }
        }
        Map<String, Integer> assoc = sLearnedAssoc;
        if (assoc != null && qLower != null && !qLower.isEmpty()) {
            String exactKey = qLower + "=>" + itemKey;
            Integer ac = assoc.get(exactKey);
            if (ac != null && ac > 0) {
                boost += Math.min(300, ac * 60);
            } else {
                // Prefix-learned boost: if user previously typed "whatsapp" and picked WhatsApp, typing "wh" boosts it
                List<Map.Entry<String, Integer>> learned = assocByItem(assoc).get(itemKey);
                if (learned != null) {
                    for (Map.Entry<String, Integer> e : learned) {
                        String learnedQ = e.getKey();
                        if (learnedQ.startsWith(qLower) || qLower.startsWith(learnedQ)) {
                            boost += Math.min(160, e.getValue() * 32);
                            break;
                        }
                    }
                }
            }
        }
        return boost;
    }

    private static Map<String, Integer> sAssocIndexSrc = null;
    private static Map<String, List<Map.Entry<String, Integer>>> sAssocByItem = null;

    // itemKey -> [(learned query, count)]. Rebuilt only when the assoc map is replaced
    // (it is copy-on-write), instead of scanning the whole map for every item on every keystroke.
    private static synchronized Map<String, List<Map.Entry<String, Integer>>> assocByItem(Map<String, Integer> assoc) {
        if (assoc != sAssocIndexSrc) {
            Map<String, List<Map.Entry<String, Integer>>> idx = new HashMap<>();
            for (Map.Entry<String, Integer> e : assoc.entrySet()) {
                String k = e.getKey();
                int sep = k.indexOf("=>");
                if (sep > 0) {
                    idx.computeIfAbsent(k.substring(sep + 2), x -> new ArrayList<>())
                            .add(new java.util.AbstractMap.SimpleImmutableEntry<>(k.substring(0, sep), e.getValue()));
                }
            }
            sAssocByItem = idx;
            sAssocIndexSrc = assoc;
        }
        return sAssocByItem;
    }

    private void recordLearnedPattern(String query, SearchItem item) {
        if (item.title == null) return;
        loadIdleLayerIfUpdated(this); // pick up the idle job's pruning before writing our copy back
        String titleLower = item.title.toLowerCase(Locale.ROOT);
        String itemKey = titleLower + "|" + (item.badge != null ? item.badge : "");

        boolean inApp = "In-App".equals(item.badge);
        Map<String, Integer> hits = (sLearnedHits != null) ? new HashMap<>(sLearnedHits) : loadCountMap(KEY_LEARNED_HITS);
        // In-App titles embed the query, so each would be a one-off key pushing real learning out of
        // the capped maps; they learn through "inapp:<pkg>" and the word map instead.
        if (!inApp) {
            int h = hits.containsKey(itemKey) ? hits.get(itemKey) : 0;
            hits.put(itemKey, Math.min(50, h + 1));
        } else if (query != null && item.appPackage != null) {
            recordInAppTerms(query, item.appPackage);
        }
        if ((inApp || isSlashCommand(query))
                && item.appPackage != null && !item.appPackage.isEmpty()) {
            String appHitKey = "inapp:" + item.appPackage;
            int ah = hits.containsKey(appHitKey) ? hits.get(appHitKey) : 0;
            hits.put(appHitKey, Math.min(60, ah + 3));
        }
        if ("Chat".equals(item.badge) && item.appPackage != null && item.folderKey != null && !item.folderKey.isEmpty()) {
            int inIdx = item.title.toLowerCase(Locale.ROOT).lastIndexOf(" in ");
            if (inIdx > 0) {
                String personLower = item.title.substring(0, inIdx).trim().toLowerCase(Locale.ROOT);
                String prefKey = item.appPackage + "|" + personLower;
                Map<String, String> prefMap = (sPreferredChatNumber != null)
                        ? new HashMap<>(sPreferredChatNumber)
                        : loadStringMapStatic(this, KEY_PREFERRED_CHAT);
                prefMap.put(prefKey, normalizePhoneTail(item.folderKey));
                sPreferredChatNumber = prefMap;
                saveStringMap(KEY_PREFERRED_CHAT, prefMap);
            }
        }
        trimCountMap(hits);
        sLearnedHits = hits;
        saveCountMap(KEY_LEARNED_HITS, hits);
        sQueryCache.evictAll();

        if (!inApp && query != null && !query.trim().isEmpty()) {
            String qLower = query.trim().toLowerCase(Locale.ROOT);
            String assocKey = qLower + "=>" + itemKey;
            Map<String, Integer> assoc = (sLearnedAssoc != null) ? new HashMap<>(sLearnedAssoc) : loadCountMap(KEY_LEARNED_ASSOC);
            int a = assoc.containsKey(assocKey) ? assoc.get(assocKey) : 0;
            assoc.put(assocKey, Math.min(20, a + 1));
            trimCountMap(assoc);
            sLearnedAssoc = assoc;
            saveCountMap(KEY_LEARNED_ASSOC, assoc);
            sQueryCache.evictAll();
        }
    }

    private void recordInAppTerms(String query, String pkg) {
        String appTitleLower = "";
        List<AppEntry> searchable = sSearchableApps;
        if (searchable != null) {
            for (AppEntry a : searchable) if (a.packageName.equals(pkg)) { appTitleLower = a.titleLower; break; }
        }
        Map<String, Integer> terms = (sInAppTerms != null) ? new HashMap<>(sInAppTerms) : loadCountMap(KEY_INAPP_TERMS);
        for (String t : contentTerms(query.toLowerCase(Locale.ROOT), appTitleLower)) {
            String key = t + "=>" + pkg;
            Integer c = terms.get(key);
            terms.put(key, Math.min(20, (c != null ? c : 0) + 1));
        }
        trimCountMap(terms);
        sInAppTerms = terms;
        saveCountMap(KEY_INAPP_TERMS, terms);
    }

    /** package -> boost from earlier "Search in" picks whose words match (or start with) the typed words. */
    private Map<String, Integer> inAppTermAffinity(String qLower) {
        Map<String, Integer> terms = sInAppTerms;
        if (terms == null) sInAppTerms = terms = loadCountMap(KEY_INAPP_TERMS);
        Map<String, Integer> out = new HashMap<>();
        if (terms.isEmpty()) return out;
        List<String> typed = contentTerms(qLower, null);
        for (Map.Entry<String, Integer> e : terms.entrySet()) {
            String k = e.getKey();
            int sep = k.indexOf("=>");
            if (sep <= 0) continue;
            String word = k.substring(0, sep);
            for (String t : typed) {
                if (word.equals(t) || word.startsWith(t)) {
                    out.merge(k.substring(sep + 2), Math.min(150, e.getValue() * 60), Integer::sum);
                    break;
                }
            }
        }
        for (Map.Entry<String, Integer> e : out.entrySet()) e.setValue(Math.min(300, e.getValue()));
        return out;
    }

    private static void loadIdleLayerIfUpdated(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        long lastMs = prefs.getLong("idle_last_optimized_ms", 0L);
        if (sIdleAppBoosts == null || sIdleInAppRecs == null || lastMs != sIdleLoadedAtMs) {
            sIdleInAppRecs = prefs.getString("idle_recommended_inapp", "");
            sIdleAppBoosts = loadCountMapStatic(ctx, "idle_app_boosts");
            // The idle job may have pruned learned maps; reload so our stale copies don't overwrite that.
            sLearnedHits = loadCountMapStatic(ctx, KEY_LEARNED_HITS);
            sLearnedAssoc = loadCountMapStatic(ctx, KEY_LEARNED_ASSOC);
            sIdleLoadedAtMs = lastMs;
            sQueryCache.evictAll();
        }
    }

    private static int getIdleAppBoost(String titleLower) {
        Map<String, Integer> boosts = sIdleAppBoosts;
        if (boosts == null || titleLower == null) return 0;
        Integer v = boosts.get(titleLower);
        return v != null ? v : 0;
    }

    private static Map<String, String> loadStringMapStatic(Context ctx, String prefKey) {
        Map<String, String> map = new HashMap<>();
        String raw = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(prefKey, "");
        if (!raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                int tab = line.lastIndexOf('\t');
                if (tab > 0 && tab < line.length() - 1) {
                    map.put(line.substring(0, tab), line.substring(tab + 1));
                }
            }
        }
        return map;
    }

    private void saveStringMap(String prefKey, Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(prefKey, sb.toString())
                .apply();
    }

    private static Map<String, Integer> loadCountMapStatic(Context ctx, String prefKey) {
        Map<String, Integer> map = new HashMap<>();
        String raw = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(prefKey, "");
        if (!raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                int tab = line.lastIndexOf('\t');
                if (tab > 0 && tab < line.length() - 1) {
                    try {
                        map.put(line.substring(0, tab), Integer.parseInt(line.substring(tab + 1)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return map;
    }

    private Map<String, Integer> loadCountMap(String prefKey) {
        return loadCountMapStatic(this, prefKey);
    }

    private void saveCountMap(String prefKey, Map<String, Integer> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(prefKey, sb.toString())
                .apply();
    }

    private static void trimCountMap(Map<String, Integer> map) {
        if (map.size() <= MAX_LEARNED_ENTRIES) return;
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(map.entrySet());
        Collections.sort(entries, Comparator.comparingInt(Map.Entry::getValue));
        int toRemove = map.size() - MAX_LEARNED_ENTRIES;
        for (int i = 0; i < toRemove; i++) {
            map.remove(entries.get(i).getKey());
        }
    }

    private static int pickIconForRecent(String badge, String title) {
        if ("Contact".equals(badge)) return R.drawable.ic_contact;
        if ("Setting".equals(badge)) return R.drawable.ic_setting;
        if ("File".equals(badge) || "Recent".equals(badge)) {
            return pickFileIconRes(title, resolveMimeType(title != null ? title : "", null));
        }
        return R.drawable.ic_search;
    }

    private static int pickFileIconRes(String fileName, String mime) {
        String lower = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        String m = mime != null ? mime.toLowerCase(Locale.ROOT) : "";
        if (lower.endsWith(".pdf") || m.equals("application/pdf")) {
            return R.drawable.ic_file_pdf;
        }
        if (m.startsWith("image/") || lower.endsWith(".png") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif")) {
            return R.drawable.ic_file_image;
        }
        if (m.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv")
                || lower.endsWith(".mov") || lower.endsWith(".webm")) {
            return R.drawable.ic_file_video;
        }
        if (m.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".wav")
                || lower.endsWith(".m4a") || lower.endsWith(".flac") || lower.endsWith(".ogg")) {
            return R.drawable.ic_file_audio;
        }
        if (lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")
                || lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".apk")) {
            return R.drawable.ic_file_archive;
        }
        if (m.startsWith("text/") || lower.endsWith(".doc") || lower.endsWith(".docx")
                || lower.endsWith(".xls") || lower.endsWith(".xlsx") || lower.endsWith(".ppt")
                || lower.endsWith(".pptx") || lower.endsWith(".txt") || lower.endsWith(".csv")
                || lower.endsWith(".md") || lower.endsWith(".json")) {
            return R.drawable.ic_file_doc;
        }
        return R.drawable.ic_file_generic;
    }

    private static String resolveMimeType(String fileName, String mediaMime) {
        if (mediaMime != null && !mediaMime.isEmpty() && !"application/octet-stream".equals(mediaMime)) {
            return mediaMime;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mapped != null && !mapped.isEmpty()) {
                return mapped;
            }
        }
        return "*/*";
    }

    private static boolean mentionsApp(String[] qTokens, String appTitleLower) {
        if (qTokens == null || appTitleLower == null || appTitleLower.isEmpty()) return false;
        String[] appWords = appTitleLower.split("\\s+");
        for (String qt : qTokens) {
            if (qt.length() < 3) continue;
            for (String aw : appWords) {
                if (aw.length() >= 3 && (aw.equals(qt) || aw.startsWith(qt) && qt.length() >= 4)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String stripAppMention(String rawQuery, String appTitleLower) {
        String trimmed = rawQuery.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int inIdx = Math.max(lower.lastIndexOf(" in "), lower.lastIndexOf(" on "));
        if (inIdx > 0) {
            String tail = lower.substring(inIdx + 4).trim();
            if (appTitleLower.contains(tail) || tail.contains(appTitleLower)) {
                String head = trimmed.substring(0, inIdx).trim();
                if (!head.isEmpty()) return head;
            }
        }
        return trimmed;
    }

    private static boolean isSlashCommand(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        return t.startsWith("/") || t.contains(" /");
    }

    private Intent buildInAppSearchIntent(AppEntry app, String query) {
        if (app.searchUrlTemplate != null) {
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse(app.searchUrlTemplate.replace("%s", Uri.encode(query))));
            i.setPackage(app.packageName);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        }
        Intent i = new Intent(app.launchIntent);
        i.putExtra(SearchManager.QUERY, query);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    private boolean tryAddSlashAppSearch(String rawQuery) {
        if (!isSlashCommand(rawQuery)) return false;
        String trimmed = rawQuery.trim();
        String appPart;
        String searchQuery;
        if (trimmed.startsWith("/")) {
            String after = trimmed.substring(1).trim();
            int sp = after.indexOf(' ');
            if (sp > 0) {
                appPart = after.substring(0, sp).trim();
                searchQuery = after.substring(sp + 1).trim();
            } else {
                appPart = after;
                searchQuery = "";
            }
        } else {
            int slashIdx = trimmed.lastIndexOf(" /");
            searchQuery = trimmed.substring(0, slashIdx).trim();
            appPart = trimmed.substring(slashIdx + 2).trim();
        }
        if (appPart.isEmpty()) return false;

        String appLower = appPart.toLowerCase(Locale.ROOT);
        Set<String> seenPkgs = new HashSet<>();
        List<SearchItem> matches = new ArrayList<>();

        if (!searchQuery.isEmpty() && sSearchableApps != null) {
            for (AppEntry app : sSearchableApps) {
                int s = scoreMatch(app.titleLower, app.initials, appLower);
                if (s >= 0 && seenPkgs.add(app.packageName)) {
                    SearchItem item = new SearchItem();
                    item.title = "Search in " + app.title + " for \"" + searchQuery + "\"";
                    item.subtitle = "Search inside " + app.title + " (boosts rank)";
                    item.badge = "In-App";
                    item.appPackage = app.packageName;
                    item.intent = buildInAppSearchIntent(app, searchQuery);
                    item.score = computeRankScore(s, -20, 0);
                    matches.add(item);
                }
            }
        }

        if (sAppIndex != null) {
            for (AppEntry app : sAppIndex) {
                int s = scoreMatch(app.titleLower, app.initials, appLower);
                if (s >= 0 && seenPkgs.add(app.packageName)) {
                    SearchItem item = new SearchItem();
                    item.title = "Open " + app.title;
                    item.subtitle = searchQuery.isEmpty() ? "Launch app" : "Open " + app.title + " (boosts rank)";
                    item.badge = searchQuery.isEmpty() ? "App" : "In-App";
                    item.appPackage = app.packageName;
                    item.canUninstall = app.canUninstall;
                    item.intent = app.launchIntent;
                    item.score = computeRankScore(s, 0, 0);
                    matches.add(item);
                }
            }
        }

        Collections.sort(matches, Comparator.comparingInt(a -> a.score));
        int limit = Math.min(6, matches.size());
        for (int i = 0; i < limit; i++) {
            inMemoryResults.add(matches.get(i));
        }
        return true;
    }

    private void tryAddPlayCommandResults(String rawQuery) {
        if (rawQuery == null) return;
        String trimmed = rawQuery.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        String qLower = lower;

        String song = null;
        String appQueryLower = null;
        String mode = "play"; // play | library | queue

        if (lower.startsWith("play ")) {
            String rest = trimmed.substring(5).trim();
            String restLower = rest.toLowerCase(Locale.ROOT);
            int inIdx = Math.max(restLower.lastIndexOf(" in "), restLower.lastIndexOf(" on "));
            if (inIdx > 0) {
                song = rest.substring(0, inIdx).trim();
                appQueryLower = rest.substring(inIdx + 4).trim().toLowerCase(Locale.ROOT);
            } else {
                song = rest;
            }
        } else if (lower.startsWith("library ") || (lower.startsWith("search ") && lower.endsWith(" in library"))) {
            mode = "library";
            if (lower.startsWith("library ")) {
                song = trimmed.substring(8).trim();
            } else {
                song = trimmed.substring(7, trimmed.length() - 11).trim();
            }
        } else if (lower.startsWith("queue ") || (lower.startsWith("add ") && lower.endsWith(" to queue"))) {
            mode = "queue";
            if (lower.startsWith("queue ")) {
                song = trimmed.substring(6).trim();
            } else {
                song = trimmed.substring(4, trimmed.length() - 9).trim();
            }
        } else {
            return;
        }

        if (song == null || song.isEmpty()) return;

        List<AppEntry> mediaApps = sMediaPlayApps;
        if (appQueryLower != null && !appQueryLower.isEmpty()) {
            AppEntry best = findBestAppForPlay(appQueryLower, mediaApps);
            boolean isMediaIntent = (best != null);
            if (best == null) {
                best = findBestAppForPlay(appQueryLower, sSearchableApps);
            }
            if (best == null) {
                best = findBestAppForPlay(appQueryLower, sAppIndex);
            }
            if (best != null) {
                SearchItem item = buildPlaySearchItem(best, song, mode, isMediaIntent, qLower, 0);
                inMemoryResults.add(item);
                return;
            }
        }

        if (mediaApps != null) {
            int added = 0;
            for (AppEntry app : mediaApps) {
                if (added >= 3) break;
                inMemoryResults.add(buildPlaySearchItem(app, song, mode, true, qLower, added));
                added++;
            }
        }
    }

    private SearchItem buildPlaySearchItem(AppEntry app, String song, String mode,
                                             boolean isMediaIntent, String qLower, int idx) {
        SearchItem item = new SearchItem();
        if ("library".equals(mode)) {
            item.title = "Search \"" + song + "\" in " + app.title + " Library";
            item.subtitle = "Open library search in " + app.title;
        } else if ("queue".equals(mode)) {
            item.title = "Queue \"" + song + "\" in " + app.title;
            item.subtitle = "Opens in " + app.title + " (tap ••• to add to queue)";
        } else {
            item.title = "Play \"" + song + "\" in " + app.title;
            item.subtitle = "Play in " + app.title;
        }
        item.badge = "Play";
        item.appPackage = app.packageName;
        Intent pi;
        if ("com.apple.android.music".equals(app.packageName)) {
            pi = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://music.apple.com/in/search?term=" + Uri.encode(song)));
            pi.setPackage(app.packageName);
        } else if ("com.google.android.apps.youtube.music".equals(app.packageName) && "library".equals(mode)) {
            pi = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(song)));
            pi.setPackage(app.packageName);
        } else {
            pi = new Intent(isMediaIntent
                    ? MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
                    : app.launchIntent.getAction());
            pi.setPackage(app.packageName);
            pi.putExtra(SearchManager.QUERY, song);
            if (isMediaIntent) {
                pi.putExtra(MediaStore.EXTRA_MEDIA_TITLE, song);
                pi.putExtra(MediaStore.EXTRA_MEDIA_FOCUS,
                        "library".equals(mode) ? "vnd.android.cursor.item/playlist" : "vnd.android.cursor.item/audio");
            }
        }
        pi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        item.intent = pi;
        int learned = getLearnedBoost(qLower, app.titleLower, "Play");
        item.score = computeRankScore(idx * 2, 20, learned) - 30;
        return item;
    }

    private void tryAddConversationResults(String rawQuery, String qLower) {
        if (rawQuery == null || sChatContacts == null || sChatContacts.isEmpty()) return;
        String trimmed = rawQuery.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int inIdx = Math.max(lower.lastIndexOf(" in "), lower.lastIndexOf(" on "));
        if (inIdx <= 0) return;

        String person = trimmed.substring(0, inIdx).trim();
        String appPart = lower.substring(inIdx + 4).trim();
        if (person.isEmpty() || appPart.isEmpty()) return;

        String targetApp = null;
        String targetPkg = null;
        if ("whatsapp".contains(appPart) || appPart.contains("whatsapp") || "wa".equals(appPart)) {
            targetApp = "WhatsApp";
            targetPkg = "com.whatsapp";
        } else if ("messages".contains(appPart) || "sms".equals(appPart) || appPart.contains("message")) {
            targetApp = "Messages";
            targetPkg = "com.google.android.apps.messaging";
        } else if ("telegram".contains(appPart) || appPart.contains("telegram") || "tg".equals(appPart)) {
            targetApp = "Telegram";
            targetPkg = "org.telegram.messenger";
        }
        if (targetApp == null) return;

        String personLower = person.toLowerCase(Locale.ROOT);
        List<String> personVariants = expandNumberVariants(personLower);
        Map<String, String> prefMap = sPreferredChatNumber;
        int added = 0;
        for (ChatContactEntry c : sChatContacts) {
            int s = scoreMatchVariants(c.displayNameLower, c.initials, personVariants);
            if (s < 0) continue;

            // If user already picked a preferred number for this contact+app, discard non-selected numbers
            if (prefMap != null && c.phone != null && !c.phone.isEmpty()) {
                String learnedTail = prefMap.get(targetPkg + "|" + c.displayNameLower);
                if (learnedTail != null && !learnedTail.isEmpty()
                        && !learnedTail.equals(normalizePhoneTail(c.phone))) {
                    continue;
                }
            }

            Intent chatIntent = null;
            if ("WhatsApp".equals(targetApp)) {
                if (c.whatsappDataId > 0) {
                    Uri waUri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, c.whatsappDataId);
                    chatIntent = new Intent(Intent.ACTION_VIEW);
                    chatIntent.setDataAndType(waUri, "vnd.android.cursor.item/vnd.com.whatsapp.profile");
                    chatIntent.setPackage("com.whatsapp");
                } else if (c.phone != null) {
                    String digits = c.phone.replaceAll("[^0-9]", "");
                    if (digits.length() == 10) {
                        digits = "91" + digits;
                    }
                    if (!digits.isEmpty()) {
                        chatIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + digits));
                        chatIntent.setPackage("com.whatsapp");
                    }
                }
            } else if ("Messages".equals(targetApp) && c.phone != null) {
                chatIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("smsto:" + c.phone));
            } else if ("Telegram".equals(targetApp) && c.phone != null) {
                String digits = c.phone.replaceAll("[^0-9]", "");
                if (!digits.isEmpty()) {
                    chatIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/+" + digits));
                    chatIntent.setPackage("org.telegram.messenger");
                }
            }

            if (chatIntent == null) continue;
            chatIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            SearchItem item = new SearchItem();
            item.title = c.displayName + " in " + targetApp;
            item.subtitle = ("WhatsApp".equals(targetApp) && c.phone != null && !c.phone.isEmpty())
                    ? "Open WhatsApp chat • " + c.phone
                    : (c.phone != null && !c.phone.isEmpty()
                            ? "Open " + targetApp + " • " + c.phone
                            : "Open " + targetApp + " conversation");
            item.badge = "Chat";
            item.appPackage = targetPkg;
            item.folderKey = c.phone;
            item.intent = chatIntent;
            int learned = getLearnedBoost(qLower, c.displayNameLower, "Chat");
            item.score = computeRankScore(s, 50, learned);
            inMemoryResults.add(item);
            added++;
            if (added >= 8) break;
        }
    }

    private static AppEntry findBestAppForPlay(String appQueryLower, List<AppEntry> candidates) {
        if (candidates == null || candidates.isEmpty() || appQueryLower.isEmpty()) return null;
        AppEntry best = null;
        int bestScore = Integer.MAX_VALUE;
        for (AppEntry app : candidates) {
            int s = scoreMatch(app.titleLower, app.initials, appQueryLower);
            if (s >= 0 && s < bestScore) {
                bestScore = s;
                best = app;
            }
        }
        if (best != null) return best;
        // Fallback token match (handles minor typos like "apply music" -> "Apple Music")
        String[] tokens = appQueryLower.split("\\s+");
        for (AppEntry app : candidates) {
            for (String tok : tokens) {
                if (tok.length() >= 4 && app.titleLower.contains(tok)) {
                    return app;
                }
            }
        }
        return null;
    }

    private Intent buildGoogleIntent(String query) {
        Intent googleApp = new Intent(Intent.ACTION_WEB_SEARCH);
        googleApp.setPackage("com.google.android.googlequicksearchbox");
        googleApp.putExtra(SearchManager.QUERY, query);
        googleApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (getPackageManager().resolveActivity(googleApp, 0) != null) {
            return googleApp;
        }
        Uri uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(query));
        Intent i = new Intent(Intent.ACTION_VIEW, uri);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    private void openGoogleSearch(String query) {
        if (query == null || query.isEmpty()) return;
        runAfterUnlock(() -> {
            try {
                startActivity(buildGoogleIntent(query));
                finish();
            } catch (Exception ignored) {
            }
        });
    }

    private static final int REQ_CALL = 104;
    private SearchItem pendingCall;

    private Drawable whatsAppIcon() {
        Drawable d = iconCache.get("com.whatsapp");
        if (d == null) {
            try {
                d = getPackageManager().getApplicationIcon("com.whatsapp");
                iconCache.put("com.whatsapp", d);
            } catch (Exception ignored) {
            }
        }
        return d;
    }

    private void callContact(SearchItem item) {
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            pendingCall = item;
            requestPermissions(new String[]{Manifest.permission.CALL_PHONE}, REQ_CALL);
            return;
        }
        startCall(item, Intent.ACTION_CALL);
    }

    private void startCall(SearchItem item, String action) {
        recordLearnedPattern(currentQuery, item);
        Intent call = new Intent(action, Uri.fromParts("tel", item.contactPhone, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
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
        recordLearnedPattern(currentQuery, item);
        Intent chat = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, item.waDataId),
                        "vnd.android.cursor.item/vnd.com.whatsapp.profile")
                .setPackage("com.whatsapp")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        runAfterUnlock(() -> {
            try {
                startActivity(chat);
                finish();
            } catch (Exception e) {
                Toast.makeText(this, "Couldn't open WhatsApp", Toast.LENGTH_SHORT).show();
            }
        });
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
            Drawable icon = item.icon;
            if (icon == null && item.appPackage != null && !item.appPackage.isEmpty()) {
                // Per-activity icon for apps, so Phone and Contacts (same package) look different.
                android.content.ComponentName cn = (("App".equals(item.badge) || "Suggested".equals(item.badge)) && item.intent != null) ? item.intent.getComponent() : null;
                String iconKey = cn != null ? cn.flattenToShortString() : item.appPackage;
                icon = iconCache.get(iconKey);
                if (icon == null) {
                    try {
                        icon = cn != null ? getPackageManager().getActivityIcon(cn)
                                : getPackageManager().getApplicationIcon(item.appPackage);
                        iconCache.put(iconKey, icon);
                    } catch (Exception ignored) {
                    }
                }
            }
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
