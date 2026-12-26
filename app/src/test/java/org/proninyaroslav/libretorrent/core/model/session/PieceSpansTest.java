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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Random;

public class PieceSpansTest {
    @Test
    public void joinsNeighbours() {
        assertArrayEquals(new float[]{0, 0.5f, 0.75f, 1},
                PieceSpans.of(new boolean[]{true, true, false, true}, null), 1e-6f);
    }

    @Test
    public void litLengthIsTheProgress() {
        var have = new boolean[5000];
        var random = new Random(1);
        int done = 0;
        for (int i = 0; i < have.length; i++) {
            have[i] = random.nextInt(3) == 0;
            done += have[i] ? 1 : 0;
        }
        var spans = PieceSpans.of(have, null);
        assertEquals((float) done / have.length, length(spans), 1e-2f);
        assertTrue(spans.length <= 180);
    }

    @Test
    public void completeIsOneSpan() {
        var have = new boolean[1234];
        Arrays.fill(have, true);
        assertArrayEquals(new float[]{0, 1}, PieceSpans.of(have, null), 1e-6f);
    }

    @Test
    public void ignoresUnwantedPieces() {
        assertArrayEquals(new float[]{0, 1},
                PieceSpans.of(new boolean[]{true, true, false, false}, new boolean[]{true, true, false, false}), 1e-6f);
    }

    @Test
    public void copesWithoutPieces() {
        assertEquals(0, PieceSpans.of(new boolean[0], new boolean[0]).length);
        assertEquals(0, PieceSpans.of(new boolean[]{true}, new boolean[]{false}).length);
    }

    private static float length(float[] spans) {
        float sum = 0;
        for (int i = 0; i < spans.length; i += 2) {
            sum += spans[i + 1] - spans[i];
        }
        return sum;
    }
}
