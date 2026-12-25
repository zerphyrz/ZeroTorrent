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

import java.util.ArrayList;
import java.util.List;

/** What to make of a video page. Stored together with the download. */
public class VideoOptions {
    public enum Audio {
        /** As the site offers it, without converting. */
        ORIGINAL,
        MP3, M4A, OPUS
    }

    /** Only the sound, in the format of {@link #audio}. */
    public boolean audioOnly;
    public Audio audio = Audio.ORIGINAL;
    /** The largest acceptable number of lines, or 0 for the best quality. */
    public int height;
    /** The exact yt-dlp format to use, or null. */
    public String formatId;
    /** {@link #formatId} is a picture without sound. */
    public boolean formatNeedsAudio;
    /** MP4 plays everywhere. MKV can hold every codec, so it gets the best quality. */
    public boolean mkv;
    /** Comma-separated language codes, or null for no subtitles. */
    public String subtitles;
    /** Cover picture, title, artist and chapters. */
    public boolean metadata = true;
    /** Cuts out what SponsorBlock users have marked as advertising. */
    public boolean removeSponsors;
    /** The browser that the cookies come from, so that the site sees the same one. */
    public String userAgent;
    /** More yt-dlp options as typed by the user. */
    public String extraArguments;

    /** Options that decide which streams are chosen. */
    public List<String> selection() {
        var args = new ArrayList<String>();
        args.add("-f");
        if (formatId != null) {
            args.add(formatNeedsAudio ? formatId + "+ba/" + formatId : formatId);
        } else if (audioOnly) {
            args.add("ba/b");
        } else if (height > 0) {
            args.add("bv*[height<=" + height + "]+ba/b[height<=" + height + "]/bv*+ba/b");
        } else {
            args.add("bv*+ba/b");
        }
        if (audioOnly && (audio == Audio.M4A || audio == Audio.OPUS)) {
            // Take the stream that doesn't have to be converted, if there is one
            args.add("-S");
            args.add(audio == Audio.M4A ? "acodec:aac" : "acodec:opus");
        } else if (!audioOnly && !mkv && formatId == null) {
            args.add("-S");
            args.add("res,fps,ext:mp4:m4a");
        }
        return args;
    }

    /** Options for what happens after the streams have been downloaded. */
    public List<String> processing(boolean withExtras) {
        var args = new ArrayList<String>();
        if (audioOnly) {
            args.add("-x");
            args.add("--audio-format");
            args.add(audio == Audio.ORIGINAL ? "best" : audio.name().toLowerCase(java.util.Locale.ROOT));
            args.add("--audio-quality");
            args.add("0");
        } else {
            args.add("--merge-output-format");
            args.add(mkv ? "mkv" : "mp4/mkv");
        }
        if (!withExtras) {
            return args;
        }
        if (!audioOnly && subtitles != null && !subtitles.isBlank()) {
            args.add("--embed-subs");
            args.add("--write-subs");
            args.add("--write-auto-subs");
            // Embedding is enough
            args.add("--compat-options");
            args.add("no-keep-subs");
            args.add("--sub-langs");
            args.add(subtitles);
        }
        if (metadata) {
            args.add("--embed-metadata");
            args.add("--embed-thumbnail");
            args.add("--convert-thumbnails");
            args.add("jpg");
        }
        if (removeSponsors) {
            args.add("--sponsorblock-remove");
            args.add("sponsor,selfpromo,interaction");
        }
        return args;
    }

    /** Splits a command line as a shell would, with quotes and backslashes. */
    public static List<String> split(String line) {
        var result = new ArrayList<String>();
        if (line == null) {
            return result;
        }
        StringBuilder word = null;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (c == '\\' && quote == '"' && i + 1 < line.length()) {
                    word.append(line.charAt(++i));
                } else {
                    word.append(c);
                }
            } else if (Character.isWhitespace(c)) {
                if (word != null) {
                    result.add(word.toString());
                    word = null;
                }
            } else {
                word = word == null ? new StringBuilder() : word;
                if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '\\' && i + 1 < line.length()) {
                    word.append(line.charAt(++i));
                } else {
                    word.append(c);
                }
            }
        }
        if (word != null) {
            result.add(word.toString());
        }
        return result;
    }
}
