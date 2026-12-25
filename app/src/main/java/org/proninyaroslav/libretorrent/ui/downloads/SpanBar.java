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
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

/** A progress bar that shows which parts of a file have been downloaded. */
public class SpanBar extends View {
    private static final int TRACK_ALPHA = 0x2e;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private float[] spans = new float[0];
    private final int color;
    private final int errorColor;

    public SpanBar(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);

        color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface);
        errorColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError);
        paint.setColor(color);
    }

    public void setSpans(float[] spans, boolean error) {
        this.spans = spans;
        paint.setColor(error ? errorColor : color);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        clip.rewind();
        clip.addRoundRect(0, 0, w, h, h / 2f, h / 2f, Path.Direction.CW);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.clipPath(clip);
        paint.setAlpha(TRACK_ALPHA);
        canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        paint.setAlpha(0xff);
        for (int i = 0; i + 1 < spans.length; i += 2) {
            float left = spans[i] * getWidth();
            float right = Math.max(left + 1, spans[i + 1] * getWidth());
            if (spans[i + 1] > spans[i]) {
                canvas.drawRect(left, 0, right, getHeight(), paint);
            }
        }
    }
}
