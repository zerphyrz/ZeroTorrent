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
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonParseException;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.fetch.FetchException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import okhttp3.HttpUrl;

/** Asks yt-dlp what there is on a page. */
public class VideoPage {
    private static final String TAG = VideoPage.class.getSimpleName();
    private static final int MAX_ENTRIES = 1000;
    private static final int MAX_MIX_ENTRIES = 50;

    private final Context context;
    private final String url;
    private String userAgent;
    private Source source;
    private final boolean playlist;
    private boolean preview;
    private final File workDir;
    private final String process = UUID.randomUUID().toString();
    private volatile boolean cancelled;

    public VideoPage(@NonNull Context context, @NonNull String url, @Nullable String userAgent,
                     @NonNull File workDir) {
        this.context = context.getApplicationContext();
        this.url = url;
        playlist = QuickLookup.playlist(url) != null && url.equals(QuickLookup.playlist(url));
        this.userAgent = userAgent;
        this.workDir = workDir;
    }

    /** Asked at most once, and not before it is needed. */
    public interface Source {
        @Nullable
        SignIn get() throws InterruptedException;
    }

    public void signIn(@NonNull Source source) {
        this.source = source;
    }

    /** Also stores it for the download, which may have to look at the page again. */
    public void applySignIn() throws IOException, InterruptedException {
        if (source == null) {
            return;
        }
        var signIn = source.get();
        source = null;
        cookies(signIn == null ? null : signIn.cookies());
        userAgent = signIn == null ? null : signIn.userAgent();
    }

    /**
     * @return the link to use instead for getting the whole playlist, or null if the link has none.
     * It is the link itself if that is a playlist already.
     */
    @Nullable
    public static String playlistOf(@NonNull String link) {
        return QuickLookup.playlist(link);
    }

    /** @return the link to just the video in a playlist, or null if there is none */
    @Nullable
    public static String videoOf(@NonNull String link) {
        return QuickLookup.withoutPlaylist(link);
    }

    /** Whether the result of {@link #load} is just for looking at, and can't be used for the download. */
    public boolean isPreview() {
        return preview;
    }

    /** @param cookies as in the Cookie header, or null for none */
    public void cookies(@Nullable String cookies) throws IOException {
        var file = new File(workDir, VideoTask.COOKIES_FILE);
        var parsed = HttpUrl.parse(url);
        if (cookies == null || parsed == null) {
            file.delete();
            return;
        }
        VideoTask.write(file, cookieFile(parsed, cookies));
    }

    /** The browser only tells names and values, so they are taken to be valid for the whole site. */
    static String cookieFile(HttpUrl url, String cookies) {
        var site = url.topPrivateDomain();
        boolean subdomains = site != null;
        var domain = subdomains ? "." + site : url.host();
        var text = new StringBuilder("# Netscape HTTP Cookie File\n");
        for (var cookie : cookies.split(";\\s*")) {
            int eq = cookie.indexOf('=');
            if (eq > 0) {
                text.append(domain).append('\t').append(subdomains ? "TRUE" : "FALSE").append("\t/\t")
                        .append(url.isHttps() ? "TRUE" : "FALSE").append("\t0\t")
                        .append(cookie, 0, eq).append('\t').append(cookie.substring(eq + 1)).append('\n');
            }
        }
        return text.toString();
    }

    /** @return JSON for {@link VideoInfo#parse} */
    public String load(@NonNull Consumer<String> onStatus) throws IOException, InterruptedException {
        if (!playlist) {
            onStatus.accept(context.getString(R.string.video_step_asking));
            // It is needed next in any case
            YtDlp.warmUp(context);
            var known = YouTubePreview.load(context, url);
            if (known != null) {
                preview = true;
                return known;
            }
        }
        onStatus.accept(context.getString(R.string.video_step_unpacking));
        YtDlp.prepare(context);
        String json;
        try {
            json = playlist || QuickLookup.isPossible(url) ? readQuickly(onStatus) : null;
            if (json == null) {
                json = read(onStatus, false);
            }
        } catch (FetchException e) {
            // Most often the site has changed, and there is an update that knows about it
            onStatus.accept(context.getString(R.string.pref_video_updating));
            if (cancelled || !YtDlp.updateAfterFailure(context)) {
                throw e;
            }
            json = read(onStatus, false);
        }
        YtDlp.updateInBackground(context);
        return json;
    }

    @Nullable
    private String readQuickly(Consumer<String> onStatus) throws InterruptedException {
        try {
            var json = read(onStatus, true);
            var info = VideoInfo.parse(json);
            return (playlist ? !info.entries.isEmpty() : QuickLookup.isUseful(info)) ? json : null;
        } catch (IOException | JsonParseException e) {
            Log.w(TAG, "Quick lookup failed", e);
            return null;
        }
    }

    private String read(Consumer<String> onStatus, boolean quick) throws IOException, InterruptedException {
        onStatus.accept(context.getString(R.string.video_step_starting));
        if (cancelled) {
            throw new InterruptedException();
        }
        var args = new ArrayList<>(List.of("--dump-single-json", "--no-quiet", "--flat-playlist",
                playlist ? "--yes-playlist" : "--no-playlist",
                "--no-warnings", "--ignore-no-formats-error", "--socket-timeout", "15",
                "--playlist-end",
                Integer.toString(playlist && url.contains("/watch?") ? MAX_MIX_ENTRIES : MAX_ENTRIES),
                "--compat-options", "no-youtube-unavailable-videos"));
        if (quick) {
            args.addAll(playlist ? QuickLookup.playlistArguments() : QuickLookup.arguments());
            args.add("--");
            args.add(url);
            return YtDlp.jsonOf(YtDlp.run(args, process, onStatus, true));
        }
        applySignIn();
        var cookies = new File(workDir, VideoTask.COOKIES_FILE);
        if (cookies.isFile()) {
            args.add("--cookies");
            args.add(cookies.getPath());
        }
        if (userAgent != null) {
            args.add("--user-agent");
            args.add(userAgent);
        }
        args.add("--");
        args.add(url);
        return YtDlp.jsonOf(YtDlp.run(args, process, onStatus, true));
    }

    public void cancel() {
        cancelled = true;
        YtDlp.stop(process);
    }
}
