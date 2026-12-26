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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import org.proninyaroslav.libretorrent.core.download.HttpDownloadPrefs;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * Shows what a YouTube video has to offer without waiting for yt-dlp to start. It is the request
 * of {@link QuickLookup}. The download itself is left to yt-dlp, which knows about all the
 * special cases, so nothing depends on this.
 */
public final class YouTubePreview {
    private static final String TAG = YouTubePreview.class.getSimpleName();
    private static final long MAX_AGE = TimeUnit.MINUTES.toNanos(5);
    private static final String VERSION = "1.02";
    private static final String USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 "
            + "(KHTML, like Gecko) Version/26.0 Safari/605.1.15";
    private static final Pattern MIME = Pattern.compile("(audio|video)/([^;]+)(?:;\\s*codecs=\"([^\"]+)\")?.*");

    private static String current;
    private static FutureTask<String> task;
    private static long started;

    private YouTubePreview() {
    }

    /** Begins as soon as the link is known. Does nothing for anything but a YouTube video. */
    public static void start(@NonNull Context context, @NonNull String link) {
        get(context.getApplicationContext(), link);
    }

    @Nullable
    private static synchronized FutureTask<String> get(Context context, String link) {
        var id = QuickLookup.videoId(link);
        if (id == null) {
            return null;
        }
        if (!id.equals(current) || System.nanoTime() - started > MAX_AGE) {
            current = id;
            started = System.nanoTime();
            task = new FutureTask<>(() -> convert(request(context, id), id));
            var thread = new Thread(task, "youtube-preview");
            thread.setDaemon(true);
            thread.start();
        }
        return task;
    }

    /** @return JSON for {@link VideoInfo#parse}, or null if yt-dlp has to find out */
    @Nullable
    static String load(@NonNull Context context, @NonNull String link) throws InterruptedException {
        var task = get(context, link);
        if (task == null) {
            return null;
        }
        String json = null;
        try {
            json = task.get();
        } catch (ExecutionException e) {
            Log.w(TAG, "No preview", e.getCause());
        }
        if (json == null) {
            synchronized (YouTubePreview.class) {
                if (YouTubePreview.task == task) {
                    // May work next time
                    current = null;
                }
            }
        }
        return json;
    }

