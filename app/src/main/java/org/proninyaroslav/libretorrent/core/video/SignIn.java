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

package org.proninyaroslav.libretorrent.core.video;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.WebSettings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * What the browser knows about a site.
 *
 * @param cookies   as in the Cookie header
 * @param userAgent cookies are often tied to the browser that they were given to
 */
public record SignIn(@NonNull String cookies, @Nullable String userAgent) {
    /** May take a while, because it can start the engine of the browser. Not for the main thread. */
    @Nullable
    public static SignIn fromBrowser(@NonNull Context context, @NonNull String url) throws InterruptedException {
        var dir = new File(context.getApplicationInfo().dataDir, "app_webview");
        if (!new File(dir, "Default/Cookies").exists() && !new File(dir, "Cookies").exists()) {
            return null;
        }
        var result = new CompletableFuture<SignIn>();
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                var cookies = CookieManager.getInstance().getCookie(url);
                result.complete(TextUtils.isEmpty(cookies) ? null
                        : new SignIn(cookies, WebSettings.getDefaultUserAgent(context)));
            } catch (RuntimeException e) {
                // There is no WebView, or it is being updated
                result.complete(null);
            }
        });
        try {
            return result.get();
        } catch (ExecutionException e) {
            return null;
        }
    }
}
