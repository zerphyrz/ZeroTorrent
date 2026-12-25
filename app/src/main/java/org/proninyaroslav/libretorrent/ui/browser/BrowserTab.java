/*
 * Copyright (C) 2026 ZeroTor contributors
 *
 * This file is part of ZeroTor, a fork of LibreTorrent.
 *
 * ZeroTor is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.browser;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import org.proninyaroslav.libretorrent.core.adblock.AdBlocker;
import org.proninyaroslav.libretorrent.core.adblock.FilterEngine;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import okhttp3.HttpUrl;

/** One tab of the browser with its page. */
class BrowserTab {
    interface Host {
        /** Address, title or progress of the tab have changed. */
        void onTabChanged(BrowserTab tab);

        void onPageFinished(BrowserTab tab);

        /** A link that isn't for a browser, such as magnet: or intent:. */
        void onExternalLink(BrowserTab tab, String url, boolean byUser);

        /** A page wants to open a window. */
        void onNewWindow(BrowserTab opener, Message result);

        /** The first address of a tab that was opened by a page. @return false to close it */
        boolean onPopup(BrowserTab opener, String url);

        void onDownload(BrowserTab tab, String url, String userAgent, String disposition, String type);

        void onFullScreen(View view, WebChromeClient.CustomViewCallback callback);

        void onExitFullScreen();

        boolean onChooseFile(ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params);

        void onCloseTab(BrowserTab tab);

        void onRendererGone(BrowserTab tab);
    }

    private static final int MAX_MEDIA = 30;
    private static final long[] HIDE_DELAYS = {0, 400, 1000, 2000, 4000, 8000};
    /** Video ads on YouTube are announced in the same data as the video, so they are removed there. */
    private static final String YOUTUBE_SCRIPT = """
            (() => {
              const drop = ['adPlacements', 'adSlots', 'playerAds', 'adBreakHeartbeatParams'];
              const prune = o => {
                if (o && typeof o === 'object') {
                  for (const r of [o, o.playerResponse, o.response]) {
                    if (r && typeof r === 'object') for (const k of drop) if (k in r) delete r[k];
                  }
                  if (Array.isArray(o)) for (const i of o) if (i && i.playerResponse) prune(i);
                }
                return o;
              };
              const parse = JSON.parse;
              JSON.parse = function () { return prune(parse.apply(this, arguments)); };
              const json = Response.prototype.json;
              Response.prototype.json = function () { return json.apply(this, arguments).then(prune); };
              let initial;
              try {
                Object.defineProperty(window, 'ytInitialPlayerResponse', {
                  configurable: true, get: () => initial, set: v => { initial = prune(v); }
                });
              } catch (e) {}
            })();""";
    /** Returns the classes and IDs that weren't there the last time. */
    private static final String COLLECT_SCRIPT = """
            (() => {
              const seen = window.__ztSeen || (window.__ztSeen = new Set()), found = [];
              const add = n => { if (!seen.has(n)) { seen.add(n); found.push(n); } };
              for (const e of document.querySelectorAll('[id],[class]')) {
                if (e.id) add('#' + e.id);
                for (const c of e.classList) add('.' + c);
              }
              return found.slice(0, 20000);
            })()""";

    final WebView view;
    private final Host host;
    private final AdBlocker blocker;
    private final Gson gson = new Gson();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> media = new LinkedHashSet<>();
    /** The page whose requests are being filtered. Read from other threads. */
    private volatile HttpUrl page;
    private BrowserTab opener;
    /** A page of the last session. It is loaded when the tab is shown. */
    private BrowserStore.Page restored;
    /** Opened by a page and not by the user. */
    private boolean window;
    private String mobileAgent;
    private boolean desktop;
    private boolean home = true;
    int progress = 100;
    int blocked;

