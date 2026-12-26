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

package org.proninyaroslav.libretorrent.ui.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode;

import java.util.List;

public class TorrentRingsTest {
    @Test
    public void addsUpRunningTorrents() {
        var rings = TorrentRings.of(List.of(
                info("new", TorrentStateCode.DOWNLOADING, 9, 100, 10, 5),
                info("old", TorrentStateCode.DOWNLOADING_METADATA, 1, 50, 0, 2),
                info("seed", TorrentStateCode.SEEDING, 0, 0, 30, 7),
                info("paused", TorrentStateCode.PAUSED, 0, 0, 0, 0)
        ), id -> new float[]{id.length()});
        assertEquals(2, rings.downloading());
        assertEquals(1, rings.seeding());
        assertEquals(7, rings.peers());
        assertEquals(150, rings.downloadSpeed());
        assertEquals(40, rings.uploadSpeed());
        assertEquals(2, rings.rings().size());
    }

    @Test
    public void showsTheOldestThree() {
        var asked = new StringBuilder();
        var rings = TorrentRings.of(List.of(
                info("d", TorrentStateCode.DOWNLOADING, 4, 0, 0, 0),
                info("c", TorrentStateCode.DOWNLOADING, 3, 0, 0, 0),
                info("b", TorrentStateCode.DOWNLOADING, 2, 0, 0, 0),
                info("a", TorrentStateCode.DOWNLOADING, 1, 0, 0, 0)
        ), id -> {
            asked.append(id);
            return new float[0];
        });
        assertEquals("abc", asked.toString());
        assertEquals(4, rings.downloading());
    }

    @Test
    public void showsStalledOnesLast() {
        var asked = new StringBuilder();
        TorrentRings.of(List.of(
                info("a", TorrentStateCode.DOWNLOADING, 1, 0, 0, 0),
                info("b", TorrentStateCode.DOWNLOADING, 2, 0, 0, 3)
        ), id -> {
            asked.append(id);
            return new float[0];
        });
        assertEquals("ba", asked.toString());
    }

    @Test
    public void nothingRunning() {
        assertTrue(TorrentRings.of(List.of(), id -> new float[0]).rings().isEmpty());
    }

    private static TorrentInfo info(String id, TorrentStateCode state, long added, long down, long up, int peers) {
        var info = new TorrentInfo(id);
        info.stateCode = state;
        info.dateAdded = added;
        info.downloadSpeed = down;
        info.uploadSpeed = up;
        info.peers = peers;
        return info;
    }
}
