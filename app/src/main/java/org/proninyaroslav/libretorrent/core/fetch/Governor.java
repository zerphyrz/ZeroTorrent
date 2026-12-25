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

/**
 * Decides how many connections to use. Doubles them for as long as that makes the download
 * faster, and backs off to what the server accepts when it says it is overloaded.
 */
final class Governor {
    private static final int INITIAL = 32;
    private static final double MIN_GAIN = 1.05;
    private static final long PROBE_AGAIN_MS = 12_000;
    private static final long PUSHBACK_HOLD_MS = 20_000;

    private final int max;
    private int target;
    private int ceiling;
    private int flatSteps;
    private double bestSpeed;
    private long nextStepAt;

    Governor(int max, long nowMs) {
        this.max = Math.max(1, max);
        this.ceiling = this.max;
        this.target = Math.min(this.max, INITIAL);
        this.nextStepAt = nowMs + 1000;
    }

    synchronized int target() {
        return target;
    }

    /** Called periodically with the current speed. */
    synchronized void onTick(long nowMs, double speed) {
        if (nowMs < nextStepAt) {
            return;
        }
        if (ceiling < max) {
            // The hold after a pushback is over, probe carefully
            ceiling = Math.min(max, ceiling + Math.max(1, ceiling / 4));
        }
        if (target >= ceiling) {
            target = ceiling;
            nextStepAt = nowMs + PROBE_AGAIN_MS;
            return;
        }
        if (speed > bestSpeed * MIN_GAIN) {
            bestSpeed = speed;
            flatSteps = 0;
        } else if (++flatSteps >= 2) {
            // More connections don't help now. Conditions change, so try again later.
            flatSteps = 0;
            bestSpeed = speed;
            nextStepAt = nowMs + PROBE_AGAIN_MS;
            return;
        }
        target = Math.min(ceiling, target * 2);
        nextStepAt = nowMs + 1000;
    }

    /** The server refused a connection while {@code working} others were being served. */
    synchronized void onPushback(long nowMs, int working) {
        int allowed = Math.max(1, Math.min(working, target - 1));
        if (allowed < ceiling) {
            ceiling = allowed;
            target = allowed;
        }
        nextStepAt = nowMs + PUSHBACK_HOLD_MS;
    }
}
