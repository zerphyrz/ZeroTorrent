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

import androidx.annotation.NonNull;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.download.HttpDownload;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadItem;
import org.proninyaroslav.libretorrent.core.fetch.FetchException;
import org.proninyaroslav.libretorrent.core.fetch.FetchProgress;

import java.util.Locale;

/** Turns downloads into readable text. */
final class DownloadText {
    private static final int[] UNITS = {
            R.string.http_unit_kb, R.string.http_unit_mb, R.string.http_unit_gb
    };

    private DownloadText() {
    }

    /** @return a number and its unit, such as "48.2" and "MB/s" */
    static String[] speed(@NonNull Context context, double bytes) {
        double value = bytes / 1000;
        int unit = 0;
        while (value >= 999.5 && unit < UNITS.length - 1) {
            value /= 1000;
            unit++;
        }
        var number = String.format(Locale.getDefault(), value < 99.95 && unit > 0 ? "%.1f" : "%.0f", value);
        return new String[]{number, context.getString(UNITS[unit])};
    }

    private static String size(Context context, long bytes) {
        return android.text.format.Formatter.formatShortFileSize(context, bytes);
    }

    static String duration(@NonNull Context context, long seconds) {
        if (seconds < 60) {
            return context.getString(R.string.http_seconds, Math.max(1, seconds));
        }
        if (seconds < 3600) {
            return context.getString(R.string.http_minutes, (seconds + 30) / 60);
        }
        return context.getString(R.string.http_hours, seconds / 3600, seconds % 3600 / 60);
    }

    static String status(@NonNull Context context, @NonNull HttpDownloadItem item) {
        return switch (item.state) {
            case FINISHED -> size(context, item.total);
            case FAILED -> error(context, item);
            case QUEUED -> context.getString(R.string.http_state_queued);
            case WAITING -> context.getString(HttpDownload.ERROR_METERED.equals(item.error)
                    ? R.string.http_state_waiting_unmetered : R.string.http_state_waiting);
            case PAUSED -> item.total > 0
                    ? context.getString(R.string.http_state_paused_at, size(context, item.done), size(context, item.total))
                    : context.getString(R.string.http_state_paused);
            case RUNNING -> running(context, item);
        };
    }

    private static String running(Context context, HttpDownloadItem item) {
        if (item.phase == FetchProgress.Phase.PREPARING) {
            return context.getString(R.string.video_state_preparing);
        }
        if (item.phase == FetchProgress.Phase.FINISHING) {
            return context.getString(R.string.video_state_finishing);
        }
        if (item.done == 0) {
            return context.getString(R.string.http_state_connecting);
        }
        if (item.total <= 0) {
            return size(context, item.done);
        }
        var amount = context.getString(
                item.estimated ? R.string.http_amount_estimated : R.string.http_amount,
                size(context, item.done), size(context, item.total));
        long eta = item.eta();
        return eta < 0 ? amount : context.getString(R.string.http_amount_eta, amount, duration(context, eta));
    }

    private static String error(Context context, HttpDownloadItem item) {
        FetchException.Reason reason = null;
        try {
            reason = FetchException.Reason.valueOf(item.error);
        } catch (IllegalArgumentException | NullPointerException e) {
            // A network error
        }
        if (reason == null) {
            return context.getString(R.string.http_error_network);
        }
        return switch (reason) {
            case HTTP_STATUS -> context.getString(R.string.http_error_status, item.errorDetail);
            case LIVE_STREAM -> context.getString(R.string.http_error_live);
            case SEPARATE_AUDIO -> context.getString(R.string.http_error_audio);
            case PROTECTED_STREAM -> context.getString(R.string.http_error_protected);
            case UNSUPPORTED_STREAM -> context.getString(R.string.http_error_unsupported);
            case BAD_PLAYLIST -> context.getString(R.string.http_error_playlist);
            case NO_PROGRESS -> context.getString(R.string.http_error_network);
            case FILE_CHANGED -> context.getString(R.string.http_error_changed);
            case EXTRACTOR -> android.text.TextUtils.isEmpty(item.errorDetail)
                    ? context.getString(R.string.video_error) : item.errorDetail;
            case STORAGE -> context.getString(R.string.http_error_storage, item.errorDetail);
        };
    }
}
