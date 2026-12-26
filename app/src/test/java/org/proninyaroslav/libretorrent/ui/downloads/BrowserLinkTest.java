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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BrowserLinkTest {
    @Test
    public void readsEverything() {
        // As URLSearchParams writes it
        var link = BrowserLink.parse("zerotor://download?url=https%3A%2F%2Fa.example%2Ff.zip%3Fx%3D1%26y%3D2"
                + "&name=My+file.zip&referer=https%3A%2F%2Fa.example%2F&ua=Mozilla%2F5.0+%28Linux%29&cookies=a%3D1%3B+b%3Dc%252B%2B");
        assertNotNull(link);
        assertFalse(link.video);
        assertEquals("https://a.example/f.zip?x=1&y=2", link.url);
        assertEquals("My file.zip", link.name);
        assertEquals("https://a.example/", link.referer);
        assertEquals("Mozilla/5.0 (Linux)", link.userAgent);
        assertEquals("a=1; b=c%2B+", link.cookies);
    }

    @Test
    public void readsVideos() {
        var link = BrowserLink.parse("zerotor://video?url=https%3A%2F%2Fyoutu.be%2Fabc");
        assertNotNull(link);
        assertTrue(link.video);
        assertNull(link.cookies);
    }

    @Test
    public void refusesOtherLinks() {
        assertNull(BrowserLink.parse("https://download?url=https%3A%2F%2Fa.example"));
        assertNull(BrowserLink.parse("zerotor://other?url=https%3A%2F%2Fa.example"));
        assertNull(BrowserLink.parse("zerotor://download"));
        assertNull(BrowserLink.parse("zerotor://download?url=file%3A%2F%2F%2Fdata%2Fx"));
        assertNull(BrowserLink.parse("zerotor://download?url=javascript%3Aalert(1)"));
    }

    @Test
    public void headersCantAddOthers() {
        var link = BrowserLink.parse("zerotor://download?url=https%3A%2F%2Fa.example&cookies=a%3D1%0D%0AX%3A+y");
        assertNotNull(link);
        assertNull(link.cookies);
    }
}
