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

import androidx.annotation.NonNull;

import java.util.List;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * Asks YouTube for a video in the way of an app that needs neither the web page nor its JavaScript,
 * which are several megabytes. That is a single small request. It works without an account, and
 * YouTube refuses it for some videos and networks. Then the usual way is necessary.
 */
final class QuickLookup {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    private QuickLookup() {
    }

    static boolean isPossible(@NonNull String link) {
        var url = HttpUrl.parse(link);
        if (url == null) {
            return false;
        }
        var path = url.pathSegments();
        String id = null;
        if (url.host().equals("youtu.be")) {
            id = path.get(0);
        } else if ("youtube.com".equals(url.topPrivateDomain())) {
            if (path.get(0).equals("watch")) {
                id = url.queryParameter("v");
            } else if (path.size() > 1 && path.get(0).equals("shorts")) {
                id = path.get(1);
            }
        }
        return id != null && ID.matcher(id).matches();
    }

    @NonNull
    static List<String> arguments() {
        return List.of("--extractor-args",
                "youtube:player_client=visionos;player_skip=webpage,configs,js,initial_data",
                "--socket-timeout", "8", "--extractor-retries", "0");
    }

    /** Whether it has what is needed for a good choice, and not just a preview of the video. */
    static boolean isUseful(@NonNull VideoInfo info) {
        for (var format : info.formats) {
            if (!format.video) {
                return true;
            }
        }
        return false;
    }
}
