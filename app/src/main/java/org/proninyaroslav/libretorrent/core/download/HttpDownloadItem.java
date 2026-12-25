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

import org.proninyaroslav.libretorrent.core.fetch.FetchProgress;
import org.proninyaroslav.libretorrent.core.fetch.FileNames;

import java.util.Arrays;

/** What the UI shows about a download at some moment. */
public class HttpDownloadItem {
    private static final float[] NOTHING = new float[0];
    private static final float[] EVERYTHING = {0, 1};

    public final String id;
    public final String url;
    public final String name;
    public final String path;
    public final HttpDownload.State state;
    public final String error;
    public final String errorDetail;
    public final long done;
    public final long total;
    public final boolean estimated;
    public final double speed;
    public final int connections;
    public final boolean shielded;
    public final float[] spans;
    public final FetchProgress.Phase phase;
    public final boolean video;

    HttpDownloadItem(HttpDownload d, FetchProgress p) {
        id = d.id;
        video = d.video != null;
        url = d.url;
        path = d.path;
        state = d.state;
        error = d.error;
        errorDetail = d.errorDetail;
        name = p != null && p.fileName != null ? p.fileName
                : d.fileName != null ? d.fileName : FileNames.guess(d.url, null);
        boolean running = p != null && state == HttpDownload.State.RUNNING;
        phase = running ? p.phase : FetchProgress.Phase.TRANSFER;
        done = running ? p.done : d.done;
        total = running ? p.total : d.total;
        estimated = running && p.estimated;
        speed = running ? p.speed : 0;
        connections = running ? p.connections : 0;
        shielded = running && p.shielded;
        if (state == HttpDownload.State.FINISHED) {
            spans = EVERYTHING;
        } else if (running) {
            spans = p.spans;
        } else {
            spans = total > 0 ? new float[]{0, Math.min(1f, (float) done / total)} : NOTHING;
        }
    }

    public boolean isActive() {
        return state == HttpDownload.State.RUNNING || state == HttpDownload.State.QUEUED
                || state == HttpDownload.State.WAITING;
    }

    /** @return seconds left, or -1 if unknown */
    public long eta() {
        return speed > 1024 && total > done ? (long) ((total - done) / speed) : -1;
    }

    public boolean sameContent(HttpDownloadItem o) {
        return name.equals(o.name) && state == o.state && phase == o.phase && done == o.done && total == o.total
                && speed == o.speed && java.util.Objects.equals(error, o.error)
                && Arrays.equals(spans, o.spans);
    }
}
