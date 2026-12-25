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

/** Bytes per second over a sliding window of about three seconds. */
final class SpeedMeter {
    private static final int SLOTS = 12;
    private static final long SLOT_MS = 250;

    private final long[] bytes = new long[SLOTS];
    private long slot = -1;
    private long startedAt = -1;

    synchronized void add(long nowMs, long n) {
        advance(nowMs);
        bytes[(int) (slot % SLOTS)] += n;
    }

    synchronized double speed(long nowMs) {
        if (startedAt < 0) {
            return 0;
        }
        advance(nowMs);
        long sum = 0;
        for (var b : bytes) {
            sum += b;
        }
        long window = Math.min(SLOTS * SLOT_MS - SLOT_MS / 2, nowMs - startedAt);
        return sum * 1000.0 / Math.max(SLOT_MS, window);
    }

    private void advance(long nowMs) {
        long now = nowMs / SLOT_MS;
        if (startedAt < 0) {
            startedAt = nowMs;
            slot = now;
        }
        if (now - slot >= SLOTS) {
            java.util.Arrays.fill(bytes, 0);
            slot = now;
        }
        while (slot < now) {
            slot++;
            bytes[(int) (slot % SLOTS)] = 0;
        }
    }
}
