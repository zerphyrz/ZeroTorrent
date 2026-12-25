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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class VideoOptionsTest {
    @Test
    public void splitsArguments() {
        assertEquals(List.of("--a", "b c", "d\"e", "", "f g", "\\n"),
                VideoOptions.split("  --a 'b c' \"d\\\"e\" ''  f\\ g '\\n' "));
        assertTrue(VideoOptions.split(null).isEmpty());
    }

    @Test
    public void choosesStreams() {
        var o = new VideoOptions();
        assertEquals("bv*+ba/b", o.selection().get(1));
        o.height = 720;
        assertEquals("bv*[height<=720]+ba/b[height<=720]/bv*+ba/b", o.selection().get(1));
        o.formatId = "137";
        o.formatNeedsAudio = true;
        assertEquals(List.of("-f", "137+ba/137"), o.selection());
        o = new VideoOptions();
        o.audioOnly = true;
        o.audio = VideoOptions.Audio.MP3;
        assertTrue(o.processing(true).containsAll(List.of("-x", "mp3")));
        assertFalse(o.processing(true).contains("--merge-output-format"));
    }

    @Test
    public void readsPages() {
        var info = VideoInfo.parse("{\"title\":\"T\",\"duration\":61.5,\"formats\":["
                + "{\"format_id\":\"sb0\",\"vcodec\":\"none\",\"acodec\":\"none\"},"
                + "{\"format_id\":\"140\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"filesize\":5},"
                + "{\"format_id\":\"137\",\"vcodec\":\"avc1.64\",\"acodec\":\"none\",\"height\":1080,\"filesize\":null},"
                + "{\"format_id\":\"18\",\"height\":360}]}");
        assertEquals(3, info.formats.size());
        assertEquals(List.of(1080, 360), info.heights());
        assertFalse(info.formats.get(0).video);
        assertEquals("mp4a", info.formats.get(0).codecs);
        assertEquals(-1, info.formats.get(1).size);
        assertFalse(info.formats.get(1).audio);
        assertTrue(info.formats.get(2).audio);
        var list = VideoInfo.parse("{\"title\":\"L\",\"_type\":\"playlist\",\"entries\":["
                + "{\"url\":\"https://a.b/1\",\"title\":\"One\"},{\"url\":\"abc\"},null]}");
        assertEquals(1, list.entries.size());
    }

    @Test
    public void findsTheError() {
        assertEquals("[youtube] x: Sign in to confirm your age.",
                YtDlp.errorOf("WARNING: a\nERROR: [youtube] x: Sign in to confirm your age. Use --cookies-from-browser"));
        assertEquals("Unsupported URL: http://a.b/", YtDlp.errorOf("ERROR: Unsupported URL: http://a.b/\n"));
        assertEquals("a=1; b=x=y", VideoTask.cookieHeader("a=1; Domain=.x.com; Path=/; Secure; Expires=1; b=x=y; Domain=.x.com"));
    }
}
