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

package org.proninyaroslav.libretorrent.core.adblock;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceRequest;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.preference.PreferenceManager;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** Keeps the filter list of the browser, and its settings. */
public class AdBlocker {
    private static final String TAG = AdBlocker.class.getSimpleName();
    private static final String ASSET = "adblock/easylist.txt";
    private static final String LIST_URL = "https://easylist.to/easylist/easylist.txt";
    private static final long UPDATE_INTERVAL = TimeUnit.DAYS.toMillis(4);
    private static final long LOAD_TIMEOUT_MS = 20_000;
    private static final int MIN_FILTERS = 10_000;
    private static final String KEY_CHECKED = "browser_adblock_checked";
    private static final String KEY_SITES = "browser_adblock_allowed_sites";

    private static volatile AdBlocker INSTANCE;

    private final Context context;
    private final SharedPreferences pref;
    private final File file;
    private final CountDownLatch loaded = new CountDownLatch(1);
    private volatile FilterEngine engine;
    private volatile boolean enabled;
    private volatile Set<String> allowedSites;

    public static AdBlocker getInstance(@NonNull Context context) {
        if (INSTANCE == null) {
            synchronized (AdBlocker.class) {
                if (INSTANCE == null) {
                    INSTANCE = new AdBlocker(context.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private AdBlocker(Context context) {
        this.context = context;
        pref = PreferenceManager.getDefaultSharedPreferences(context);
        file = new File(context.getNoBackupFilesDir(), "easylist.txt");
        enabled = pref.getBoolean(context.getString(R.string.pref_key_browser_adblock), true);
        allowedSites = new HashSet<>(pref.getStringSet(KEY_SITES, Set.of()));
        var thread = new Thread(this::load, "adblock");
        thread.setDaemon(true);
        thread.start();
    }

    private void load() {
        try {
            long start = System.nanoTime();
            engine = open();
            Log.i(TAG, "Filters: " + engine.size() + ", loaded in " + (System.nanoTime() - start) / 1_000_000 + " ms");
        } catch (IOException e) {
            Log.e(TAG, "Unable to load the filters", e);
        } finally {
            loaded.countDown();
        }
        if (Math.abs(System.currentTimeMillis() - pref.getLong(KEY_CHECKED, 0)) > UPDATE_INTERVAL) {
            try {
                update();
            } catch (IOException e) {
                Log.w(TAG, "Unable to update the filters", e);
            }
        }
    }

    private FilterEngine open() throws IOException {
        if (file.isFile()) {
            try {
                var result = parse(new FileInputStream(file));
                if (result.size() >= MIN_FILTERS) {
                    return result;
                }
            } catch (IOException e) {
                Log.w(TAG, "Using the built-in filters", e);
            }
        }
        return parse(context.getAssets().open(ASSET));
    }

    private static FilterEngine parse(InputStream in) throws IOException {
        try (var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            var result = new FilterEngine();
            result.load(reader);
            return result;
        }
    }

    /** Downloads the current list. */
    @WorkerThread
    public synchronized void update() throws IOException {
        var tmp = new File(file.getPath() + ".tmp");
        try (var response = new HttpStack(new FetchConfig()).open(
                new Request.Builder().url(LIST_URL).build(), call -> {
                })) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("HTTP " + response.code());
            }
            try (var in = response.body().byteStream(); var out = new FileOutputStream(tmp)) {
                var buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                }
            }
            // An error page, or a list that was cut off
            var updated = parse(new FileInputStream(tmp));
            if (updated.size() < MIN_FILTERS || !tmp.renameTo(file)) {
                throw new IOException("Not a filter list");
            }
            engine = updated;
            pref.edit().putLong(KEY_CHECKED, System.currentTimeMillis()).apply();
        } finally {
            tmp.delete();
        }
    }

    /** The first page may be there before the filters. */
    public boolean isLoading() {
        return enabled && loaded.getCount() > 0;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        pref.edit().putBoolean(context.getString(R.string.pref_key_browser_adblock), enabled).apply();
    }

    public boolean isAllowed(@Nullable HttpUrl page) {
        return page != null && allowedSites.contains(FilterEngine.site(page));
    }

    /** @param allowed show the ads of this site */
    public void setAllowed(@NonNull HttpUrl page, boolean allowed) {
        var sites = new HashSet<>(allowedSites);
        if (allowed) {
            sites.add(FilterEngine.site(page));
        } else {
            sites.remove(FilterEngine.site(page));
        }
        allowedSites = sites;
        pref.edit().putStringSet(KEY_SITES, sites).apply();
    }

    /** @return the engine if it should be used for this page, or null */
    @Nullable
    public FilterEngine engineFor(@Nullable HttpUrl page) {
        return enabled && page != null && !isAllowed(page) ? engine : null;
    }

    /** Must not be called on the main thread, because the filters may still be loading. */
    @WorkerThread
    public boolean blocks(@NonNull WebResourceRequest request, @Nullable HttpUrl page) {
        if (!enabled || page == null || request.isForMainFrame() || isAllowed(page)) {
            return false;
        }
        try {
            loaded.await(LOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        var engine = this.engine;
        return engine != null && engine.blocks(request.getUrl().toString(), typeOf(request), page);
    }

    /** WebView doesn't tell what a request is for, but it can be guessed. */
    private static int typeOf(WebResourceRequest request) {
        String accept = null;
        for (var header : request.getRequestHeaders().entrySet()) {
            if (header.getKey().equalsIgnoreCase("Accept")) {
                accept = header.getValue();
            }
        }
        if (accept != null) {
            if (accept.startsWith("text/html")) {
                return FilterEngine.SUBDOCUMENT;
            }
            if (accept.startsWith("text/css")) {
                return FilterEngine.STYLESHEET;
            }
            if (accept.startsWith("image/")) {
                return FilterEngine.IMAGE;
            }
        }
        return typeOf(request.getUrl());
    }

    private static int typeOf(Uri url) {
        var path = url.getPath() == null ? "" : url.getPath().toLowerCase(Locale.ROOT);
        int dot = path.lastIndexOf('.');
        return switch (dot < 0 ? "" : path.substring(dot + 1)) {
            case "js", "mjs" -> FilterEngine.SCRIPT;
            case "css" -> FilterEngine.STYLESHEET;
            case "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico" -> FilterEngine.IMAGE;
            case "woff", "woff2", "ttf", "otf" -> FilterEngine.FONT;
            case "mp4", "webm", "m3u8", "ts", "m4s", "mp3", "m4a" -> FilterEngine.MEDIA;
            case "html", "htm" -> FilterEngine.SUBDOCUMENT;
            default -> FilterEngine.SCRIPT | FilterEngine.XHR | FilterEngine.OTHER;
        };
    }
}
