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

package org.proninyaroslav.libretorrent.core.fetch;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;
import okhttp3.Response;

/** Parses the parts of RFC 8216 that matter for downloading. */
final class HlsPlaylist {
    private static final Pattern ATTRIBUTE = Pattern.compile("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)");

    static final class Key {
        final HttpUrl url;
        /** Null to derive it from the sequence number. */
        final byte[] iv;

        Key(HttpUrl url, byte[] iv) {
            this.url = url;
            this.iv = iv;
        }
    }

    static final class Part {
        final HttpUrl url;
        /** Value of the Range header, or null for the whole resource. */
        final String range;
        final Key key;
        final long sequence;

        Part(HttpUrl url, String range, Key key, long sequence) {
            this.url = url;
            this.range = range;
            this.key = key;
            this.sequence = sequence;
        }
    }

    /** The best variant if this is a master playlist, else null. */
    HttpUrl variant;
    final List<Part> parts = new ArrayList<>();

    static boolean isPlaylist(Response response) throws IOException {
        // Content types and extensions can't be trusted here, the first line can
        return response.peekBody(16).string().replace("\uFEFF", "").startsWith("#EXTM3U");
    }

    static HlsPlaylist parse(String text, HttpUrl base) throws FetchException {
        var lines = text.replace("\uFEFF", "").split("\\r?\\n");
        if (!lines[0].startsWith("#EXTM3U")) {
            throw new FetchException(FetchException.Reason.BAD_PLAYLIST, "Not a playlist");
        }
        try {
            return text.contains("#EXT-X-STREAM-INF") ? parseMaster(lines, base) : parseMedia(lines, base);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new FetchException(FetchException.Reason.BAD_PLAYLIST, "Malformed playlist", 0, e);
        }
    }

    private static HlsPlaylist parseMaster(String[] lines, HttpUrl base) throws FetchException {
        var separateAudio = new java.util.HashSet<String>();
        for (var line : lines) {
            if (line.startsWith("#EXT-X-MEDIA:")) {
                var a = attributes(line);
                if ("AUDIO".equals(a.get("TYPE")) && a.containsKey("URI")) {
                    separateAudio.add(a.get("GROUP-ID"));
                }
            }
        }
        var playlist = new HlsPlaylist();
        long best = -1;
        boolean skipped = false;
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF:")) {
                continue;
            }
            var a = attributes(lines[i]);
            int next = i + 1;
            while (next < lines.length && (lines[next].isBlank() || lines[next].startsWith("#"))) {
                next++;
            }
            if (next == lines.length) {
                break;
            }
            if (separateAudio.contains(a.get("AUDIO"))) {
                skipped = true;
                continue;
            }
            // Resolution first: a higher bitrate at a lower resolution isn't better
            long pixels = 0;
            var resolution = a.get("RESOLUTION");
            if (resolution != null && resolution.matches("\\d{1,5}x\\d{1,5}")) {
                var wh = resolution.split("x");
                pixels = Long.parseLong(wh[0]) * Long.parseLong(wh[1]);
            }
            long score = pixels * 1_000_000_000L + Long.parseLong(a.getOrDefault("BANDWIDTH", "0"));
            if (score > best) {
                best = score;
                playlist.variant = resolve(base, lines[next].trim());
            }
        }
        if (playlist.variant == null) {
            throw skipped
                    ? new FetchException(FetchException.Reason.SEPARATE_AUDIO, "Audio is a separate stream")
                    : new FetchException(FetchException.Reason.BAD_PLAYLIST, "No streams");
        }
        return playlist;
    }

    private static HlsPlaylist parseMedia(String[] lines, HttpUrl base) throws FetchException {
        var playlist = new HlsPlaylist();
        long sequence = 0;
        Key key = null;
        String range = null;
        long nextOffset = 0;
        boolean ended = false;
        for (var raw : lines) {
            var line = raw.trim();
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                sequence = Long.parseLong(value(line));
            } else if (line.startsWith("#EXT-X-KEY:")) {
                var a = attributes(line);
                var method = a.get("METHOD");
                if ("NONE".equals(method)) {
                    key = null;
                } else if ("AES-128".equals(method)
                        && "identity".equals(a.getOrDefault("KEYFORMAT", "identity"))) {
                    key = new Key(resolve(base, a.get("URI")), parseIv(a.get("IV")));
                } else {
                    throw new FetchException(FetchException.Reason.PROTECTED_STREAM, "Protected by " + method);
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                var a = attributes(line);
                String mapRange = null;
                if (a.containsKey("BYTERANGE")) {
                    var r = a.get("BYTERANGE").split("@");
                    long offset = r.length > 1 ? Long.parseLong(r[1]) : 0;
                    mapRange = "bytes=" + offset + "-" + (offset + Long.parseLong(r[0]) - 1);
                }
                playlist.parts.add(new Part(resolve(base, a.get("URI")), mapRange, key, sequence));
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                var r = value(line).split("@");
                long offset = r.length > 1 ? Long.parseLong(r[1]) : nextOffset;
                nextOffset = offset + Long.parseLong(r[0]);
                range = "bytes=" + offset + "-" + (nextOffset - 1);
            } else if (line.startsWith("#EXT-X-ENDLIST")) {
                ended = true;
            } else if (line.startsWith("#EXT-X-PLAYLIST-TYPE:")) {
                ended |= "VOD".equals(value(line));
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                playlist.parts.add(new Part(resolve(base, line), range, key, sequence));
                sequence++;
                range = null;
            }
        }
        if (!ended) {
            throw new FetchException(FetchException.Reason.LIVE_STREAM, "Live stream");
        }
        if (playlist.parts.isEmpty()) {
            throw new FetchException(FetchException.Reason.BAD_PLAYLIST, "Empty playlist");
        }
        return playlist;
    }

    private static HttpUrl resolve(HttpUrl base, String link) {
        var url = base.resolve(link);
        if (url == null) {
            throw new IllegalArgumentException("Bad link");
        }
        return url;
    }

    private static String value(String line) {
        return line.substring(line.indexOf(':') + 1).trim();
    }

    private static Map<String, String> attributes(String line) {
        var result = new HashMap<String, String>();
        var m = ATTRIBUTE.matcher(value(line));
        while (m.find()) {
            var v = m.group(2);
            result.put(m.group(1), v.startsWith("\"") ? v.substring(1, v.length() - 1) : v.trim());
        }
        return result;
    }

    private static byte[] parseIv(String hex) {
        if (hex == null) {
            return null;
        }
        var digits = hex.toLowerCase(Locale.ROOT).replaceFirst("^0x", "");
        if (digits.length() > 32) {
            throw new IllegalArgumentException("Bad IV");
        }
        var iv = new byte[16];
        for (int i = digits.length(), at = 15; i > 0; i -= 2, at--) {
            iv[at] = (byte) Integer.parseInt(digits.substring(Math.max(0, i - 2), i), 16);
        }
        return iv;
    }
}
