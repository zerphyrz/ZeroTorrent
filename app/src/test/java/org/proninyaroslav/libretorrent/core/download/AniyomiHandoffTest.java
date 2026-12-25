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


package org.proninyaroslav.libretorrent.core.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;

public class AniyomiHandoffTest {
    private static final String LABEL = "Episode download location";
    private static final String DIR = "/storage/emulated/0/Aniyomi/downloads/Src (EN)/Frieren/Episode 12";

    @Test
    public void readsFolderOnlyFromAniyomisClip() {
        assertEquals(new File(DIR), AniyomiHandoff.folder(LABEL, DIR));
        assertNull(AniyomiHandoff.folder("text", DIR));
        assertNull(AniyomiHandoff.folder(null, DIR));
        assertNull(AniyomiHandoff.folder(LABEL, "content://tree/x"));
        assertNull(AniyomiHandoff.folder(LABEL, "/storage/emulated/0/../../data"));
        assertNull(AniyomiHandoff.folder(LABEL, "/"));
    }

    @Test
    public void matchesOnlyTheSameEpisode() {
        var dir = new File(DIR);
        assertTrue(AniyomiHandoff.matches(dir, "Frieren - Episode 12.mkv"));
        assertTrue(AniyomiHandoff.matches(new File(dir.getParentFile(), "Group_Episode 12"), "Frieren - Episode 12.mkv"));
        assertFalse(AniyomiHandoff.matches(dir, "Frieren - Episode 2.mkv"));
        assertFalse(AniyomiHandoff.matches(dir, "Frieren - Episode 13.mkv"));
        assertFalse(AniyomiHandoff.matches(dir, "Other - Episode 12.mkv"));
        assertFalse(AniyomiHandoff.matches(dir, null));
    }
}
