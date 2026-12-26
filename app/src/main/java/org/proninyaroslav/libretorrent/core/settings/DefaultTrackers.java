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

package org.proninyaroslav.libretorrent.core.settings;

import java.util.List;

/**
 * Open trackers that help to find peers, from github.com/ngosang/trackerslist. They are added to
 * new torrents that aren't private. The list can be changed or emptied in the settings.
 */
public final class DefaultTrackers {
    public static final List<String> LIST = List.of(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://open.demonii.com:1337/announce",
            "udp://open.tracker.cl:1337/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://explodie.org:6969/announce",
            "udp://tracker.theoks.net:6969/announce",
            "udp://tracker.qu.ax:6969/announce",
            "udp://tracker.dler.org:6969/announce",
            "udp://tracker.bittor.pw:1337/announce",
            // For networks that block UDP
            "http://tracker.opentrackr.org:1337/announce"
    );

    private DefaultTrackers() {
    }
}
