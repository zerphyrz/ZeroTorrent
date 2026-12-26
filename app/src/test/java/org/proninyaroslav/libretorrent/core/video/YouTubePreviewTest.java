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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class YouTubePreviewTest {
    private static final String ID = "ordaMxu3hT0";

    private static String response(String status, String audioUrl) {
        return """
                {"playabilityStatus":{"status":"%s"},
                "videoDetails":{"videoId":"ordaMxu3hT0","title":"Song","author":"Band","lengthSeconds":"228",
                "thumbnail":{"thumbnails":[{"url":"https://i.example/s.jpg","width":120},
                {"url":"https://i.example/l.jpg","width":640}]}},
                "streamingData":{
                "formats":[{"itag":18,"url":"https://v.example/18","height":360,"fps":25,"bitrate":500000,
                "mimeType":"video/mp4; codecs=\\"avc1.42001E, mp4a.40.2\\""}],
                "adaptiveFormats":[
                {"itag":137,"url":"https://v.example/137","height":1080,"fps":25,"bitrate":4000000,
                "contentLength":"9000","mimeType":"video/mp4; codecs=\\"avc1.640028\\""},
                {"itag":251,"url":"https://v.example/251","isDrc":true,"mimeType":"audio/webm; codecs=\\"opus\\""},
                {"itag":251,"url":"%s","bitrate":150000,"averageBitrate":130000,"contentLength":"3900000",
                "mimeType":"audio/webm; codecs=\\"opus\\""},
                {"itag":140,"signatureCipher":"s=x","mimeType":"audio/mp4; codecs=\\"mp4a.40.2\\""}]}}
                """.formatted(status, audioUrl);
    }

    @Test
    public void readsWhatIsThere() {
        var info = VideoInfo.parse(YouTubePreview.convert(response("OK", "https://v.example/251"), ID));
        assertEquals("Song", info.title);
        assertEquals("Band", info.uploader);
        assertEquals(228, info.duration, 0);
        assertEquals("https://i.example/l.jpg", info.thumbnail);
        assertEquals(List.of(1080, 360), info.heights());
        assertEquals(3, info.formats.size());
        assertTrue(info.formats.get(0).video && info.formats.get(0).audio);
        assertFalse(info.formats.get(1).audio);
        var sound = info.formats.get(2);
        assertEquals("251", sound.id);
        assertEquals("opus", sound.codecs);
        assertEquals(3900000, sound.size);
        assertEquals(130, sound.bitrate, 0);
        assertFalse(sound.video);
    }

    @Test
    public void leavesProblemsToYtDlp() {
        assertNull(YouTubePreview.convert(response("LOGIN_REQUIRED", "https://v.example/251"), ID));
        assertNull(YouTubePreview.convert(response("OK", "https://v.example/251"), "another1234"));
        // It would need the JavaScript
        assertNull(YouTubePreview.convert(response("OK", "https://v.example/251?n=abc"), ID));
        assertNull(YouTubePreview.convert("{}", ID));
    }
}
