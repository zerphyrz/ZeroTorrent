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

package org.proninyaroslav.libretorrent.core.fetch;

/** An immutable snapshot of a running download. */
public class FetchProgress {
    public enum Phase {
        /** Finding out what to download. */
        PREPARING,
        TRANSFER,
        /** Everything has arrived, and the file is being put together. */
        FINISHING
    }

    public final Phase phase;
    public final String fileName;
    public final long done;
    /** -1 if unknown. */
    public final long total;
    /** The total is extrapolated, as it is for HLS. */
    public final boolean estimated;
    public final double speed;
    public final int connections;
    public final boolean shielded;
    /** Downloaded parts of the file as flat [start, end) pairs, scaled to 0..1. */
    public final float[] spans;

    public FetchProgress(String fileName, long done, long total, boolean estimated,
                         double speed, int connections, boolean shielded, float[] spans) {
        this(Phase.TRANSFER, fileName, done, total, estimated, speed, connections, shielded, spans);
    }

    public FetchProgress(Phase phase, String fileName, long done, long total, boolean estimated,
                         double speed, int connections, boolean shielded, float[] spans) {
        this.phase = phase;
        this.fileName = fileName;
        this.done = done;
        this.total = total;
        this.estimated = estimated;
        this.speed = speed;
        this.connections = connections;
        this.shielded = shielded;
        this.spans = spans;
    }

    public float fraction() {
        return total > 0 ? Math.min(1f, (float) done / total) : 0;
    }
}
