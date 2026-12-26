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
import org.proninyaroslav.libretorrent.core.download.HttpDownloadPrefs;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.FetchException;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import kotlin.Unit;

/** Runs yt-dlp, which is a Python program, together with ffmpeg. */
public final class YtDlp {
    private static final String TAG = YtDlp.class.getSimpleName();
    private static final String KEY_CHECKED = "video_ytdlp_checked";
    private static final String KEY_VERSION = "video_ytdlp_version";
    /** The version that has been downloaded but isn't in use yet. */
    private static final String KEY_STAGED = "video_ytdlp_staged";
    /** The version in res/raw/ytdlp. */
    private static final String BUNDLED = "2026.12.12";
    private static final long CHECK_INTERVAL = TimeUnit.DAYS.toMillis(2);
    private static final long RETRY_INTERVAL = TimeUnit.HOURS.toMillis(1);
    private static final long UPDATE_TIMEOUT = TimeUnit.SECONDS.toMillis(60);
    /** Python compiles the program when it runs for the first time. */
    private static final long START_TIMEOUT = TimeUnit.MINUTES.toNanos(6);
    /** Longer than all attempts of yt-dlp to reach a server. */
    private static final long STEP_TIMEOUT = TimeUnit.SECONDS.toNanos(90);
    /** QuickJS needs minutes on slow phones, and is silent meanwhile. */
    private static final long SCRIPT_TIMEOUT = TimeUnit.MINUTES.toNanos(8);
    private static final int MAX_PLAYERS = 4;
    private static final Object UPDATE = new Object();
    private static final Pattern NETWORK_ERROR = Pattern.compile(
            "(?i)timed out|name resolution|resolve host|no address associated|network is unreachable"
                    + "|connection (?:refused|reset|aborted)|remote end closed|incomplete read");

    /** Replacing yt-dlp while it runs would break it. */
    private static final ReadWriteLock IN_USE = new ReentrantReadWriteLock();

    /** Null until this process has written it, so that it is never one of an older version of the app. */
    private static File pluginWritten;
    private static volatile Context app;

    private YtDlp() {
    }

    private static File root(Context context) {
        return new File(context.getNoBackupFilesDir(), YoutubeDL.baseName);
    }

    /** Where the library looks for yt-dlp. Python can also run a directory. */
    private static File program(Context context) {
        return new File(new File(root(context), YoutubeDL.ytdlpDirName), YoutubeDL.ytdlpBin);
    }

    private static File staged(Context context) {
        return new File(root(context), "yt-dlp-new");
    }

    /** Prepared JavaScript players of YouTube, some megabytes each. */
    private static File cache(Context context) {
        return new File(context.getCacheDir(), "yt-dlp");
    }

