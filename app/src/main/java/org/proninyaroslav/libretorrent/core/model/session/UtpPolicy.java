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

package org.proninyaroslav.libretorrent.core.model.session;

/**
 * Decides whether new connections may use uTP.
 *
 * uTP steps back as soon as other traffic appears and suffers from every lost packet, so that TCP
 * is about twice as fast over the same line. But libtorrent tries uTP first wherever it's allowed.
 * So TCP goes first, and uTP joins for torrents that don't find enough peers that way: it
 * gets through to some that are behind a router.
 */
class UtpPolicy {
    static final int FEW_PEERS = 20;
    static final int ENOUGH_PEERS = 40;
    static final long PATIENCE_MS = 15_000;

    private volatile boolean allowed;
    private long fewSince = -1;

    boolean isAllowed() {
        return allowed;
    }

    /**
     * TCP goes first again, because a new torrent begins.
     *
     * @return true if the decision has changed
     */
    synchronized boolean restart() {
        return update(0, -1);
    }

    /**
     * @param minPeers connected peers of the downloading torrent that has the fewest of them,
     *                 or -1 if nothing is downloading
     * @return true if the decision has changed
     */
    synchronized boolean update(long nowMs, int minPeers) {
        boolean before = allowed;
        if (minPeers < 0) {
            allowed = false;
            fewSince = -1;
        } else if (minPeers >= FEW_PEERS) {
            fewSince = -1;
            allowed = allowed && minPeers < ENOUGH_PEERS;
        } else if (fewSince < 0) {
            fewSince = nowMs;
        } else if (nowMs - fewSince >= PATIENCE_MS) {
            allowed = true;
        }
        return allowed != before;
    }
}
