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

import androidx.annotation.NonNull;

import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode;
import org.proninyaroslav.libretorrent.ui.downloads.RingsView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * What the rings above the torrents show.
 *
 * @param rings pieces of up to three running downloads from outside to inside: those with peers
 *              first, then by age
 */
record TorrentRings(List<float[]> rings, int downloading, int seeding, int peers,
                    long downloadSpeed, long uploadSpeed) {

    static TorrentRings of(@NonNull List<TorrentInfo> torrents, @NonNull Function<String, float[]> spans) {
        var running = new ArrayList<TorrentInfo>();
        int seeding = 0;
        int peers = 0;
        long down = 0;
        long up = 0;
        for (var info : torrents) {
            up += info.uploadSpeed;
            if (info.stateCode == TorrentStateCode.DOWNLOADING
                    || info.stateCode == TorrentStateCode.DOWNLOADING_METADATA) {
                running.add(info);
                peers += info.peers;
                down += info.downloadSpeed;
            } else if (info.stateCode == TorrentStateCode.SEEDING) {
                seeding++;
            }
        }
        running.sort(Comparator.comparing((TorrentInfo info) -> info.peers == 0)
                .thenComparingLong(info -> info.dateAdded)
                .thenComparing(info -> info.torrentId));
        var rings = new ArrayList<float[]>();
        for (var info : running.subList(0, Math.min(RingsView.RINGS, running.size()))) {
            rings.add(spans.apply(info.torrentId));
        }
        return new TorrentRings(rings, running.size(), seeding, peers, down, up);
    }
}
