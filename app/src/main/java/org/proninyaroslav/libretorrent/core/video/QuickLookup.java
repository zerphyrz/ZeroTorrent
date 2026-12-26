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
import androidx.annotation.Nullable;

import java.util.List;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * Asks YouTube for a video in the way of an app that needs neither the web page nor its JavaScript,
 * which are several megabytes. That is a single small request. It works without an account, and
 * YouTube refuses it for some videos and networks. Then the usual way is necessary.
 */
final class QuickLookup {
    private static final Pattern LIST = Pattern.compile("[A-Za-z0-9_-]{2,}");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    private QuickLookup() {
    }

    static boolean isPossible(@NonNull String link) {
        return videoId(link) != null;
    }

    private static boolean isYouTube(HttpUrl url) {
        return url != null && (url.host().equals("youtu.be") || "youtube.com".equals(url.topPrivateDomain()));
    }

    @Nullable
    static String videoId(@NonNull String link) {
        var url = HttpUrl.parse(link);
        if (!isYouTube(url)) {
            return null;
        }
        var path = url.pathSegments();
        String id = null;
        if (url.host().equals("youtu.be")) {
            id = path.get(0);
        } else if (path.get(0).equals("watch")) {
            id = url.queryParameter("v");
        } else if (path.size() > 1 && path.get(0).equals("shorts")) {
            id = path.get(1);
        }
        return id != null && ID.matcher(id).matches() ? id : null;
    }

    /** @return a link to the whole playlist that a YouTube link belongs to, or null */
    @Nullable
    static String playlist(@NonNull String link) {
        var url = HttpUrl.parse(link);
        var list = isYouTube(url) ? url.queryParameter("list") : null;
        if (list == null || !LIST.matcher(list).matches()) {
            return null;
        }
        var host = url.host().equals("music.youtube.com") ? url.host() : "www.youtube.com";
        if (isMix(list)) {
            // Made up on the spot, starting with a video
            var id = videoId(link);
            id = id != null ? id : list.length() == 13 ? list.substring(2) : null;
            return id == null ? null : "https://" + host + "/watch?v=" + id + "&list=" + list;
        }
        return "https://" + host + "/playlist?list=" + list;
    }

    /** @return the link without the playlist, or null if it isn't for a certain video */
    @Nullable
    static String withoutPlaylist(@NonNull String link) {
        var id = videoId(link);
        return id == null ? null : "https://" + (link.contains("//music.") ? "music" : "www")
                + ".youtube.com/watch?v=" + id;
    }

    /** Mixes never end. */
    static boolean isMix(@NonNull String list) {
        return list.startsWith("RD") && !list.startsWith("RDCLAK");
    }

    @NonNull
    static List<String> playlistArguments() {
        return List.of("--extractor-args", "youtubetab:skip=webpage", "--socket-timeout", "8",
                "--extractor-retries", "1");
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