    @SuppressLint("SetJavaScriptEnabled")
    BrowserTab(BrowserActivity activity) {
        host = activity;
        blocker = AdBlocker.getInstance(activity);
        view = new WebView(activity);
        view.setTag(this);
        view.setWebViewClient(new Client());
        view.setWebChromeClient(new Chrome());
        view.setDownloadListener((url, agent, disposition, type, length) ->
                host.onDownload(this, url, agent, disposition, type));
        activity.registerForContextMenu(view);

        var settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        // Some sites refuse to work in apps. This is the browser that the WebView is made of.
        mobileAgent = settings.getUserAgentString().replace("; wv)", ")").replace(" Version/4.0", "");
        settings.setUserAgentString(mobileAgent);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);
        if (blocker.isEnabled() && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, YOUTUBE_SCRIPT,
                    Set.of("https://www.youtube.com", "https://m.youtube.com", "https://www.youtube-nocookie.com"));
        }
    }

    void openedBy(BrowserTab opener) {
        this.opener = opener;
        window = true;
        home = false;
    }

    boolean isWindow() {
        return window;
    }

    void restore(BrowserStore.Page page) {
        restored = page;
        home = false;
    }

    void onShown() {
        view.onResume();
        if (restored != null) {
            load(restored.url);
        }
    }

    boolean isHome() {
        return home;
    }

    void showHome() {
        view.stopLoading();
        home = true;
        restored = null;
        host.onTabChanged(this);
    }

    void load(String url) {
        restored = null;
        home = false;
        view.loadUrl(url);
        host.onTabChanged(this);
    }

    String url() {
        if (restored != null) {
            return restored.url;
        }
        return home || view.getUrl() == null ? "" : view.getUrl();
    }

    String title() {
        if (restored != null) {
            return restored.toString();
        }
        return view.getTitle() == null ? "" : view.getTitle();
    }

    HttpUrl page() {
        return home ? null : page;
    }

    /** Links to streams and files that the page has loaded into its player. */
    List<String> media() {
        synchronized (media) {
            return new ArrayList<>(media);
        }
    }

    String userAgent() {
        return view.getSettings().getUserAgentString();
    }

    boolean isDesktop() {
        return desktop;
    }

    void setDesktop(boolean desktop) {
        this.desktop = desktop;
        view.getSettings().setUserAgentString(desktop
                ? mobileAgent.replaceFirst("\\([^)]*\\)", "(X11; Linux x86_64)").replace(" Mobile ", " ")
                : mobileAgent);
        view.reload();
    }

    void destroy() {
        handler.removeCallbacksAndMessages(null);
        view.stopLoading();
        view.destroy();
    }

    private void startPage(String url) {
        page = HttpUrl.parse(url);
        blocked = 0;
        synchronized (media) {
            media.clear();
        }
        handler.removeCallbacksAndMessages(null);
    }

    private static boolean isWeb(String url) {
        var lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("about:")
                || lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:");
    }

    private static boolean isMedia(Uri url) {
        var path = url.getPath() == null ? "" : url.getPath().toLowerCase(Locale.ROOT);
        return path.endsWith(".m3u8") || path.endsWith(".mpd") || path.endsWith(".mp4") || path.endsWith(".webm")
                || path.endsWith(".mkv") || path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".flac");
    }

    /** Hides ads that are part of the page. Pages add content all the time, so it is repeated. */
    private void hideAds() {
        handler.removeCallbacksAndMessages(null);
        if (blocker.isLoading()) {
            handler.postDelayed(this::hideAds, 200);
            return;
        }
        var engine = blocker.engineFor(page);
        if (engine == null) {
            return;
        }
        var current = page;
        inject(engine.selectorsFor(current));
        for (long delay : HIDE_DELAYS) {
            handler.postDelayed(() -> view.evaluateJavascript(COLLECT_SCRIPT, names -> {
                if (current != page || names == null) {
                    return;
                }
                try {
                    var parsed = gson.fromJson(names, String[].class);
                    if (parsed != null && parsed.length > 0) {
                        inject(engine.selectorsFor(current, Arrays.asList(parsed)));
                    }
                } catch (JsonParseException e) {
                    // The page has interfered
                }
            }), delay);
        }
    }

    private void inject(List<String> selectors) {
        if (selectors.isEmpty()) {
            return;
        }
        // One rule each: a browser drops the whole rule if it doesn't know one of the selectors
        var css = new StringBuilder();
        for (var selector : selectors) {
            css.append(selector).append("{display:none!important}\n");
        }
        view.evaluateJavascript("(() => { const s = document.createElement('style'); s.textContent = "
                + gson.toJson(css.toString())
                + "; (document.head || document.documentElement).appendChild(s); })()", null);
    }

    private class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
            var url = request.getUrl().toString();
            if (!request.isForMainFrame()) {
                return !isWeb(url);
            }
            if (!isWeb(url)) {
                host.onExternalLink(BrowserTab.this, url, request.hasGesture());
                return true;
            }
            return isUnwantedPopup(url);
        }

        private boolean isUnwantedPopup(String url) {
            if (opener == null || url.startsWith("about:")) {
                return false;
            }
            var from = opener;
            opener = null;
            if (host.onPopup(from, url)) {
                return false;
            }
            handler.post(() -> host.onCloseTab(BrowserTab.this));
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
            var url = request.getUrl();
            if (blocker.blocks(request, page)) {
                blocked++;
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
            if (!request.isForMainFrame() && isMedia(url)) {
                boolean added;
                synchronized (media) {
                    added = media.size() < MAX_MEDIA && media.add(url.toString());
                }
                if (added) {
                    handler.post(() -> host.onTabChanged(BrowserTab.this));
                }
            }
            return null;
        }

        @Override
        public void onPageStarted(WebView v, String url, Bitmap favicon) {
            if (isUnwantedPopup(url)) {
                v.stopLoading();
                return;
            }
            startPage(url);
            host.onTabChanged(BrowserTab.this);
        }

        @Override
        public void onPageCommitVisible(WebView v, String url) {
            hideAds();
        }

        @Override
        public void onPageFinished(WebView v, String url) {
            hideAds();
            host.onPageFinished(BrowserTab.this);
        }

        @Override
        public void doUpdateVisitedHistory(WebView v, String url, boolean isReload) {
            // Pages can change the address without loading
            var current = HttpUrl.parse(url);
            if (current != null) {
                page = current;
            }
            host.onTabChanged(BrowserTab.this);
        }

        @Override
        public void onReceivedSslError(WebView v, SslErrorHandler ssl, SslError error) {
            ssl.cancel();
        }

        @Override
        public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
            host.onRendererGone(BrowserTab.this);
            return true;
        }
    }

    private class Chrome extends WebChromeClient {
        @Override
        public void onProgressChanged(WebView v, int value) {
            progress = value;
            host.onTabChanged(BrowserTab.this);
        }

        @Override
        public void onReceivedTitle(WebView v, String title) {
            host.onTabChanged(BrowserTab.this);
        }

        @Override
        public boolean onCreateWindow(WebView v, boolean isDialog, boolean isUserGesture, @NonNull Message result) {
            if (!isUserGesture) {
                return false;
            }
            host.onNewWindow(BrowserTab.this, result);
            return true;
        }

        @Override
        public void onCloseWindow(WebView window) {
            host.onCloseTab(BrowserTab.this);
        }

        @Override
        public void onShowCustomView(View v, CustomViewCallback callback) {
            host.onFullScreen(v, callback);
        }

        @Override
        public void onHideCustomView() {
            host.onExitFullScreen();
        }

        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
            return host.onChooseFile(callback, params);
        }
    }

    /** @return true if a new window for this address is probably an ad */
    static boolean isUnwanted(FilterEngine engine, HttpUrl from, HttpUrl to) {
        return engine != null && engine.blocks(to.toString(), FilterEngine.POPUP | FilterEngine.SUBDOCUMENT, from);
    }
}
