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

public class QuickLookupTest {
    @Test
    public void knowsVideos() {
        assertTrue(QuickLookup.isPossible("https://music.youtube.com/watch?v=ordaMxu3hT0&drli=1"));
        assertTrue(QuickLookup.isPossible("https://www.youtube.com/watch?list=PLabc&v=ordaMxu3hT0"));
        assertTrue(QuickLookup.isPossible("https://youtu.be/ordaMxu3hT0?si=x"));
        assertTrue(QuickLookup.isPossible("https://m.youtube.com/shorts/ordaMxu3hT0"));
    }

    @Test
    public void leavesTheRestToTheUsualWay() {
        assertFalse(QuickLookup.isPossible("https://www.youtube.com/playlist?list=PLabc"));
        assertFalse(QuickLookup.isPossible("https://www.youtube.com/@someone"));
        assertFalse(QuickLookup.isPossible("https://www.youtube.com/"));
        assertFalse(QuickLookup.isPossible("https://youtu.be/"));
        assertFalse(QuickLookup.isPossible("https://youtube.com.example.org/watch?v=ordaMxu3hT0"));
        assertFalse(QuickLookup.isPossible("https://vimeo.com/watch?v=ordaMxu3hT0"));
    }

    @Test
    public void findsPlaylists() {
        assertEquals("https://music.youtube.com/playlist?list=PLabcdef",
                QuickLookup.playlist("https://music.youtube.com/watch?v=ordaMxu3hT0&list=PLabcdef&drli=1"));
        assertEquals("https://www.youtube.com/playlist?list=PLabcdef",
                QuickLookup.playlist("https://m.youtube.com/playlist?list=PLabcdef&si=x"));
        assertEquals("https://www.youtube.com/playlist?list=PLabcdef",
                QuickLookup.playlist("https://youtu.be/ordaMxu3hT0?list=PLabcdef"));
        assertEquals("https://music.youtube.com/playlist?list=RDCLAK5uy_x",
                QuickLookup.playlist("https://music.youtube.com/playlist?list=RDCLAK5uy_x"));
        var mix = "https://music.youtube.com/watch?v=ordaMxu3hT0&list=RDAMVMordaMxu3hT0";
        assertEquals(mix, QuickLookup.playlist(mix + "&index=2"));
        assertEquals(mix, QuickLookup.playlist(mix));
        assertEquals("https://music.youtube.com/watch?v=ordaMxu3hT0", QuickLookup.withoutPlaylist(mix));
        assertNull(QuickLookup.withoutPlaylist("https://www.youtube.com/playlist?list=PLabcdef"));
        assertNull(QuickLookup.playlist("https://www.youtube.com/watch?v=ordaMxu3hT0"));
        assertNull(QuickLookup.playlist("https://example.org/watch?v=ordaMxu3hT0&list=PLabcdef"));
    }

    @Test
    public void needsSoundOnItsOwn() {
        var start = "{\"title\":\"x\",\"formats\":[{\"format_id\":\"18\",\"ext\":\"mp4\",\"vcodec\":\"avc1\","
                + "\"acodec\":\"mp4a\",\"height\":360,\"protocol\":\"https\",\"url\":\"https://a.example/1\"}";
        assertFalse(QuickLookup.isUseful(VideoInfo.parse(start + "]}")));
        assertTrue(QuickLookup.isUseful(VideoInfo.parse(start + ",{\"format_id\":\"251\",\"ext\":\"webm\","
                + "\"vcodec\":\"none\",\"acodec\":\"opus\",\"protocol\":\"https\",\"url\":\"https://a.example/2\"}]}")));
        assertFalse(QuickLookup.isUseful(VideoInfo.parse("{\"title\":\"x\",\"formats\":[]}")));
    }
}
