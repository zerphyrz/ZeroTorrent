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

package org.proninyaroslav.libretorrent.ui.downloads;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import okhttp3.HttpUrl;

/**
 * What the browser extension sends: {@code zerotor://download?url=...&name=...&referer=...} or
 * {@code zerotor://video?url=...}. Any website can open such a link, so it must never start
 * anything without asking.
 */
final class BrowserLink {
    private static final String SCHEME = "zerotor://";
    private static final int MAX_HEADER = 32_768;

    final boolean video;
    final String url;
    @Nullable
    final String name;
    @Nullable
    final String referer;
    @Nullable
    final String userAgent;
    @Nullable
    final String cookies;

    private BrowserLink(HttpUrl link, HttpUrl url) {
        video = link.host().equals("video");
        this.url = url.toString();
        name = link.queryParameter("name");
        referer = header(link, "referer");
        userAgent = header(link, "ua");
        cookies = header(link, "cookies");
    }

    static boolean is(@Nullable String link) {
        return link != null && link.regionMatches(true, 0, SCHEME, 0, SCHEME.length());
    }

    /** @return null if it isn't valid */
    @Nullable
    static BrowserLink parse(@NonNull String text) {
        if (!is(text)) {
            return null;
        }
        var link = HttpUrl.parse("https://" + text.substring(SCHEME.length()));
        if (link == null || !link.host().equals("video") && !link.host().equals("download")) {
            return null;
        }
        var address = link.queryParameter("url");
        var url = address == null ? null : HttpUrl.parse(address);
        return url == null ? null : new BrowserLink(link, url);
    }

    /** Leaves out what isn't allowed in a header, and what could add another one. */
    @Nullable
    private static String header(HttpUrl link, String key) {
        var value = link.queryParameter(key);
        if (value == null || value.isEmpty() || value.length() > MAX_HEADER) {
            return null;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < ' ' || c > '~') {
                return null;
            }
        }
        return value;
    }
}
