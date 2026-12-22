package com.ab.pocospotlight.ui;

import com.ab.pocospotlight.*;
import com.ab.pocospotlight.health.DebugLog;
import com.ab.pocospotlight.search.LiveSearch;
import com.ab.pocospotlight.search.SearchMemory;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Google's own results page in a small panel above the search results, while the internet works.
 * LiveSearch decides what may be looked up. The web view is made on first use, after the normal results
 * are drawn, and freed a minute after search closes. Main thread only. Never logs what was searched.
 */
public final class LiveGooglePanel {

    private static final String PREF_ENABLED = "live_google_results";
    private static final long TYPING_PAUSE_MS = 500;
    private static final long LOAD_TIMEOUT_MS = 5_000;
    private static final long KEEP_AFTER_CLOSE_MS = 60_000;
    private static final int READY_PROGRESS = 80; // percent
    private static final float SHARE_OF_SPACE = 0.45f; // the rest is for the result rows

    private final Activity act;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final View card;
    private final TextView title;
    private final FrameLayout holder;

    private WebView web;
    private boolean unavailable;  // no usable web view on this phone
    private String wanted;        // waiting for the typing pause
    private String loading;       // being fetched
    private String loadingUrl;
    private String shown;         // on the page now
    private long loadStartedAt;

    private final Runnable loadWanted = this::load;
    private final Runnable giveUp = () -> fail("timed out");
    private final Runnable release = this::release;

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(SearchMemory.PREFS_NAME, Context.MODE_PRIVATE).getBoolean(PREF_ENABLED, true);
    }

    /** The "Live Google Results" toggle. Returns the new state. */
    public static boolean toggle(Context ctx) {
        boolean on = !isEnabled(ctx);
        ctx.getSharedPreferences(SearchMemory.PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(PREF_ENABLED, on).apply();
        return on;
    }

    public LiveGooglePanel(Activity act, java.util.function.Consumer<String> openInGoogleApp) {
        this.act = act;
        card = act.findViewById(R.id.live_google_card);
        title = act.findViewById(R.id.live_google_title);
        holder = act.findViewById(R.id.live_google_holder);
        card.setClipToOutline(true);
        title.setOnClickListener(v -> {
            if (shown != null) openInGoogleApp.accept(shown);
        });
        // A fixed share of the space above the search bar, followed as the keyboard opens and closes.
        ((View) card.getParent()).addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int height = Math.round((b - t) * SHARE_OF_SPACE);
            ViewGroup.LayoutParams lp = card.getLayoutParams();
            if (height <= 0 || lp.height == height) return;
            lp.height = height;
            card.post(() -> card.setLayoutParams(lp)); // not during this layout pass
        });
    }

    /** A key was pressed: whatever was waiting to be sent is out of date. The old page stays until settled. */
    public void typing() {
        main.removeCallbacks(loadWanted);
        wanted = null;
    }

    /** Every on-device result is in. query: what may be looked up, or null for nothing; typedAt: uptime of the last key. */
    public void settled(String query, long typedAt) {
        main.removeCallbacks(loadWanted);
        wanted = query;
        if (query == null) hide();
        else main.postDelayed(loadWanted, Math.max(0, typedAt + TYPING_PAUSE_MS - SystemClock.uptimeMillis()));
    }

    public void hide() {
        typing();
        main.removeCallbacks(giveUp);
        card.setVisibility(View.GONE);
        if (web == null) return;
        if (loading != null) {
            web.stopLoading();
            loading = null;
            shown = null; // the page is neither the old one nor the new one
        }
        web.onPause();
    }

    /** Another app or the lock screen is in front: the page stops running. */
    public void pause() {
        typing();
        if (web != null) web.onPause();
    }

    public void resume() {
        if (web != null && card.getVisibility() == View.VISIBLE) web.onResume();
    }

    /** Search closed: nothing shows, and the memory goes back unless it is opened again soon. */
    public void closed() {
        hide();
        main.removeCallbacks(release);
        main.postDelayed(release, KEEP_AFTER_CLOSE_MS);
    }

    public void release() {
        hide();
        main.removeCallbacks(release);
        shown = null;
        if (web == null) return;
        holder.removeView(web);
        web.destroy();
        web = null;
    }

    public boolean contains(MotionEvent ev) {
        Rect r = new Rect();
        return card.getVisibility() == View.VISIBLE && card.getGlobalVisibleRect(r)
                && r.contains((int) ev.getRawX(), (int) ev.getRawY());
    }

    private void load() {
        String query = wanted;
        wanted = null;
        if (query == null) return;
        if (unavailable || !isEnabled(act) || isLocked() || !isOnline()) {
            hide();
            return;
        }
        main.removeCallbacks(release);
        if (query.equals(loading)) return;
        if (loading == null && query.equals(shown) && web != null) {
            web.onResume();
            card.setVisibility(View.VISIBLE);
            return;
        }
        if (web == null && !create()) return;
        web.onResume();
        loading = query;
        loadingUrl = "https://www.google.com/search?q=" + Uri.encode(query);
        loadStartedAt = SystemClock.uptimeMillis();
        main.removeCallbacks(giveUp);
        main.postDelayed(giveUp, LOAD_TIMEOUT_MS);
        web.loadUrl(loadingUrl);
    }

    private void ready(String url) {
        if (loading == null) return;
        // A cancelled earlier search can still report in: do not show it under the new search's name.
        Uri page = url != null ? Uri.parse(url) : null;
        String of = page != null && page.isHierarchical() ? page.getQueryParameter("q") : null;
        if (of != null && "/search".equals(page.getPath()) && !of.equals(loading)) return;
        main.removeCallbacks(giveUp);
        shown = loading;
        loading = null;
        title.setText("Google  •  " + shown);
        card.setVisibility(View.VISIBLE);
        DebugLog.i("live", "Google page ready in " + (SystemClock.uptimeMillis() - loadStartedAt) + " ms");
    }

    private void fail(String why) {
        DebugLog.i("live", "Google page " + why);
        hide();
    }

    private boolean create() {
        long t0 = SystemClock.uptimeMillis();
        boolean night = (act.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        try {
            // The page follows its context's theme for light or dark; the search screen's own theme is always dark.
            web = new WebView(new ContextThemeWrapper(act, night ? android.R.style.Theme_Material
                    : android.R.style.Theme_Material_Light));
        } catch (Throwable t) { // web view missing, switched off, or being updated
            unavailable = true;
            DebugLog.e("live", "no web view", t);
            return false;
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);
        web.setBackgroundColor(act.getColor(R.color.sp_bg));
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int progress) {
                if (progress >= READY_PROGRESS) ready(view.getUrl());
            }
        });
        holder.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        DebugLog.i("live", "web view made in " + (SystemClock.uptimeMillis() - t0) + " ms");
        return true;
    }

    private final class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (!request.isForMainFrame()) return false;
            String outside = LiveSearch.outsideUrl(request.getUrl().toString());
            if (outside == null) return false;
            if (request.hasGesture()) openOutside(outside); // only a tap may leave the panel, never the page by itself
            return true;
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) { ready(url); }

        @Override
        public void onPageFinished(WebView view, String url) { ready(url); }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame() && loading != null && request.getUrl().toString().equals(loadingUrl)) {
                fail("failed, code " + error.getErrorCode());
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            DebugLog.i("live", "web view process ended");
            if (view == web) release();
            return true; // handled: without this Android closes the whole app
        }
    }

    private void openOutside(String link) {
        try {
            Uri uri = Uri.parse(link);
            if ("intent".equalsIgnoreCase(uri.getScheme())) { // never run a page's intent, only its web address
                String fallback = Intent.parseUri(link, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url");
                if (fallback == null) return;
                uri = Uri.parse(fallback);
            }
            String scheme = uri.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) return;
            act.startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            act.finish();
        } catch (Exception e) {
            DebugLog.i("live", "could not open a result: " + e.getClass().getSimpleName());
        }
    }

    private boolean isLocked() {
        KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    /** Android has checked that this connection reaches the internet; Wi-Fi without internet does not count. */
    private boolean isOnline() {
        ConnectivityManager cm = (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network n = cm != null ? cm.getActiveNetwork() : null;
        NetworkCapabilities c = n != null ? cm.getNetworkCapabilities(n) : null;
        return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }
}
