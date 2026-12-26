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

import org.proninyaroslav.libretorrent.core.fetch.HttpStack;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Fetches and unpacks yt-dlp. It comes as a zip file that Python could run directly, but Python can
 * only keep the compiled code of unpacked programs, and compiling takes many seconds on a phone.
 */
final class YtDlpPackage {
    static final String URL = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp";
    private static final Pattern VERSION = Pattern.compile("/releases/download/([0-9][0-9.]*)/");
    private static final int MAX_FILES = 10_000;
    private static final long MAX_SIZE = 100_000_000;

    static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "yt-dlp-timeout");
        thread.setDaemon(true);
        return thread;
    });

    private YtDlpPackage() {
    }

    /**
     * Downloads the current version if it isn't the installed one.
     *
     * @param timeoutMs for everything; a connection may stay open without anything arriving
     * @return the version, or null if there is nothing new
     */
    static String download(HttpStack stack, String url, String installed, File target, long timeoutMs)
            throws IOException {
        var call = new Call[1];
        var expired = new boolean[1];
        var lock = new Object();
        var timeout = TIMER.schedule(() -> {
            synchronized (lock) {
                expired[0] = true;
                if (call[0] != null) {
                    call[0].cancel();
                }
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);
        try (var response = stack.open(new Request.Builder().url(url).build(), c -> {
            synchronized (lock) {
                call[0] = c;
                if (expired[0]) {
                    c.cancel();
                }
            }
        })) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("HTTP " + response.code());
            }
            var version = versionOf(response);
            if (version == null) {
                throw new IOException("Unknown version");
            }
            if (version.compareTo(installed) <= 0) {
                return null;
            }
            unpack(response.body().byteStream(), target);
            return version;
        } catch (IOException e) {
            synchronized (lock) {
                throw expired[0] ? new IOException("Timed out", e) : e;
            }
        } finally {
            timeout.cancel(false);
        }
    }

    /** The link always leads to the current version, whose address contains the number. */
    private static String versionOf(Response response) {
        for (var r = response; r != null; r = r.priorResponse()) {
            var m = VERSION.matcher(r.request().url().encodedPath());
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    /** Leaves nothing behind if it fails. */
    static void unpack(InputStream source, File target) throws IOException {
        delete(target);
        boolean done = false;
        try (var in = new BufferedInputStream(source, 65536)) {
            // Releases begin with a line for Unix shells
            in.mark(2);
            if (in.read() == '#') {
                int c;
                do {
                    c = in.read();
                } while (c >= 0 && c != '\n');
            } else {
                in.reset();
            }
            var root = target.getCanonicalPath() + File.separator;
            var buf = new byte[65536];
            int files = 0;
            long size = 0;
            var zip = new ZipInputStream(in);
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                var file = new File(target, entry.getName());
                if (!file.getCanonicalPath().startsWith(root) || ++files > MAX_FILES) {
                    throw new IOException("Not yt-dlp");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                var parent = file.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("Can't create " + parent);
                }
                try (var out = new FileOutputStream(file)) {
                    for (int n; (n = zip.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        size += n;
                        if (size > MAX_SIZE) {
                            throw new IOException("Not yt-dlp");
                        }
                    }
                }
            }
            if (!isComplete(target)) {
                throw new IOException("Not yt-dlp");
            }
            done = true;
        } catch (IllegalArgumentException e) {
            throw new IOException(e);
        } finally {
            if (!done) {
                delete(target);
            }
        }
    }

    static void unpack(File source, File target) throws IOException {
        unpack(new FileInputStream(source), target);
    }

    static boolean isComplete(File dir) {
        return new File(dir, "__main__.py").isFile() && new File(dir, "yt_dlp/version.py").isFile();
    }

    static void delete(File file) {
        var files = file.listFiles();
        if (files != null) {
            for (var f : files) {
                delete(f);
            }
        }
        file.delete();
    }
}
