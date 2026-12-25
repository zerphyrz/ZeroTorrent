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

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Message;
import android.view.ContextMenu;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.widget.ArrayAdapter;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.adblock.AdBlocker;
import org.proninyaroslav.libretorrent.core.adblock.FilterEngine;
import org.proninyaroslav.libretorrent.databinding.ActivityBrowserBinding;
import org.proninyaroslav.libretorrent.ui.base.ThemeActivity;
import org.proninyaroslav.libretorrent.ui.downloads.DownloaderActivity;
import org.proninyaroslav.libretorrent.ui.video.VideoActivity;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import okhttp3.HttpUrl;

/** A small browser that blocks ads and passes videos and files to the downloader. */
public class BrowserActivity extends ThemeActivity implements BrowserTab.Host {
    private static final String SEARCH = "https://duckduckgo.com/?q=";
    private static final int ID_OPEN = 1;
    private static final int ID_DOWNLOAD = 2;
    private static final int ID_COPY = 3;
    private static final int ID_DOWNLOAD_IMAGE = 4;

    private ActivityBrowserBinding binding;
    private BrowserStore store;
    private AdBlocker blocker;
    private final List<BrowserTab> tabs = new ArrayList<>();
    private int current;
    private View fullScreen;
    private WebChromeClient.CustomViewCallback fullScreenCallback;
    private ValueCallback<Uri[]> fileCallback;
    private ActivityResultLauncher<Intent> fileChooser;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        fileChooser = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(WebChromeClient.FileChooserParams
                        .parseResult(result.getResultCode(), result.getData()));
                fileCallback = null;
            }
        });
        store = new BrowserStore(this);
        blocker = AdBlocker.getInstance(this);
        binding = ActivityBrowserBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            binding.content.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        binding.address.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_GO || event != null && event.getAction() == 0) {
                go(v.getText().toString());
            }
            return true;
        });
        binding.address.setOnFocusChangeListener((v, focused) -> show());
        binding.reload.setOnClickListener(v -> {
            if (tab().progress < 100) {
                tab().view.stopLoading();
            } else if (!tab().isHome()) {
                tab().view.reload();
            }
        });
        binding.close.setOnClickListener(v -> finish());
        binding.back.setOnClickListener(v -> back());
        binding.forward.setOnClickListener(v -> tab().view.goForward());
        binding.video.setOnClickListener(v -> chooseMedia());
        binding.tabs.setOnClickListener(v -> chooseTab());
        binding.menu.setOnClickListener(this::showMenu);
        binding.bookmarks.setOnItemClickListener((parent, v, position, id) ->
                tab().load(((BrowserStore.Page) parent.getItemAtPosition(position)).url));
        binding.bookmarks.setOnItemLongClickListener((parent, v, position, id) -> {
            var page = (BrowserStore.Page) parent.getItemAtPosition(position);
            new MaterialAlertDialogBuilder(this)
                    .setMessage(getString(R.string.browser_remove_bookmark_question, page.toString()))
                    .setPositiveButton(R.string.http_remove, (d, w) -> {
                        store.removeBookmark(page.url);
                        showBookmarks();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return true;
        });
        binding.bookmarks.setEmptyView(binding.noBookmarks);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (fullScreen != null) {
                    onExitFullScreen();
                } else if (!back()) {
                    finish();
                }
            }
        });

        for (var page : store.tabs()) {
            var tab = new BrowserTab(this);
            tabs.add(tab);
            if (!page.url.isEmpty()) {
                tab.restore(page);
            }
        }
        if (tabs.isEmpty()) {
            tabs.add(new BrowserTab(this));
        }
        select(Math.min(Math.max(0, store.currentTab()), tabs.size() - 1));
        openIntent(getIntent());
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        openIntent(intent);
    }

    private void openIntent(Intent intent) {
        var url = intent.getDataString();
        if (url != null && URLUtil.isNetworkUrl(url)) {
            intent.setData(null);
            openTab(url);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        var pages = new ArrayList<BrowserStore.Page>();
        for (var tab : tabs) {
            pages.add(new BrowserStore.Page(tab.url(), tab.title()));
        }
        store.tabs(pages, current);
        CookieManager.getInstance().flush();
        for (var tab : tabs) {
            tab.view.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        tab().view.onResume();
    }

    @Override
    protected void onDestroy() {
        for (var tab : tabs) {
            binding.pages.removeView(tab.view);
            tab.destroy();
        }
        tabs.clear();
        super.onDestroy();
    }

    private BrowserTab tab() {
        return tabs.get(current);
    }

    private void select(int index) {
        current = index;
        binding.pages.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            if (i != index) {
                tabs.get(i).view.onPause();
            }
        }
        binding.pages.addView(tab().view, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        tab().onShown();
        // Without a page to focus, the system would choose the address bar
        leaveAddress();
        tab().view.requestFocus();
        show();
    }

    private void openTab(@Nullable String url) {
        // An empty tab is as good as a new one
        if (!tab().isHome()) {
            tabs.add(current + 1, new BrowserTab(this));
            select(current + 1);
        }
        if (url != null) {
            tab().load(url);
        }
    }

    private void closeTab(int index) {
        var tab = tabs.remove(index);
        binding.pages.removeView(tab.view);
        tab.destroy();
        if (tabs.isEmpty()) {
            tabs.add(new BrowserTab(this));
        }
        select(Math.max(0, index <= current ? current - 1 : current));
    }

    private boolean back() {
        var tab = tab();
        if (binding.address.hasFocus()) {
            leaveAddress();
            return true;
        }
        if (tab.isHome()) {
            return false;
        }
        if (tab.view.canGoBack()) {
            tab.view.goBack();
        } else if (tab.isWindow() && tabs.size() > 1) {
            closeTab(current);
        } else {
            tab.showHome();
        }
        return true;
    }

    private void leaveAddress() {
        binding.address.clearFocus();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(binding.address.getWindowToken(), 0);
    }

    private void go(String text) {
        text = text.trim();
        if (text.isEmpty()) {
            return;
        }
        leaveAddress();
        var lower = text.toLowerCase(Locale.ROOT);
        if (lower.startsWith("magnet:")) {
            onExternalLink(tab(), text, true);
        } else {
            tab().load(toUrl(text));
        }
    }

    static String toUrl(String text) {
        if (text.matches("(?i)https?://\\S+")) {
            return text;
        }
        // "example.com/a", "localhost:8080" or "10.0.0.1", but not "3.5" or "what is a.b"
        if (text.matches("(?i)(?:[\\w-]+\\.)+[a-z][\\w-]+(?::\\d+)?(?:[/?#]\\S*)?")) {
            return "https://" + text;
        }
        if (text.matches("(?i)(?:localhost|\\d+\\.\\d+\\.\\d+\\.\\d+)(?::\\d+)?(?:[/?#]\\S*)?")) {
            return "http://" + text;
        }
        return SEARCH + Uri.encode(text);
    }

    private void show() {
        var tab = tab();
        boolean home = tab.isHome();
        if (!binding.address.hasFocus()) {
            binding.address.setText(tab.url());
        }
        binding.progress.setVisibility(!home && tab.progress < 100 ? View.VISIBLE : View.INVISIBLE);
        binding.progress.setProgressCompat(tab.progress, false);
        boolean loading = !home && tab.progress < 100;
        binding.reload.setIconResource(loading ? R.drawable.ic_close_24px : R.drawable.ic_refresh_24px);
        binding.reload.setContentDescription(getString(loading ? R.string.browser_stop : R.string.browser_reload));
        binding.reload.setEnabled(!home);
        binding.back.setEnabled(!home);
        binding.forward.setEnabled(!home && tab.view.canGoForward());
        binding.video.setEnabled(!home);
        int found = tab.media().size();
        binding.video.setText(!home && found > 0
                ? getString(R.string.browser_download_count, found) : getString(R.string.http_download));
        binding.tabs.setText(String.format(Locale.getDefault(), "%d", tabs.size()));
        binding.tabs.setContentDescription(getResources().getQuantityString(
                R.plurals.browser_tabs, tabs.size(), tabs.size()));
        binding.pages.setVisibility(home ? View.INVISIBLE : View.VISIBLE);
        if (home && binding.home.getVisibility() != View.VISIBLE) {
            showBookmarks();
        }
        binding.home.setVisibility(home ? View.VISIBLE : View.GONE);
    }

    private void showBookmarks() {
        binding.bookmarks.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                store.bookmarks()));
    }

    private void showMenu(View anchor) {
        var popup = new PopupMenu(this, anchor);
        popup.inflate(R.menu.browser);
        var menu = popup.getMenu();
        var tab = tab();
        var page = tab.page();
        menu.findItem(R.id.bookmark).setVisible(page != null)
                .setTitle(store.isBookmark(tab.url()) ? R.string.browser_remove_bookmark : R.string.browser_add_bookmark);
        menu.findItem(R.id.share).setVisible(page != null);
        menu.findItem(R.id.desktop).setVisible(page != null).setChecked(tab.isDesktop());
        menu.findItem(R.id.adblock).setChecked(blocker.isEnabled());
        menu.findItem(R.id.adblock_site).setVisible(page != null && blocker.isEnabled())
                .setChecked(!blocker.isAllowed(page))
                .setTitle(getString(R.string.browser_adblock_site, tab.blocked));
        popup.setOnMenuItemClickListener(item -> {
            onMenu(item.getItemId());
            return true;
        });
        popup.show();
    }

    private void onMenu(int id) {
        var tab = tab();
        if (id == R.id.new_tab) {
            openTab(null);
            binding.address.requestFocus();
            binding.address.post(() -> ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showSoftInput(binding.address, 0));
        } else if (id == R.id.bookmark) {
            if (store.isBookmark(tab.url())) {
                store.removeBookmark(tab.url());
            } else {
                store.addBookmark(tab.url(), tab.title());
                message(R.string.browser_bookmark_added);
            }
        } else if (id == R.id.history) {
            showHistory();
        } else if (id == R.id.share) {
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, tab.url()), null));
        } else if (id == R.id.desktop) {
            tab.setDesktop(!tab.isDesktop());
        } else if (id == R.id.adblock) {
            blocker.setEnabled(!blocker.isEnabled());
            reload();
        } else if (id == R.id.adblock_site) {
            blocker.setAllowed(tab.page(), !blocker.isAllowed(tab.page()));
            reload();
        } else if (id == R.id.update_filters) {
            updateFilters();
        } else if (id == R.id.clear_data) {
            new MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.browser_clear_question)
                    .setPositiveButton(R.string.browser_clear, (d, w) -> clearData())
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }
    }

    private void reload() {
        if (!tab().isHome()) {
            tab().view.reload();
        }
    }

    private void showHistory() {
        var pages = store.history();
        if (pages.isEmpty()) {
            message(R.string.browser_no_history);
            return;
        }
        var titles = new String[pages.size()];
        for (int i = 0; i < titles.length; i++) {
            titles[i] = pages.get(i).toString();
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.browser_history)
                .setItems(titles, (d, i) -> tab().load(pages.get(i).url))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void updateFilters() {
        message(R.string.browser_updating_filters);
        new Thread(() -> {
            int text = R.string.browser_filters_updated;
            try {
                blocker.update();
            } catch (IOException e) {
                text = R.string.browser_filters_failed;
            }
            int result = text;
            runOnUiThread(() -> message(result));
        }).start();
    }

    private void clearData() {
        store.clearHistory();
        CookieManager.getInstance().removeAllCookies(null);
        WebStorage.getInstance().deleteAllData();
        for (var tab : tabs) {
            tab.view.clearCache(true);
            tab.view.clearFormData();
            tab.view.clearHistory();
        }
        message(R.string.browser_cleared);
    }

    private void message(@StringRes int text) {
        if (!isDestroyed()) {
            Snackbar.make(binding.snackbars, text, Snackbar.LENGTH_SHORT).show();
        }
    }

    private void chooseTab() {
        var titles = new String[tabs.size()];
        for (int i = 0; i < titles.length; i++) {
            var tab = tabs.get(i);
            titles[i] = tab.isHome() ? getString(R.string.browser_new_tab)
                    : tab.title().isEmpty() ? tab.url() : tab.title();
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(getResources().getQuantityString(R.plurals.browser_tabs, tabs.size(), tabs.size()))
                .setSingleChoiceItems(titles, current, (d, i) -> {
                    d.dismiss();
                    select(i);
                })
                .setPositiveButton(R.string.browser_new_tab, (d, w) -> openTab(null))
                .setNegativeButton(R.string.browser_close_tab, (d, w) -> closeTab(current))
                .show();
    }

    /** Offers the page to yt-dlp, and the streams that its player has loaded. */
    private void chooseMedia() {
        var tab = tab();
        var links = tab.media();
        if (links.isEmpty()) {
            getVideo(tab);
            return;
        }
        var titles = new ArrayList<String>();
        titles.add(getString(R.string.browser_video_of_page));
        for (var link : links) {
            var uri = Uri.parse(link);
            titles.add(getString(R.string.browser_media, uri.getLastPathSegment(), uri.getHost()));
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.http_download)
                .setItems(titles.toArray(new String[0]), (d, i) -> {
                    if (i == 0) {
                        getVideo(tab);
                    } else {
                        download(tab, links.get(i - 1), null);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void getVideo(BrowserTab tab) {
        startActivity(new Intent(this, VideoActivity.class)
                .setData(Uri.parse(tab.url()))
                .putExtra(VideoActivity.EXTRA_USER_AGENT, tab.userAgent()));
    }

    private void download(BrowserTab tab, String url, @Nullable String name) {
        if (!URLUtil.isNetworkUrl(url)) {
            message(R.string.browser_not_downloadable);
            return;
        }
        var headers = new Bundle();
        headers.putString("User-Agent", tab.userAgent());
        if (URLUtil.isNetworkUrl(tab.url())) {
            headers.putString("Referer", tab.url().replaceFirst("#.*", ""));
        }
        var cookies = CookieManager.getInstance().getCookie(url);
        if (cookies != null) {
            headers.putString("Cookie", cookies);
        }
        startActivity(new Intent(this, DownloaderActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse(url))
                .putExtra("extra_filename", name)
                .putExtra("extra_headers", headers));
    }

    @Override
    public void onCreateContextMenu(ContextMenu menu, View v, ContextMenu.ContextMenuInfo info) {
        super.onCreateContextMenu(menu, v, info);
        if (!(v instanceof WebView web) || !(web.getTag() instanceof BrowserTab tab)) {
            return;
        }
        var hit = web.getHitTestResult();
        var target = hit.getExtra();
        boolean image = hit.getType() == WebView.HitTestResult.IMAGE_TYPE;
        boolean link = hit.getType() == WebView.HitTestResult.SRC_ANCHOR_TYPE;
        boolean imageLink = hit.getType() == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        if (target == null || !image && !link && !imageLink) {
            return;
        }
        if (imageLink) {
            // For a picture in a link, the result only has the picture
            var message = new android.os.Handler(getMainLooper(), m -> {
                var url = m.getData().getString("url");
                if (url != null) {
                    linkDialog(tab, url, target);
                }
                return true;
            }).obtainMessage();
            web.requestFocusNodeHref(message);
            return;
        }
        menu.setHeaderTitle(target);
        if (link) {
            menu.add(Menu.NONE, ID_OPEN, Menu.NONE, R.string.browser_open_in_tab)
                    .setOnMenuItemClickListener(i -> linkAction(tab, ID_OPEN, target, null));
        }
        menu.add(Menu.NONE, ID_DOWNLOAD, Menu.NONE, R.string.http_download)
                .setOnMenuItemClickListener(i -> linkAction(tab, ID_DOWNLOAD, target, null));
        menu.add(Menu.NONE, ID_COPY, Menu.NONE, R.string.http_copy_link)
                .setOnMenuItemClickListener(i -> linkAction(tab, ID_COPY, target, null));
    }

    private void linkDialog(BrowserTab tab, String url, String image) {
        var items = new CharSequence[]{getString(R.string.browser_open_in_tab), getString(R.string.http_download),
                getString(R.string.http_copy_link), getString(R.string.browser_download_image)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(url)
                .setItems(items, (d, i) -> linkAction(tab, i + 1, url, image))
                .show();
    }

    private boolean linkAction(BrowserTab tab, int action, String url, @Nullable String image) {
        switch (action) {
            case ID_OPEN -> openTab(url);
            case ID_DOWNLOAD -> download(tab, url, null);
            case ID_DOWNLOAD_IMAGE -> download(tab, image, null);
            default -> ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText(url, url));
        }
        return true;
    }

    @Override
    public void onTabChanged(BrowserTab tab) {
        if (!tabs.isEmpty() && tab == tab()) {
            show();
        }
    }

    @Override
    public void onPageFinished(BrowserTab tab) {
        if (URLUtil.isNetworkUrl(tab.url())) {
            store.visited(tab.url(), tab.title());
        }
    }

    @Override
    public void onExternalLink(BrowserTab tab, String url, boolean byUser) {
        if (url.toLowerCase(Locale.ROOT).startsWith("magnet:")) {
            startActivity(new Intent(this, DownloaderActivity.class).setData(Uri.parse(url)));
            return;
        }
        if (!byUser) {
            return;
        }
        Intent intent;
        try {
            intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
        } catch (java.net.URISyntaxException e) {
            return;
        }
        var fallback = intent.getStringExtra("browser_fallback_url");
        if (fallback != null && URLUtil.isNetworkUrl(fallback)) {
            tab.load(fallback);
            return;
        }
        // A page may only start what is meant to be started by pages
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        intent.setComponent(null);
        intent.setSelector(null);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.setClipData(null);
        new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.browser_open_app_question, tab.page() == null ? "" : tab.page().host()))
                .setPositiveButton(R.string.browser_open_app, (d, w) -> {
                    try {
                        startActivity(intent);
                    } catch (ActivityNotFoundException | SecurityException e) {
                        message(R.string.browser_no_app);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @Override
    public void onNewWindow(BrowserTab opener, Message result) {
        var tab = new BrowserTab(this);
        tab.openedBy(opener);
        tabs.add(current + 1, tab);
        select(current + 1);
        ((WebView.WebViewTransport) result.obj).setWebView(tab.view);
        result.sendToTarget();
    }

    @Override
    public boolean onPopup(BrowserTab opener, String url) {
        var from = opener.page();
        var to = HttpUrl.parse(url);
        var engine = blocker.engineFor(from);
        if (engine == null || to == null || !tabs.contains(opener)) {
            return true;
        }
        if (BrowserTab.isUnwanted(engine, from, to)) {
            return false;
        }
        // Many sites open ads whatever is clicked. A real link points to where the window goes.
        var hit = opener.view.getHitTestResult();
        if (FilterEngine.site(from).equals(FilterEngine.site(to))
                || hit.getType() == WebView.HitTestResult.SRC_ANCHOR_TYPE
                || hit.getType() == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            return true;
        }
        Snackbar.make(binding.snackbars, getString(R.string.browser_popup_blocked, to.host()), Snackbar.LENGTH_LONG)
                .setAction(R.string.browser_open, v -> openTab(url))
                .show();
        return false;
    }

    @Override
    public void onDownload(BrowserTab tab, String url, String userAgent, String disposition, String type) {
        download(tab, url, URLUtil.guessFileName(url, disposition, type));
        // The window was only opened for the file
        if (tab.view.getUrl() == null && tabs.size() > 1) {
            onCloseTab(tab);
        }
    }

    @Override
    public void onCloseTab(BrowserTab tab) {
        int index = tabs.indexOf(tab);
        if (index >= 0) {
            closeTab(index);
        }
    }

    @Override
    public void onRendererGone(BrowserTab tab) {
        int index = tabs.indexOf(tab);
        if (index < 0) {
            return;
        }
        // A page has crashed or used up the memory; the app goes on
        var url = tab.url();
        binding.pages.removeView(tab.view);
        tab.destroy();
        tabs.set(index, new BrowserTab(this));
        select(current);
        Snackbar.make(binding.snackbars, R.string.browser_crashed, Snackbar.LENGTH_LONG)
                .setAction(R.string.browser_reload, v -> openTab(url))
                .show();
    }

    @Override
    public void onFullScreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (fullScreen != null) {
            callback.onCustomViewHidden();
            return;
        }
        fullScreen = view;
        fullScreenCallback = callback;
        binding.getRoot().addView(view, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        var controller = WindowCompat.getInsetsController(getWindow(), view);
        controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(WindowInsetsCompat.Type.systemBars());
    }

    @Override
    public void onExitFullScreen() {
        if (fullScreen == null) {
            return;
        }
        binding.getRoot().removeView(fullScreen);
        WindowCompat.getInsetsController(getWindow(), binding.getRoot()).show(WindowInsetsCompat.Type.systemBars());
        fullScreen = null;
        var callback = fullScreenCallback;
        fullScreenCallback = null;
        callback.onCustomViewHidden();
    }

    @Override
    public boolean onChooseFile(ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params) {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
        }
        fileCallback = callback;
        try {
            fileChooser.launch(params.createIntent());
            return true;
        } catch (ActivityNotFoundException e) {
            fileCallback = null;
            return false;
        }
    }
}
