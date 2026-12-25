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

package org.proninyaroslav.libretorrent.core.fetch;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Downloads one URL. Finds out what is behind it, then hands over to
 * {@link SegmentedTransfer} or {@link HlsTransfer}.
 */
public class Fetcher implements DownloadTask {
    public static final String PART_SUFFIX = ".ztpart";
    private static final String STATE_FILE = "state";
    private static final long HEAD_SIZE = 1024 * 1024;

    /** A download strategy. */
    interface Transfer {
        /** Returns when the part file is complete. */
        void run() throws IOException, InterruptedException;

        FetchProgress progress();
    }

    final HttpStack stack;
    final FetchConfig config;
    final FetchRequest request;
    final Properties state = new Properties();
    /** Weak, so finished calls don't have to be tracked. */
    private final Set<Call> calls = Collections.newSetFromMap(new WeakHashMap<>());
    private volatile boolean cancelled;
    private volatile Transfer transfer;
    private volatile String fileName;
    private volatile Thread runner;

    public Fetcher(HttpStack stack, FetchConfig config, FetchRequest request) {
        this.stack = stack;
        this.config = config;
        this.request = request;
        this.fileName = request.fileName == null ? null : FileNames.sanitize(request.fileName);
    }

    /**
     * Downloads the file, resuming where an earlier attempt stopped.
     *
     * @return the finished file, or null if cancelled
     */
    @Override
    public File run() throws IOException {
        runner = Thread.currentThread();
        try {
            if (cancelled) {
                return null;
            }
            if (!request.dir.isDirectory() && !request.dir.mkdirs() && !request.dir.isDirectory()) {
                throw new FetchException(FetchException.Reason.STORAGE, "Can't create " + request.dir);
            }
            loadState();
            boolean resuming = !state.isEmpty();
            transfer = prepare();
            try {
                transfer.run();
            } catch (FetchException e) {
                if (!resuming || e.reason != FetchException.Reason.FILE_CHANGED) {
                    throw e;
                }
                // What is on the disk belongs to another version of the file
                discard(request);
                loadState();
                transfer = prepare();
                transfer.run();
            }
            if (cancelled) {
                return null;
            }
            return finish();
        } catch (InterruptedException | HttpStack.CancelledException e) {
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
            cancelCalls();
            Thread.interrupted();
        }
    }

    /** Stops the download and keeps what is needed to resume it. */
    @Override
    public void cancel() {
        cancelled = true;
        var thread = runner;
        if (thread != null) {
            thread.interrupt();
        }
        cancelCalls();
    }

    private void cancelCalls() {
        synchronized (calls) {
            for (var call : calls) {
                call.cancel();
            }
        }
    }

    boolean isCancelled() {
        return cancelled;
    }

    /** @return null until the server has answered */
    @Override
    public FetchProgress progress() {
        var t = transfer;
        return t == null ? null : t.progress();
    }

    String fileName() {
        return fileName;
    }

    File partFile() {
        return new File(request.dir, fileName + PART_SUFFIX);
    }

    /** Deletes everything an unfinished download left behind. */
    public static void discard(FetchRequest request) {
        var state = new Properties();
        try (var in = new FileInputStream(new File(request.workDir, STATE_FILE))) {
            state.load(in);
            var name = state.getProperty("name");
            if (name != null) {
                new File(request.dir, FileNames.sanitize(name) + PART_SUFFIX).delete();
            }
        } catch (IOException | IllegalArgumentException e) {
            // Nothing was started
        }
        deleteDir(request.workDir);
    }

    private static void deleteDir(File dir) {
        var files = dir.listFiles();
        if (files != null) {
            for (var file : files) {
                file.delete();
            }
        }
        dir.delete();
    }

    private Transfer prepare() throws IOException {
        var name = state.getProperty("name");
        if (name != null && request.identity.equals(state.getProperty("url"))) {
            fileName = FileNames.sanitize(name);
            if (partFile().isFile()) {
                if (state.containsKey("hls")) {
                    return HlsTransfer.open(this, request.url);
                }
                if (state.containsKey("missing")) {
                    return SegmentedTransfer.resume(this);
                }
            }
        }
        state.clear();
        fileName = request.fileName == null ? null : FileNames.sanitize(request.fileName);

        var response = openPatiently("bytes=0-" + (HEAD_SIZE - 1));
        try {
            if (!response.isSuccessful()) {
                throw FetchException.http(response.code());
            }
            var finalUrl = response.request().url();
            var type = response.header("Content-Type", "").toLowerCase(Locale.ROOT);
            if (type.contains("dash+xml") || finalUrl.encodedPath().endsWith(".mpd")) {
                throw new FetchException(FetchException.Reason.UNSUPPORTED_STREAM, "DASH");
            }
            if (HlsPlaylist.isPlaylist(response)) {
                if (fileName == null) {
                    var guess = FileNames.guess(request.url, null).replaceFirst("(?i)\\.m3u8?$", "");
                    fileName = guess + ".ts";
                }
                begin();
                state.setProperty("hls", "1");
                saveState();
                return HlsTransfer.open(this, request.url);
            }
            if (fileName == null) {
                fileName = FileNames.guess(finalUrl.toString(), response.header("Content-Disposition"));
            }
            begin();
            var result = SegmentedTransfer.start(this, response);
            response = null;
            return result;
        } finally {
            if (response != null) {
                response.close();
            }
        }
    }

