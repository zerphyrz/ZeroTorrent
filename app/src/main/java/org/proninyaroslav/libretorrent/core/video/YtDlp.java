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

package org.proninyaroslav.libretorrent.core.video;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLException;
import com.yausername.youtubedl_android.YoutubeDLRequest;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.fetch.FetchException;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import kotlin.Unit;

/** Runs yt-dlp, which is a Python program, together with ffmpeg. */
public final class YtDlp {
    private static final String TAG = YtDlp.class.getSimpleName();
    private static final String KEY_CHECKED = "video_ytdlp_checked";
    private static final long CHECK_INTERVAL = TimeUnit.DAYS.toMillis(4);
    private static final Pattern NETWORK_ERROR = Pattern.compile(
            "(?i)timed out|name resolution|resolve host|no address associated|network is unreachable"
                    + "|connection (?:refused|reset|aborted)|remote end closed|incomplete read");

    /** Replacing yt-dlp while it runs would break it. */
    private static final ReadWriteLock IN_USE = new ReentrantReadWriteLock();

    private YtDlp() {
    }

    /** Unpacks the programs on first use, which takes some seconds, and looks for updates. */
    public static void prepare(@NonNull Context context) throws IOException {
        try {
            YoutubeDL.getInstance().init(context.getApplicationContext());
            FFmpeg.getInstance().init(context.getApplicationContext());
        } catch (YoutubeDLException | RuntimeException e) {
            throw new FetchException(FetchException.Reason.STORAGE,
                    e.getMessage() == null ? e.toString() : e.getMessage(), 0, e);
        }
        var pref = PreferenceManager.getDefaultSharedPreferences(context);
        long now = System.currentTimeMillis();
        if (pref.getBoolean(context.getString(R.string.pref_key_video_auto_update), true)
                && Math.abs(now - pref.getLong(KEY_CHECKED, 0)) > CHECK_INTERVAL) {
            pref.edit().putLong(KEY_CHECKED, now).apply();
            try {
                update(context);
            } catch (IOException e) {
                Log.w(TAG, "Unable to update yt-dlp", e);
            }
        }
    }

    /**
     * Sites change often, and old versions of yt-dlp stop working with them.
     *
     * @return false if it was up to date
     */
    public static boolean update(@NonNull Context context) throws IOException {
        var lock = IN_USE.writeLock();
        if (!lock.tryLock()) {
            throw new IOException(context.getString(R.string.video_update_busy));
        }
        try {
            YoutubeDL.getInstance().init(context.getApplicationContext());
            return YoutubeDL.getInstance().updateYoutubeDL(
                    context.getApplicationContext(), YoutubeDL.UpdateChannel._STABLE)
                    == YoutubeDL.UpdateStatus.DONE;
        } catch (YoutubeDLException | RuntimeException e) {
            throw new IOException(e.getCause() == null ? e.getMessage() : e.getCause().getMessage(), e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * @param id     for {@link #stop}
     * @param onLine gets each line of the output while the program runs
     * @return the whole output
     */
    @NonNull
    static String run(@NonNull List<String> args, @NonNull String id, @Nullable Consumer<String> onLine)
            throws IOException, InterruptedException {
        var request = new YoutubeDLRequest(Collections.<String>emptyList());
        request.addCommands(args);
        var lock = IN_USE.readLock();
        lock.lockInterruptibly();
        try {
            return YoutubeDL.getInstance().execute(request, id, false,
                    onLine == null ? null : (progress, eta, line) -> {
                        onLine.accept(line);
                        return Unit.INSTANCE;
                    }).getOut();
        } catch (YoutubeDL.CanceledException e) {
            throw new InterruptedException();
        } catch (YoutubeDLException e) {
            throw failure(e);
        } finally {
            lock.unlock();
        }
    }

    /** @return null if it is the version that came with the app */
    @Nullable
    public static String version(@NonNull Context context) {
        return YoutubeDL.getInstance().version(context.getApplicationContext());
    }

    static void stop(@NonNull String id) {
        YoutubeDL.getInstance().destroyProcessById(id);
    }

    private static IOException failure(YoutubeDLException e) {
        var message = errorOf(e.getMessage());
        return NETWORK_ERROR.matcher(message).find()
                ? new IOException(message, e)
                : new FetchException(FetchException.Reason.EXTRACTOR, message, 0, e);
    }

    /** Picks the error out of the output, and leaves out the advice on how to report bugs. */
    static String errorOf(@Nullable String output) {
        if (output == null) {
            return "";
        }
        String error = null;
        for (var line : output.split("\\R")) {
            if (line.startsWith("ERROR:")) {
                error = line.substring(6);
            }
        }
        if (error == null) {
            var lines = output.trim().split("\\R");
            error = lines[lines.length - 1];
        }
        return error.replaceFirst("; please report this issue on.*", "")
                .replaceFirst("(?i)\\s*(?:See|Use|Also see)\\s+(?:https?://|--).*", "")
                .trim();
    }
}
