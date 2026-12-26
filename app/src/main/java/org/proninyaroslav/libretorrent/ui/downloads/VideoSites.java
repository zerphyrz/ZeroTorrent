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

import java.util.Locale;
import java.util.Set;

import okhttp3.HttpUrl;

/** Knows for which links it makes no sense to save the page itself. */
public final class VideoSites {
    private static final Set<String> MUSIC = Set.of("soundcloud.com", "bandcamp.com", "mixcloud.com");
    private static final Set<String> SITES = Set.of(
            "youtube.com", "youtu.be", "youtube-nocookie.com", "vimeo.com", "dailymotion.com", "dai.ly",
            "tiktok.com", "instagram.com", "facebook.com", "fb.watch", "twitter.com", "x.com", "reddit.com",
            "redd.it", "twitch.tv", "soundcloud.com", "bandcamp.com", "bilibili.com", "b23.tv", "nicovideo.jp",
            "rumble.com", "odysee.com", "streamable.com", "ted.com", "pinterest.com", "pin.it", "tumblr.com",
            "vk.com", "ok.ru", "kick.com", "mixcloud.com", "bsky.app", "threads.net", "threads.com");

    private VideoSites() {
    }

    /** Whether the sound is what people want from there. */
    public static boolean isMusic(String link) {
        var url = HttpUrl.parse(link);
        return url != null && (url.host().equals("music.youtube.com") || url.topPrivateDomain() != null
                && MUSIC.contains(url.topPrivateDomain()));
    }

    static boolean isAudioFile(String link) {
        var url = HttpUrl.parse(link);
        return url != null && url.encodedPath().toLowerCase(Locale.ROOT)
                .matches(".*\\.(?:mp3|m4a|aac|flac|opus|ogg|oga|wav|wma)");
    }

    static boolean isVideoPage(String link) {
        var url = HttpUrl.parse(link);
        if (url == null) {
            return false;
        }
        var site = url.topPrivateDomain();
        // A direct link to a file, as on a CDN of the site
        var path = url.encodedPath().toLowerCase(Locale.ROOT);
        return site != null && SITES.contains(site)
                && !path.matches(".*\\.(?:mp4|webm|mp3|m4a|m3u8|jpg|jpeg|png|webp|gif|zip|pdf)");
    }
}