    private void begin() throws IOException {
        if (!partFile().getParentFile().canWrite()) {
            throw new FetchException(FetchException.Reason.STORAGE, "Can't write to " + request.dir);
        }
        // Another download may be writing a file with the same name
        var base = fileName;
        for (int i = 1; !partFile().createNewFile(); i++) {
            int dot = base.lastIndexOf('.');
            fileName = dot > 0
                    ? base.substring(0, dot) + " (" + i + ")" + base.substring(dot)
                    : base + " (" + i + ")";
        }
        state.setProperty("url", request.identity);
        state.setProperty("name", fileName);
        saveState();
    }

    private File finish() throws IOException {
        var part = partFile();
        var target = FileNames.unique(request.dir, fileName);
        if (!part.renameTo(target)) {
            throw new FetchException(FetchException.Reason.STORAGE, "Can't rename " + part);
        }
        deleteDir(request.workDir);
        return target;
    }

    private void loadState() {
        state.clear();
        try (var in = new FileInputStream(new File(request.workDir, STATE_FILE))) {
            state.load(in);
        } catch (IOException | IllegalArgumentException e) {
            state.clear();
        }
    }

    synchronized void saveState() throws IOException {
        if (!request.workDir.isDirectory() && !request.workDir.mkdirs() && !request.workDir.isDirectory()) {
            throw new FetchException(FetchException.Reason.STORAGE, "Can't create " + request.workDir);
        }
        var tmp = new File(request.workDir, STATE_FILE + ".tmp");
        try (var out = new FileOutputStream(tmp)) {
            state.store(out, null);
        }
        if (!tmp.renameTo(new File(request.workDir, STATE_FILE))) {
            throw new FetchException(FetchException.Reason.STORAGE, "Can't save resume data");
        }
    }

    /** Opens the first response, riding out short network and server hiccups. */
    private Response openPatiently(String range) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                var response = open(HttpUrl.get(request.url), range);
                boolean retry = response.code() == 429 || response.code() >= 500;
                if (response.code() == 416) {
                    // An empty file has no first byte
                    response.close();
                    return open(HttpUrl.get(request.url), null);
                }
                if (!retry || attempt >= 3) {
                    return response;
                }
                response.close();
            } catch (HttpStack.CancelledException e) {
                throw e;
            } catch (IllegalArgumentException e) {
                throw new IOException(e.getMessage(), e);
            } catch (IOException e) {
                if (attempt >= 2) {
                    throw e;
                }
            }
            sleep(500L << attempt);
        }
    }

    static void sleep(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new HttpStack.CancelledException(e);
        }
    }

    /** @param range value of the Range header, or null */
    Response open(HttpUrl url, String range) throws IOException {
        return open(url, range, call -> {
        });
    }

    Response open(HttpUrl url, String range, Consumer<Call> onCall) throws IOException {
        var origin = HttpUrl.parse(request.url);
        var builder = new Request.Builder().url(url).header("User-Agent", config.userAgent);
        for (var header : request.headers.entrySet()) {
            var lower = header.getKey().toLowerCase(Locale.ROOT);
            if (HttpStack.MANAGED_HEADERS.contains(lower)) {
                continue;
            }
            if (lower.equals("authorization") && (origin == null || !origin.host().equals(url.host()))) {
                continue;
            }
            try {
                builder.header(header.getKey(), header.getValue());
            } catch (IllegalArgumentException e) {
                // Not expressible in HTTP
            }
        }
        // A compressed response couldn't be resumed or split
        builder.header("Accept-Encoding", "identity");
        if (range != null) {
            builder.header("Range", range);
        }
        return stack.open(builder.build(), call -> {
            synchronized (calls) {
                calls.add(call);
            }
            onCall.accept(call);
            if (cancelled) {
                call.cancel();
            }
        });
    }

    static long now() {
        return System.nanoTime() / 1_000_000;
    }
}
