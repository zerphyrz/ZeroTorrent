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

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import org.proninyaroslav.libretorrent.core.fetch.DownloadTask;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.FetchException;
import org.proninyaroslav.libretorrent.core.fetch.FetchProgress;
import org.proninyaroslav.libretorrent.core.fetch.FetchRequest;
import org.proninyaroslav.libretorrent.core.fetch.Fetcher;
import org.proninyaroslav.libretorrent.core.fetch.FileNames;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Downloads the video of a page.
 * <p>
 * yt-dlp finds the streams, and {@link Fetcher} downloads them with many connections. Then yt-dlp
 * runs again: it takes the files for ones that it has downloaded itself, merges them, and converts
 * the result. Streams that the Fetcher can't handle are left to yt-dlp from the start.
 */
public class VideoTask implements DownloadTask {
    private static final String TAG = VideoTask.class.getSimpleName();
    /** The page as the user saw it in the dialog. Optional. */
    public static final String PAGE_FILE = "page.json";
    /** Cookies in the Netscape format. Optional. */
    public static final String COOKIES_FILE = "cookies.txt";
    private static final String INFO_FILE = "info.json";
    private static final String STEM = "media";
    /** Links to streams expire, on many sites after some hours. */
    private static final long INFO_LIFETIME = TimeUnit.HOURS.toMillis(2);
    /** Video sites tolerate fewer connections than file hosts. */
    private static final int MAX_CONNECTIONS = 32;
    private static final int FRAGMENT_CONNECTIONS = 16;
    private static final String PROGRESS_MARK = "ZTPROGRESS|";
    private static final String FILE_MARK = "ZTFILE|";
    private static final Pattern SIMPLE_ID = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Set<String> SIDE_FILES = Set.of("srt", "vtt", "ass", "lrc", "jpg", "png", "webp");

    private final Context context;
    private final HttpStack stack;
    private final FetchConfig config;
    private final VideoOptions options;
    private final String url;
    private final String id;
    private final File dir;
    private final File workDir;
    private final File mediaDir;

    private volatile String name;
    private volatile boolean cancelled;
    private volatile Thread runner;
    private volatile Fetcher fetcher;
    private volatile FetchProgress.Phase phase = FetchProgress.Phase.PREPARING;
    /** Sizes of the streams, -1 if unknown. */
    private volatile long[] sizes = {};
    private volatile int current;
    /** Whether this run has read the page itself in the usual way, so that trying it again is useless. */
    private boolean thorough;
    /** Progress as reported by yt-dlp. */
    private volatile FetchProgress reported;

    private static final class ExpiredException extends IOException {
        ExpiredException(IOException cause) {
            super(cause);
        }
    }

    public VideoTask(@NonNull Context context, @NonNull HttpStack stack, @NonNull FetchConfig config,
                     @NonNull VideoOptions options, @NonNull String url, @NonNull String id,
                     String name, @NonNull File dir, @NonNull File workDir) {
        this.context = context;
        this.stack = stack;
        this.options = options;
        this.url = url;
        this.id = id;
        this.name = name;
        this.dir = dir;
        this.workDir = workDir;
        this.config = new FetchConfig();
        this.config.maxConnections = Math.min(MAX_CONNECTIONS, config.maxConnections);
        this.config.shield = config.shield;
        mediaDir = mediaDir(dir, id);
    }

    /** On the same volume as the result, so that it doesn't have to be copied. */
    private static File mediaDir(File dir, String id) {
        return new File(dir, ".zerotor-" + id.substring(0, 8));
    }

    /** Deletes everything an unfinished download left behind. */
    public static void discard(@NonNull File dir, @NonNull File workDir, @NonNull String id) {
        delete(mediaDir(dir, id));
        delete(workDir);
    }

    private static void delete(File file) {
        var files = file.listFiles();
        if (files != null) {
            for (var f : files) {
                delete(f);
            }
        }
        file.delete();
    }