    private static String request(Context context, String id) throws IOException {
        var config = new FetchConfig();
        config.shield = new HttpDownloadPrefs(context).shield();
        config.connectTimeoutMs = 5_000;
        config.readTimeoutMs = 6_000;
        try (var response = new HttpStack(config).open(request(id), call -> {
        })) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("HTTP " + response.code());
            }
            return response.body().string();
        }
    }

    static Request request(String id) {
        var client = new JsonObject();
        client.addProperty("clientName", "VISIONOS");
        client.addProperty("clientVersion", VERSION);
        client.addProperty("deviceMake", "Apple");
        client.addProperty("deviceModel", "RealityDevice17,1");
        client.addProperty("userAgent", USER_AGENT);
        client.addProperty("osName", "visionOS");
        client.addProperty("osVersion", "26.5.23O471");
        client.addProperty("hl", "en");
        client.addProperty("timeZone", "UTC");
        client.addProperty("utcOffsetMinutes", 0);
        var player = new JsonObject();
        player.addProperty("html5Preference", "HTML5_PREF_WANTS");
        var data = new JsonObject();
        data.add("context", with("client", client));
        data.addProperty("videoId", id);
        data.add("playbackContext", with("contentPlaybackContext", player));
        data.addProperty("contentCheckOk", true);
        data.addProperty("racyCheckOk", true);
        return new Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("X-YouTube-Client-Name", "101")
                .header("X-YouTube-Client-Version", VERSION)
                .header("Origin", "https://www.youtube.com")
                .header("User-Agent", USER_AGENT)
                .post(RequestBody.create(data.toString(), MediaType.get("application/json")))
                .build();
    }

    private static JsonObject with(String key, JsonObject value) {
        var o = new JsonObject();
        o.add(key, value);
        return o;
    }

    private static JsonObject child(JsonObject o, String key) {
        return o.get(key) instanceof JsonObject child ? child : new JsonObject();
    }

    /** @return the part of yt-dlp's description of a video that {@link VideoInfo} needs, or null */
    @Nullable
    static String convert(String response, String id) throws JsonParseException {
        var o = VideoInfo.object(response);
        var details = child(o, "videoDetails");
        if (!"OK".equals(VideoInfo.text(child(o, "playabilityStatus"), "status", null))
                || !id.equals(VideoInfo.text(details, "videoId", null))
                || "true".equals(VideoInfo.text(details, "isLive", null))
                || "true".equals(VideoInfo.text(details, "isUpcoming", null))) {
            return null;
        }
        var formats = new JsonArray();
        for (var key : new String[]{"formats", "adaptiveFormats"}) {
            for (var stream : VideoInfo.array(child(o, "streamingData"), key)) {
                var format = format(stream, key.equals("formats"));
                if (format != null) {
                    formats.add(format);
                }
            }
        }
        var info = new JsonObject();
        info.addProperty("id", id);
        info.addProperty("title", VideoInfo.text(details, "title", id));
        info.addProperty("channel", VideoInfo.text(details, "author", null));
        info.addProperty("duration", VideoInfo.number(details, "lengthSeconds", 0));
        double width = 0;
        for (var image : VideoInfo.array(child(details, "thumbnail"), "thumbnails")) {
            if (VideoInfo.number(image, "width", 1) > width) {
                width = VideoInfo.number(image, "width", 1);
                info.addProperty("thumbnail", VideoInfo.text(image, "url", null));
            }
        }
        info.add("formats", formats);
        var json = info.toString();
        return QuickLookup.isUseful(VideoInfo.parse(json)) ? json : null;
    }

    /** Leaves out what yt-dlp can't download without the JavaScript, too. */
    @Nullable
    private static JsonObject format(JsonObject stream, boolean both) {
        var url = okhttp3.HttpUrl.parse(VideoInfo.text(stream, "url", ""));
        var mime = MIME.matcher(VideoInfo.text(stream, "mimeType", ""));
        if (url == null || url.queryParameter("n") != null || !mime.matches() || stream.has("drmFamilies")
                || stream.has("targetDurationSec")
                || "FORMAT_STREAM_TYPE_OTF".equals(VideoInfo.text(stream, "type", null))
                // Copies with changed loudness or picture, and dubbed ones
                || "true".equals(VideoInfo.text(stream, "isDrc", null))
                || String.valueOf(url.queryParameter("xtags")).contains("sr=1")
                || stream.has("audioTrack")
                && !"true".equals(VideoInfo.text(child(stream, "audioTrack"), "audioIsDefault", null))) {
            return null;
        }
        boolean audio = mime.group(1).equals("audio");
        var codecs = (mime.group(3) == null ? "" : mime.group(3)).split(",\\s*");
        var format = new JsonObject();
        format.addProperty("format_id", VideoInfo.text(stream, "itag", ""));
        format.addProperty("ext", audio && mime.group(2).equals("mp4") ? "m4a" : mime.group(2));
        format.addProperty("vcodec", audio ? "none" : codecs[0]);
        format.addProperty("acodec", audio ? codecs[0] : !both ? "none" : codecs[codecs.length - 1]);
        for (var key : new String[]{"height", "fps"}) {
            if (stream.has(key)) {
                format.addProperty(key, VideoInfo.number(stream, key, 0));
            }
        }
        format.addProperty("tbr", VideoInfo.number(stream, "averageBitrate",
                VideoInfo.number(stream, "bitrate", 0)) / 1000);
        format.addProperty("filesize", VideoInfo.number(stream, "contentLength", -1));
        return format;
    }
}
