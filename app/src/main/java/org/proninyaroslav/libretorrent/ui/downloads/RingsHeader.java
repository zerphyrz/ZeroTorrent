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

package org.proninyaroslav.libretorrent.ui.downloads;

import android.view.View;

import androidx.annotation.NonNull;

import org.proninyaroslav.libretorrent.databinding.RingsHeaderBinding;

import java.util.List;

/** The rings with the total speed in the middle and a line of text below. */
public final class RingsHeader {
    private RingsHeader() {
    }

    /** @param rings one per running download, empty if nothing is running */
    public static void show(@NonNull RingsHeaderBinding header, @NonNull List<float[]> rings,
                            double speed, @NonNull CharSequence summary) {
        header.rings.setRings(rings);
        int visibility = rings.isEmpty() ? View.GONE : View.VISIBLE;
        header.speed.setVisibility(visibility);
        header.speedUnit.setVisibility(visibility);
        if (!rings.isEmpty()) {
            var text = DownloadText.speed(header.getRoot().getContext(), speed);
            header.speed.setText(text[0]);
            header.speedUnit.setText(text[1]);
        }
        header.summary.setText(summary);
    }
}
