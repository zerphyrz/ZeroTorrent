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

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadPrefs;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.FetchException;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;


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
    private static final Map<String, Run> RUNNING = new ConcurrentHashMap<>();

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
    private static void addJavaScript(Context context, List<String> args) {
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
        args.addAll(List.of("--plugin-dirs", plugins.getPath(),
                "--extractor-args", "youtubejsc-zerotor:socket=" + socket));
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
            Python.discard();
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
        var lock = IN_USE.readLock();
        lock.lockInterruptibly();
        var run = new Run();
        var expired = new AtomicBoolean();
        var last = new AtomicReference<>("");
        var deadline = new AtomicLong(System.nanoTime() + START_TIMEOUT);
        var watchdog = !impatient ? null : YtDlpPackage.TIMER.scheduleWithFixedDelay(() -> {
            if (System.nanoTime() - deadline.get() > 0 && expired.compareAndSet(false, true)) {
                run.stop();
            }
        }, 1, 1, TimeUnit.SECONDS);
        RUNNING.put(id, run);
        try {
            var command = baseArguments(app);
            command.addAll(args);
            var process = Python.run(setup(app), command);
            run.start(process);
            var errors = new StringBuffer();
            var errorReader = new Thread(() -> {
                try {
                    read(process.getErrorStream(), line -> errors.append(line).append('\n'));
                } catch (IOException e) {
                    // Stopped
                }
            }, "yt-dlp-errors");
            errorReader.start();
            var output = new StringBuilder();
            int code;
            try {
                read(process.getInputStream(), line -> {
                    output.append(line).append('\n');
                    if (onLine != null && !line.isEmpty() && !line.startsWith("{")) {
                        last.set(line);
                        deadline.set(System.nanoTime()
                                + (line.contains("JS challenge") ? SCRIPT_TIMEOUT : STEP_TIMEOUT));
                        onLine.accept(line);
                    }
                });
                errorReader.join();
                code = process.waitFor();
            } catch (IOException e) {
                // Reading fails if it was stopped meanwhile
                code = -1;
            } catch (InterruptedException e) {
                run.stop();
                throw e;
            }
            if (expired.get()) {
                throw new IOException(last.get().isEmpty() ? "yt-dlp took too long to start."
                        : "yt-dlp got no answer. Last step: " + last.get());
            }
            if (run.stopped) {
                throw new InterruptedException();
            }
            if (code != 0) {
                throw failure(errors.toString());
            }
            return output.toString();
        } finally {
            RUNNING.remove(id, run);
            run.close();
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            if (!run.stopped) {
                // Most often, there is another step
                Python.warm(setup(app));
            }
            lock.unlock();
        }
    }

    private static void read(InputStream stream, Consumer<String> onLine) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            for (var line = reader.readLine(); line != null; line = reader.readLine()) {
                onLine.accept(line);
            }
        }
    }

    private static final class Run {
        private Process process;
        private volatile boolean stopped;

        private synchronized void start(Process process) {
            this.process = process;
            if (stopped) {
                Python.stop(process);
            }
        }

        /** Ends anything left over, and releases the pipes. */
        private synchronized void close() {
            if (process != null) {
                Python.stop(process);
            }
        }

        private synchronized void stop() {
            stopped = true;
            if (process != null) {
                Python.stop(process);
            }
        }
    }

    /** The same environment as in the library, which has no way to keep a process ready. */
    private static Python.Setup setup(Context context) {
        var packages = new File(root(context), "packages");
        var python = new File(packages, "python/usr").getPath();
        var binaries = context.getApplicationInfo().nativeLibraryDir;
        return new Python.Setup(new File(binaries, "libpython.so").getPath(), program(context).getPath(), Map.of(
                "LD_LIBRARY_PATH", python + "/lib:" + new File(packages, "ffmpeg/usr/lib"),
                "SSL_CERT_FILE", python + "/etc/tls/cert.pem",
                "PATH", System.getenv("PATH") + ":" + binaries,
                "PYTHONHOME", python,
                "PYTHONIOENCODING", "utf-8",
                "HOME", python,
                "TMPDIR", context.getCacheDir().getPath()));
    }

    private static List<String> baseArguments(Context context) {
        var binaries = context.getApplicationInfo().nativeLibraryDir;
        var args = new ArrayList<>(List.of("--js-runtimes", "quickjs:" + new File(binaries, "libqjs.so"),
                "--ffmpeg-location", new File(binaries, "libffmpeg.so").getPath(),
                "--cache-dir", cache(context).getPath()));
        addJavaScript(context, args);
        return args;
    }

    /** Loads yt-dlp in the background if it will probably be needed. Does nothing before the first use. */
    public static void warmUp(@NonNull Context context) {
        var appContext = context.getApplicationContext();
        if (PreferenceManager.getDefaultSharedPreferences(appContext).getString(KEY_VERSION, "").isEmpty()) {
            return;
        }
        var thread = new Thread(() -> {
            try {
                prepare(appContext);
            } catch (IOException e) {
                Log.w(TAG, "Unable to prepare", e);
                return;
            }
            var lock = IN_USE.readLock();
            lock.lock();
            try {
                Python.warm(setup(appContext));
            } finally {
                lock.unlock();
            }
        }, "yt-dlp-warm-up");
        thread.setDaemon(true);
        thread.start();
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
        var run = RUNNING.get(id);
        if (run != null) {
            run.stop();
        }
    }

    private static IOException failure(String output) {
        var message = errorOf(output);
        return NETWORK_ERROR.matcher(message).find()
                ? new IOException(message)
                : new FetchException(FetchException.Reason.EXTRACTOR, message);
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
