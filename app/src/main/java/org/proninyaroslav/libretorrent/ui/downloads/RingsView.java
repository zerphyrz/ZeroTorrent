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

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/**
 * The app icon as a live display. Each ring is one running download, laid out as a map of the
 * file: every connection fills its own arc. Without downloads the plain icon is shown.
 */
public class RingsView extends View {
    public static final int RINGS = 3;
    // Proportions of the icon, relative to its outer radius
    private static final float[] RADIUS = {0.908f, 0.602f, 0.362f};
    private static final float[] WIDTH = {0.183f, 0.127f, 0.077f};
    private static final int TRACK_ALPHA = 0x26;
    private static final int IDLE_ALPHA = 0x40;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private List<float[]> rings = new ArrayList<>();
    private final int color;

    public RingsView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);

        color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(color);
    }

    /** @param rings downloaded spans of up to three files, the first one is the outer ring */
    public void setRings(List<float[]> rings) {
        this.rings = rings;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        int size = Math.min(getMeasuredWidth(), getMeasuredHeight());
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float center = getWidth() / 2f;
        for (int i = 0; i < RINGS; i++) {
            float r = center * RADIUS[i];
            oval.set(center - r, center - r, center + r, center + r);
            paint.setStrokeWidth(center * WIDTH[i]);
            paint.setAlpha(rings.isEmpty() ? IDLE_ALPHA : TRACK_ALPHA);
            canvas.drawOval(oval, paint);
            if (i >= rings.size()) {
                continue;
            }
            paint.setAlpha(0xff);
            var spans = rings.get(i);
            for (int s = 0; s + 1 < spans.length; s += 2) {
                float sweep = (spans[s + 1] - spans[s]) * 360;
                if (sweep > 0) {
                    canvas.drawArc(oval, spans[s] * 360 - 90, Math.max(0.6f, sweep), false, paint);
                }
            }
        }
    }
}