    /** YouTube has a new player every few days, and yt-dlp doesn't delete the old ones. */
    private static void trimCache(Context context) {
        var files = new File(cache(context), "challenge-solver").listFiles();
        if (files == null) {
            return;
        }
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = MAX_PLAYERS; i < files.length; i++) {
            files[i].delete();
        }
    }

    /** Lets yt-dlp use the WebView. Without it, QuickJS does the work. */
    private static void addJavaScript(Context context, YoutubeDLRequest request) {
        var socket = WebViewJs.start(context);
        if (socket == null) {
            return;
        }
        // yt-dlp wants a directory of plugins, which contain Python packages
        var plugins = new File(root(context), "plugins");
        var file = new File(plugins, "zerotor/yt_dlp_plugins/extractor/zerotor.py");
        try {
            synchronized (WebViewJs.class) {
                var dir = file.getParentFile();
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("Can't create " + dir);
                }
                if (pluginWritten == null) {
                    var temp = new File(dir, "zerotor.tmp");
                    try (var in = context.getResources().openRawResource(R.raw.ytdlp_webview);
                         var out = new FileOutputStream(temp)) {
                        var buf = new byte[8192];
                        for (int n; (n = in.read(buf)) > 0; ) {
                            out.write(buf, 0, n);
                        }
                    }
                    if (!temp.renameTo(file)) {
                        throw new IOException("Can't create " + file);
                    }
                    pluginWritten = file;
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "Unable to add the plugin", e);
            return;
        }
        trimCache(context);
        request.addOption("--plugin-dirs", plugins.getPath());
        request.addOption("--extractor-args", "youtubejsc-zerotor:socket=" + socket);
        request.addOption("--cache-dir", cache(context).getPath());
    }

    /** Unpacks the programs on first use, which takes some seconds. Doesn't need the network. */
    public static void prepare(@NonNull Context context) throws IOException {
        context = context.getApplicationContext();
        app = context;
        try {
            install(context);
            YoutubeDL.getInstance().init(context);
            FFmpeg.getInstance().init(context);
        } catch (YoutubeDLException | RuntimeException e) {
            var cause = e.getCause() == null ? e : e.getCause();
            throw new FetchException(FetchException.Reason.STORAGE,
                    cause.getMessage() == null ? cause.toString() : cause.getMessage(), 0, e);
        }
    }

    /** Puts a new version in place, unless the old one is running. */
    private static synchronized void install(Context context) throws IOException {
        var pref = PreferenceManager.getDefaultSharedPreferences(context);
        var program = program(context);
        var installed = pref.getString(KEY_VERSION, "");
        boolean usable = program.isDirectory() && YtDlpPackage.isComplete(program) && !installed.isEmpty();
        var staged = staged(context);
        var stagedVersion = pref.getString(KEY_STAGED, "");
        if (stagedVersion.compareTo(BUNDLED) <= 0 || !YtDlpPackage.isComplete(staged)) {
            stagedVersion = BUNDLED;
        }
        if (usable && installed.compareTo(stagedVersion) >= 0) {
            return;
        }
        var lock = IN_USE.writeLock();
        if (!lock.tryLock()) {
            // Next time
            return;
        }
        try {
            if (stagedVersion.equals(BUNDLED)) {
                YtDlpPackage.unpack(context.getResources().openRawResource(R.raw.ytdlp), staged);
            }
            YtDlpPackage.delete(program);
            var parent = program.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs() || !staged.renameTo(program)) {
                throw new FetchException(FetchException.Reason.STORAGE, "Can't create " + program);
            }
            YtDlpPackage.delete(cache(context));
            pref.edit().putString(KEY_VERSION, stagedVersion).remove(KEY_STAGED).apply();
        } finally {
            lock.unlock();
        }
    }

    /** Looks for a new version from time to time. Never makes anyone wait. */
    public static void updateInBackground(@NonNull Context context) {
        if (!isUpdateDue(context, CHECK_INTERVAL)) {
            return;
        }
        var thread = new Thread(() -> {
            try {
                update(context);
            } catch (IOException e) {
                Log.w(TAG, "Unable to update yt-dlp", e);
            }
        }, "yt-dlp-update");
        thread.setDaemon(true);
        thread.start();
    }

    /** @return true if there is a new version, which may work where the old one has failed */
    static boolean updateAfterFailure(@NonNull Context context) {
        if (!isUpdateDue(context, RETRY_INTERVAL)) {
            return false;
        }
        try {
            return update(context);
        } catch (IOException e) {
            Log.w(TAG, "Unable to update yt-dlp", e);
            return false;
        }
    }

    private static boolean isUpdateDue(Context context, long interval) {
        var pref = PreferenceManager.getDefaultSharedPreferences(context);
        return pref.getBoolean(context.getString(R.string.pref_key_video_auto_update), true)
                && Math.abs(System.currentTimeMillis() - pref.getLong(KEY_CHECKED, 0)) > interval;
    }

    /**
     * Sites change often, and old versions of yt-dlp stop working with them.
     *
     * @return false if it was up to date
     */
    public static boolean update(@NonNull Context context) throws IOException {
        context = context.getApplicationContext();
        var pref = PreferenceManager.getDefaultSharedPreferences(context);
        synchronized (UPDATE) {
            var config = new FetchConfig();
            config.shield = new HttpDownloadPrefs(context).shield();
            pref.edit().remove(KEY_STAGED).putLong(KEY_CHECKED, System.currentTimeMillis()).commit();
            var version = YtDlpPackage.download(new HttpStack(config), YtDlpPackage.URL, version(context),
                    new File(root(context), "yt-dlp-download"), UPDATE_TIMEOUT);
            if (version == null) {
                return false;
            }
            var staged = staged(context);
            YtDlpPackage.delete(staged);
            if (!new File(root(context), "yt-dlp-download").renameTo(staged)) {
                throw new IOException("Can't create " + staged);
            }
            pref.edit().putString(KEY_STAGED, version).commit();
        }
        install(context);
        return true;
    }

    @NonNull
    static String run(@NonNull List<String> args, @NonNull String id, @Nullable Consumer<String> onLine)
            throws IOException, InterruptedException {
        return run(args, id, onLine, false);
    }

    /**
     * @param id       for {@link #stop}
     * @param onLine   gets each line of the output while the program runs
     * @param impatient give up if there is no output for a while
     * @return the whole output
     */
    @NonNull
    static String run(@NonNull List<String> args, @NonNull String id, @Nullable Consumer<String> onLine,
                      boolean impatient) throws IOException, InterruptedException {
        var request = new YoutubeDLRequest(Collections.<String>emptyList());
        request.addCommands(args);
        addJavaScript(app, request);
        var lock = IN_USE.readLock();
        lock.lockInterruptibly();
        var expired = new AtomicBoolean();
        var last = new AtomicReference<>("");
        var deadline = new AtomicLong(System.nanoTime() + START_TIMEOUT);
        var watchdog = !impatient ? null : YtDlpPackage.TIMER.scheduleWithFixedDelay(() -> {
            if (System.nanoTime() - deadline.get() > 0 && expired.compareAndSet(false, true)) {
                stop(id);
            }
        }, 1, 1, TimeUnit.SECONDS);
        try {
            return YoutubeDL.getInstance().execute(request, id, false,
                    onLine == null ? null : (progress, eta, line) -> {
                        if (!line.startsWith("{")) {
                            last.set(line);
                            deadline.set(System.nanoTime()
                                    + (line.contains("JS challenge") ? SCRIPT_TIMEOUT : STEP_TIMEOUT));
                            onLine.accept(line);
                        }
                        return Unit.INSTANCE;
                    }).getOut();
        } catch (YoutubeDL.CanceledException | YoutubeDLException e) {
            if (expired.get()) {
                throw new IOException(last.get().isEmpty() ? "yt-dlp took too long to start."
                        : "yt-dlp got no answer. Last step: " + last.get(), e);
            }
            if (e instanceof YoutubeDLException failure) {
                throw failure(failure);
            }
            throw new InterruptedException();
        } finally {
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            lock.unlock();
        }
    }

    /** Picks the data out of an output that also has messages. */
    static String jsonOf(String output) throws IOException {
        var lines = output.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].startsWith("{")) {
                return lines[i];
            }
        }
        throw new FetchException(FetchException.Reason.EXTRACTOR, "No data");
    }

    @NonNull
    public static String version(@NonNull Context context) {
        var version = PreferenceManager.getDefaultSharedPreferences(context).getString(KEY_VERSION, "");
        return version.compareTo(BUNDLED) > 0 ? version : BUNDLED;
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
