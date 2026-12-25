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

import org.proninyaroslav.libretorrent.core.video.VideoOptions;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** A download as it is stored between app launches. Guarded by {@link HttpDownloadManager}. */
public class HttpDownload {
    public enum State {
        QUEUED, RUNNING,
        /** Will continue on its own, for example when the network is back. */
        WAITING,
        PAUSED, FINISHED, FAILED
    }

    /** Values of {@link #error} besides the names of FetchException.Reason. */
    public static final String ERROR_NETWORK = "NETWORK";
    public static final String ERROR_METERED = "METERED";

    public String id = UUID.randomUUID().toString();
    public String url;
    public Map<String, String> headers = new HashMap<>();
    public String dir;
    /** Null until the server has named the file. */
    public String fileName;
    public State state = State.QUEUED;
    public String error;
    public String errorDetail;
    public long done;
    public long total = -1;
    /** The folder is created by Aniyomi; wait for it instead of creating it. */
    public boolean fromAniyomi;
    public long addedAt = System.currentTimeMillis();
    /** Set if the link leads to a page, whose video has to be found first. */
    public VideoOptions video;
    /** Path of the finished file. */
    public String path;
}
