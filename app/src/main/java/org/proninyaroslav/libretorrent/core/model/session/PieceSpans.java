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

import java.util.Arrays;

/** Draws the pieces of a torrent as spans between 0 and 1, for a ring or a bar. */
public final class PieceSpans {
    private static final int PARTS = 90;

    private PieceSpans() {
    }

    /**
     * Pieces arrive in random order. Each part of the ring stands for a range of pieces and is
     * filled as far as they are there, so that the lit length is the progress.
     *
     * @param wanted pieces to download, null for all
     * @return start and end of each span in turn
     */
    public static float[] of(boolean[] have, boolean[] wanted) {
        int total = 0;
        for (int i = 0; i < have.length; i++) {
            total += isWanted(wanted, i) ? 1 : 0;
        }
        if (total == 0) {
            return new float[0];
        }
        int parts = Math.min(PARTS, total);
        var size = new int[parts];
        var done = new int[parts];
        int n = 0;
        for (int i = 0; i < have.length; i++) {
            if (isWanted(wanted, i)) {
                int part = (int) ((long) n++ * parts / total);
                size[part]++;
                done[part] += have[i] ? 1 : 0;
            }
        }
        var spans = new float[parts * 2];
        int used = 0;
        for (int p = 0; p < parts; p++) {
            if (done[p] == 0) {
                continue;
            }
            float start = (float) p / parts;
            float end = done[p] == size[p] ? (float) (p + 1) / parts
                    : start + (float) done[p] / size[p] / parts;
            if (used > 0 && spans[used - 1] == start) {
                spans[used - 1] = end;
            } else {
                spans[used++] = start;
                spans[used++] = end;
            }
        }
        return Arrays.copyOf(spans, used);
    }

    private static boolean isWanted(boolean[] wanted, int piece) {
        return wanted == null || piece >= wanted.length || wanted[piece];
    }
}
