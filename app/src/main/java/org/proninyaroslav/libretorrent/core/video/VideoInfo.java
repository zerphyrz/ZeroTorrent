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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** What yt-dlp knows about a page. */
public class VideoInfo {
    public static class Format {
        public final String id;
        public final String ext;
        public final int height;
        public final double fps;
        public final boolean video;
        public final boolean audio;
        /** Bytes, or -1. */
        public final long size;
        /** Kilobits per second, or 0. */
        public final double bitrate;
        public final String codecs;

        private Format(JsonObject o) {
            id = text(o, "format_id", "");
            ext = text(o, "ext", "");
            height = (int) number(o, "height", 0);
            fps = number(o, "fps", 0);
            var vcodec = text(o, "vcodec", null);
            var acodec = text(o, "acodec", null);
            // Many sites don't tell; then it is a normal video with sound
            video = !"none".equals(vcodec) && !"audio only".equals(text(o, "resolution", null));
            audio = !"none".equals(acodec);
            size = sizeOf(o);
            bitrate = number(o, "tbr", 0);
            var known = new ArrayList<String>();
            for (var codec : new String[]{vcodec, acodec}) {
                if (codec != null && !codec.equals("none")) {
                    known.add(codec.replaceFirst("\\..*", ""));
                }
            }
            codecs = String.join(" + ", known);
        }
    }

    public static class Entry {
        public final String url;
        public final String title;
        public final double duration;

        private Entry(JsonObject o) {
            url = text(o, "webpage_url", text(o, "url", ""));
            title = text(o, "title", url);
            duration = number(o, "duration", 0);
        }
    }

    public final String title;
    public final String uploader;
    /** Seconds, or 0. */
    public final double duration;
    public final String thumbnail;
    public final boolean live;
    public final List<Format> formats = new ArrayList<>();
    /** Not empty for a playlist, which then has no formats. */
    public final List<Entry> entries = new ArrayList<>();

    private VideoInfo(JsonObject o) {
        title = text(o, "title", text(o, "id", ""));
        uploader = text(o, "uploader", text(o, "channel", null));
        duration = number(o, "duration", 0);
        thumbnail = text(o, "thumbnail", null);
        live = "is_live".equals(text(o, "live_status", null))
                || o.has("is_live") && o.get("is_live").isJsonPrimitive() && o.get("is_live").getAsBoolean();
        for (var e : array(o, "formats")) {
            var format = new Format(e);
            // Storyboards are neither
            if (format.video || format.audio) {
                formats.add(format);
            }
        }
        for (var e : array(o, "entries")) {
            var entry = new Entry(e);
            if (entry.url.startsWith("http")) {
                entries.add(entry);
            }
        }
    }

    public static VideoInfo parse(String json) throws JsonParseException {
        return new VideoInfo(object(json));
    }

    /** The heights on offer, the largest first. */
    public List<Integer> heights() {
        var heights = new TreeSet<Integer>();
        for (var f : formats) {
            if (f.video && f.height > 0) {
                heights.add(f.height);
            }
        }
        return new ArrayList<>(heights.descendingSet());
    }

    static JsonObject object(String json) throws JsonParseException {
        var e = JsonParser.parseString(json);
        if (!e.isJsonObject()) {
            throw new JsonParseException("Not an object");
        }
        return e.getAsJsonObject();
    }

    static String text(JsonObject o, String key, String def) {
        var e = o.get(key);
        return e == null || !e.isJsonPrimitive() ? def : e.getAsString();
    }

    static double number(JsonObject o, String key, double def) {
        var e = o.get(key);
        try {
            return e == null || !e.isJsonPrimitive() ? def : e.getAsDouble();
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    static long sizeOf(JsonObject format) {
        double size = number(format, "filesize", number(format, "filesize_approx", -1));
        return size > 0 ? (long) size : -1;
    }

    static List<JsonObject> array(JsonObject o, String key) {
        var result = new ArrayList<JsonObject>();
        JsonElement e = o.get(key);
        if (e instanceof JsonArray a) {
            for (var item : a) {
                if (item.isJsonObject()) {
                    result.add(item.getAsJsonObject());
                }
            }
        }
        return result;
    }
}