    @Override
    public File run() throws IOException {
        runner = Thread.currentThread();
        try {
            if (cancelled) {
                return null;
            }
            for (var d : List.of(workDir, mediaDir)) {
                if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) {
                    throw new FetchException(FetchException.Reason.STORAGE, "Can't create " + d);
                }
            }
            YtDlp.prepare(context);
            JsonObject info = hasInfo() ? readInfo() : readPage(true, true);
            File result;
            try {
                fetchStreams(info);
                result = process();
            } catch (ExpiredException e) {
                result = startOver();
            } catch (FetchException e) {
                if (cancelled || thorough || e.reason != FetchException.Reason.EXTRACTOR) {
                    throw e;
                }
                Log.w(TAG, "Looking at the page again", e);
                result = startOver();
            }
            if (cancelled || result == null) {
                return null;
            }
            YtDlp.updateInBackground(context);
            return finish(result);
        } catch (InterruptedException e) {
            if (cancelled) {
                return null;
            }
            throw new IOException(e);
        } catch (IOException e) {
            if (cancelled) {
                return null;
            }
            throw e;
        } finally {
            runner = null;
            Thread.interrupted();
        }
    }

    private File startOver() throws IOException, InterruptedException {
        fetchStreams(readPage(false, false));
        return process();
    }

    @Override
    public void cancel() {
        cancelled = true;
        var f = fetcher;
        if (f != null) {
            f.cancel();
        }
        YtDlp.stop(id);
        var thread = runner;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private List<String> commonArguments() {
        return commonArguments(false);
    }

    private List<String> commonArguments(boolean quick) {
        var args = new ArrayList<>(List.of("--no-playlist", "--no-warnings", "--no-mtime",
                "--socket-timeout", "20", "--retries", "10", "--fragment-retries", "10"));
        if (quick) {
            args.addAll(QuickLookup.arguments());
            return args;
        }
        var cookies = new File(workDir, COOKIES_FILE);
        if (cookies.isFile()) {
            args.add("--cookies");
            args.add(cookies.getPath());
        }
        if (options.userAgent != null) {
            args.add("--user-agent");
            args.add(options.userAgent);
        }
        return args;
    }

    private boolean hasInfo() {
        var file = new File(workDir, INFO_FILE);
        return file.isFile() && Math.abs(System.currentTimeMillis() - file.lastModified()) < INFO_LIFETIME;
    }

    private JsonObject readInfo() throws IOException {
        try {
            return VideoInfo.object(read(new File(workDir, INFO_FILE)));
        } catch (JsonParseException e) {
            throw new FetchException(FetchException.Reason.EXTRACTOR, String.valueOf(e.getMessage()), 0, e);
        }
    }

    /** Lets yt-dlp choose the streams. */
    private JsonObject readPage(boolean usePage, boolean mayBeQuick) throws IOException, InterruptedException {
        phase = FetchProgress.Phase.PREPARING;
        var page = new File(workDir, PAGE_FILE);
        usePage = usePage && page.isFile();
        if (mayBeQuick && !usePage && QuickLookup.isPossible(url)
                && !String.valueOf(options.extraArguments).contains("youtube")) {
            try {
                return readPage(page, false, true);
            } catch (FetchException e) {
                Log.w(TAG, "Quick lookup failed", e);
            }
        }
        return readPage(page, usePage, false);
    }

    private JsonObject readPage(File page, boolean usePage, boolean quick) throws IOException, InterruptedException {
        var args = commonArguments(quick);
        args.addAll(options.selection());
        args.addAll(VideoOptions.split(options.extraArguments));
        args.add("--dump-single-json");
        if (usePage) {
            args.add("--load-info-json");
            args.add(page.getPath());
        } else {
            args.add("--");
            args.add(url);
        }
        var json = YtDlp.run(args, id, null);
        thorough = !usePage && !quick;
        page.delete();
        write(new File(workDir, INFO_FILE), json);
        return readInfo();
    }

    private void fetchStreams(JsonObject info) throws IOException {
        var title = VideoInfo.text(info, "title", null);
        if (name == null) {
            name = title;
        }
        var streams = VideoInfo.array(info, "requested_formats");
        boolean single = streams.isEmpty();
        if (single) {
            streams = List.of(info);
        }
        var sizes = new long[streams.size()];
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = VideoInfo.sizeOf(streams.get(i));
        }
        this.sizes = sizes;
        phase = FetchProgress.Phase.TRANSFER;
        if ("is_live".equals(VideoInfo.text(info, "live_status", null))) {
            return;
        }
        for (int i = 0; i < streams.size() && !cancelled; i++) {
            current = i;
            fetchStream(streams.get(i), single, i);
        }
        fetcher = null;
    }

    private void fetchStream(JsonObject stream, boolean single, int index) throws IOException {
        var formatId = VideoInfo.text(stream, "format_id", "");
        var ext = VideoInfo.text(stream, "ext", "");
        var link = VideoInfo.text(stream, "url", "");
        var protocol = VideoInfo.text(stream, "protocol", "");
        if (!protocol.equals("http") && !protocol.equals("https") || !link.startsWith("http")
                || stream.has("fragments") || !SIMPLE_ID.matcher(formatId).matches()
                || !SIMPLE_ID.matcher(ext).matches()) {
            return;
        }
        // The name that yt-dlp will look for
        var file = new File(mediaDir, STEM + (single ? "" : ".f" + formatId) + "." + ext);
        if (file.isFile()) {
            sizes[index] = file.length();
            return;
        }
        var identity = "yt-dlp " + formatId + " " + VideoInfo.sizeOf(stream);
        fetcher = new Fetcher(stack, config, new FetchRequest(link, headers(stream), mediaDir,
                file.getName(), new File(workDir, "stream-" + formatId), identity));
        if (cancelled) {
            return;
        }
        try {
            fetcher.run();
            sizes[index] = file.length();
        } catch (FetchException e) {
            if (e.reason == FetchException.Reason.NO_PROGRESS || e.reason == FetchException.Reason.STORAGE) {
                throw e;
            }
            if (!thorough && e.reason == FetchException.Reason.HTTP_STATUS) {
                throw new ExpiredException(e);
            }
            // yt-dlp knows more tricks
            Log.w(TAG, "Leaving a stream to yt-dlp", e);
        }
    }

    private static Map<String, String> headers(JsonObject stream) {
        var headers = new HashMap<String, String>();
        if (stream.get("http_headers") instanceof JsonObject o) {
            for (var key : o.keySet()) {
                headers.put(key, VideoInfo.text(o, key, ""));
            }
        }
        var cookies = cookieHeader(VideoInfo.text(stream, "cookies", ""));
        if (!cookies.isEmpty()) {
            headers.put("Cookie", cookies);
        }
        return headers;
    }

    /** yt-dlp writes cookies as "name=value; Domain=.example.com; Path=/; name2=value2; ...". */
    static String cookieHeader(String cookies) {
        var result = new ArrayList<String>();
        for (var part : cookies.split(";\\s*")) {
            if (!part.isEmpty() && part.contains("=")
                    && !part.matches("(?i)(?:domain|path|expires|max-age|version|samesite)=.*")) {
                result.add(part);
            }
        }
        return String.join("; ", result);
    }

    /** Downloads what is still missing, merges and converts. */
    private File process() throws IOException, InterruptedException {
        try {
            return process(true);
        } catch (FetchException e) {
            if (cancelled || e.reason != FetchException.Reason.EXTRACTOR
                    || options.processing(true).equals(options.processing(false))) {
                throw e;
            }
            // For example, not every file can hold a cover picture. The video matters more.
            Log.w(TAG, "Trying again without extras", e);
            var files = mediaDir.listFiles((d, n) -> n.matches(".*\\.(?:jpg|png|webp)"));
            if (files != null) {
                for (var file : files) {
                    file.delete();
                }
            }
            return process(false);
        }
    }

    private File process(boolean withExtras) throws IOException, InterruptedException {
        var args = commonArguments();
        args.addAll(options.selection());
        args.addAll(options.processing(withExtras));
        args.addAll(List.of("--no-quiet", "--progress", "--newline",
                "--concurrent-fragments", Integer.toString(FRAGMENT_CONNECTIONS),
                "--progress-template", "download:" + PROGRESS_MARK
                        + "%(progress.downloaded_bytes)s|%(progress.total_bytes)s"
                        + "|%(progress.total_bytes_estimate)s|%(progress.speed)s",
                "--print", "after_move:" + FILE_MARK + "%(filepath)s",
                "-o", mediaDir.getPath().replace("%", "%%") + "/" + STEM + ".%(ext)s"));
        args.addAll(VideoOptions.split(options.extraArguments));
        args.add("--load-info-json");
        args.add(new File(workDir, INFO_FILE).getPath());
        var out = YtDlp.run(args, id, this::onLine);
        File result = null;
        for (var line : out.split("\\R")) {
            if (line.startsWith(FILE_MARK)) {
                result = new File(line.substring(FILE_MARK.length()));
            }
        }
        if (result == null || !result.isFile()) {
            if (cancelled) {
                return null;
            }
            throw new FetchException(FetchException.Reason.EXTRACTOR, "No file was created");
        }
        return result;
    }

    private void onLine(String line) {
        if (line.startsWith(PROGRESS_MARK)) {
            var p = line.substring(PROGRESS_MARK.length()).split("\\|");
            // yt-dlp also reports streams that were already there, without numbers
            if (p.length == 4 && number(p[0], -1) >= 0) {
                long done = (long) number(p[0], 0);
                double total = number(p[1], -1);
                boolean estimated = total < 0;
                total = estimated ? number(p[2], -1) : total;
                var spans = total > 0 ? new float[]{0, Math.min(1f, (float) (done / total))} : new float[0];
                reported = new FetchProgress(name, done, (long) total, estimated, number(p[3], 0),
                        FRAGMENT_CONNECTIONS, false, spans);
                phase = FetchProgress.Phase.TRANSFER;
            }
        } else if (line.startsWith("[") && !line.startsWith("[download]") && !line.startsWith("[info]")) {
            // One of the steps after the download, such as [Merger]
            phase = FetchProgress.Phase.FINISHING;
        }
    }

    private static double number(String text, double def) {
        try {
            return Double.parseDouble(text.trim());
        } catch (NumberFormatException e) {
            // "NA" if unknown
            return def;
        }
    }

    private File finish(File result) throws IOException {
        var stem = FileNames.sanitize(name == null || name.isEmpty() ? "video" : name);
        var target = FileNames.unique(dir, stem + extension(result));
        move(result, target);
        var side = mediaDir.listFiles();
        if (side != null) {
            var targetName = target.getName();
            int dot = targetName.lastIndexOf('.');
            for (var file : side) {
                var ext = extension(file);
                if (!ext.isEmpty() && SIDE_FILES.contains(ext.substring(1).toLowerCase(Locale.ROOT))) {
                    // "media.en.srt" becomes "Title.en.srt"
                    var rest = file.getName().substring(STEM.length());
                    move(file, FileNames.unique(dir, (dot > 0 ? targetName.substring(0, dot) : targetName) + rest));
                }
            }
        }
        delete(mediaDir);
        delete(workDir);
        return target;
    }

    private static String extension(File file) {
        int dot = file.getName().lastIndexOf('.');
        return dot < 0 ? "" : file.getName().substring(dot);
    }

    private static void move(File from, File to) throws IOException {
        if (!from.renameTo(to)) {
            throw new FetchException(FetchException.Reason.STORAGE, "Can't rename " + from);
        }
    }

    public static String read(File file) throws IOException {
        try (var in = new FileInputStream(file)) {
            var out = new java.io.ByteArrayOutputStream((int) file.length());
            var buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    public static void write(File file, String text) throws IOException {
        var parent = file.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try (var out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Override
    public FetchProgress progress() {
        var sizes = this.sizes;
        long known = 0;
        boolean allKnown = sizes.length > 0;
        for (long size : sizes) {
            known += Math.max(0, size);
            allKnown &= size >= 0;
        }
        if (phase != FetchProgress.Phase.TRANSFER) {
            boolean finishing = phase == FetchProgress.Phase.FINISHING;
            return new FetchProgress(phase, name, finishing ? known : 0, finishing && known > 0 ? known : -1,
                    false, 0, 0, false, finishing ? new float[]{0, 1} : new float[0]);
        }
        var f = fetcher;
        var p = f == null ? null : f.progress();
        if (p == null) {
            var r = reported;
            return r != null ? r : new FetchProgress(phase, name, 0, allKnown ? known : -1,
                    true, 0, 0, false, new float[0]);
        }
        // One bar for all streams, one after the other
        int index = Math.min(current, sizes.length - 1);
        long before = 0;
        for (int i = 0; i < index; i++) {
            before += Math.max(0, sizes[i]);
        }
        long total = known - Math.max(0, sizes[index]) + Math.max(0, p.total);
        boolean estimated = !allKnown && sizes.length > 1 || p.estimated;
        if (total <= 0 || p.total <= 0) {
            return new FetchProgress(name, before + p.done, -1, true, p.speed, p.connections, p.shielded,
                    new float[0]);
        }
        float scale = (float) p.total / total;
        float offset = (float) before / total;
        int first = before > 0 ? 2 : 0;
        var spans = new float[p.spans.length + first];
        if (first > 0) {
            spans[1] = offset;
        }
        for (int i = 0; i < p.spans.length; i++) {
            spans[first + i] = Math.min(1f, offset + p.spans[i] * scale);
        }
        return new FetchProgress(name, before + p.done, total, estimated, p.speed, p.connections,
                p.shielded, spans);
    }
}
