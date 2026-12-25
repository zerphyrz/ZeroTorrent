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

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.HttpUrl;

/**
 * Downloads the parts of an HLS stream in parallel and joins them. Parts are appended as soon
 * as all earlier ones are there, so only a small window of them is ever stored separately.
 */
final class HlsTransfer implements Fetcher.Transfer {
    private static final int BUFFER = 64 * 1024;
    private static final int MAX_ATTEMPTS = 8;
    private static final long TICK_MS = 250;
    private static final long LATE_MS = 5_000;
    private static final int MAX_PLAYLIST = 32 * 1024 * 1024;

    private static final byte MISSING = 0, TAKEN = 1, STORED = 2;

    private final Fetcher fetcher;
    private final List<HlsPlaylist.Part> parts;
    private final Governor governor;
    private final byte[] status;
    private final long[] takenAt;
    private final Map<HttpUrl, byte[]> keys = new ConcurrentHashMap<>();
    private final SpeedMeter meter = new SpeedMeter();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger storedCount = new AtomicInteger();
    private volatile int joined;
    private volatile long joinedBytes;
    private volatile long receivedBytes;
    private volatile long lastProgress;
    private volatile IOException fatal;
    private volatile boolean done;

    private HlsTransfer(Fetcher fetcher, List<HlsPlaylist.Part> parts) {
        this.fetcher = fetcher;
        this.parts = parts;
        this.status = new byte[parts.size()];
        this.takenAt = new long[parts.size()];
        this.governor = new Governor(fetcher.config.maxConnections, Fetcher.now());
    }

    static HlsTransfer open(Fetcher fetcher, String address) throws IOException {
        var url = HttpUrl.get(address);
        for (int depth = 0; depth < 4; depth++) {
            String text;
            HttpUrl base;
            try (var response = fetcher.open(url, null)) {
                if (!response.isSuccessful()) {
                    throw FetchException.http(response.code());
                }
                base = response.request().url();
                text = response.peekBody(MAX_PLAYLIST).string();
            }
            var playlist = HlsPlaylist.parse(text, base);
            if (playlist.variant == null) {
                var transfer = new HlsTransfer(fetcher, playlist.parts);
                transfer.restore();
                return transfer;
            }
            url = playlist.variant;
        }
        throw new FetchException(FetchException.Reason.BAD_PLAYLIST, "Nested playlists");
    }

    private void restore() {
        try {
            if (Integer.parseInt(fetcher.state.getProperty("count", "-1")) == parts.size()) {
                joined = Integer.parseInt(fetcher.state.getProperty("joined", "0"));
                joinedBytes = Long.parseLong(fetcher.state.getProperty("joinedBytes", "0"));
            }
        } catch (NumberFormatException e) {
            joined = 0;
            joinedBytes = 0;
        }
        for (int i = joined; i < parts.size(); i++) {
            var file = file(i);
            // Links in the playlist may change between attempts, the content doesn't
            if (joined > 0 && file.isFile()) {
                status[i] = STORED;
                storedCount.incrementAndGet();
                receivedBytes += file.length();
            } else {
                file.delete();
            }
        }
        receivedBytes += joinedBytes;
    }

    private File file(int index) {
        return new File(fetcher.request.workDir, "part" + index);
    }

    @Override
    public void run() throws IOException, InterruptedException {
        lastProgress = Fetcher.now();
        var threads = new ArrayList<Thread>();
        try (var out = new RandomAccessFile(fetcher.partFile(), "rw")) {
            if (out.length() < joinedBytes) {
                throw new FetchException(FetchException.Reason.STORAGE, "The partial file was modified");
            }
            out.setLength(joinedBytes);
            out.seek(joinedBytes);
            while (joined < parts.size()) {
                if (fatal != null) {
                    throw fatal;
                }
                while (threads.size() < Math.min(governor.target(), parts.size())) {
                    int index = threads.size();
                    var thread = new Thread(() -> runLane(index), "fetch-hls-" + index);
                    thread.setDaemon(true);
                    threads.add(thread);
                    thread.start();
                }
                if (!joinReady(out)) {
                    synchronized (status) {
                        if (status[joined] != STORED) {
                            status.wait(TICK_MS);
                        }
                    }
                }
                long now = Fetcher.now();
                governor.onTick(now, meter.speed(now));
                if (now - lastProgress > fetcher.config.giveUpMs) {
                    throw new FetchException(FetchException.Reason.NO_PROGRESS, "No data received");
                }
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
            }
        } finally {
            done = true;
            synchronized (status) {
                status.notifyAll();
            }
            for (var thread : threads) {
                thread.interrupt();
            }
        }
    }

    private boolean joinReady(RandomAccessFile out) throws IOException {
        int from = joined;
        var consumed = new ArrayList<File>();
        var buf = new byte[BUFFER];
        while (joined < parts.size() && consumed.size() < 16) {
            synchronized (status) {
                if (status[joined] != STORED) {
                    break;
                }
            }
            var file = file(joined);
            try (var in = new FileInputStream(file)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            consumed.add(file);
            joined++;
            storedCount.decrementAndGet();
        }
        if (joined == from) {
            return false;
        }
        joinedBytes = out.getFilePointer();
        fetcher.state.setProperty("count", Integer.toString(parts.size()));
        fetcher.state.setProperty("joined", Integer.toString(joined));
        fetcher.state.setProperty("joinedBytes", Long.toString(joinedBytes));
        fetcher.saveState();
        // Only now can they be spared
        for (var file : consumed) {
            file.delete();
        }
        synchronized (status) {
            status.notifyAll();
        }
        return true;
    }

    /** @return index of the next part to download, or -1 when all are taken */
    private int take(int lane) throws InterruptedException {
        synchronized (status) {
            while (!done) {
                boolean missing = false;
                if (lane < governor.target()) {
                    int window = Math.max(32, governor.target() * 3);
                    for (int i = joined; i < status.length; i++) {
                        if (status[i] == MISSING) {
                            missing = true;
                            if (i < joined + window) {
                                status[i] = TAKEN;
                                takenAt[i] = Fetcher.now();
                                return i;
                            }
                            break;
                        }
                    }
                    if (!missing && !contains(TAKEN)) {
                        return -1;
                    }
                    int late = findLate();
                    if (late >= 0) {
                        takenAt[late] = Fetcher.now();
                        return late;
                    }
                }
                status.wait(TICK_MS);
            }
        }
        return -1;
    }

    /** @return a part that takes suspiciously long and is worth requesting once more */
    private int findLate() {
        long now = Fetcher.now();
        for (int i = joined; i < Math.min(status.length, joined + 8); i++) {
            if (status[i] == TAKEN && now - takenAt[i] > LATE_MS) {
                return i;
            }
        }
        return -1;
    }

    private boolean contains(byte value) {
        for (int i = joined; i < status.length; i++) {
            if (status[i] == value) {
                return true;
            }
        }
        return false;
    }

    private void runLane(int lane) {
        var buf = new byte[BUFFER];
        try {
            int index;
            while ((index = take(lane)) >= 0) {
                boolean stored = false;
                active.incrementAndGet();
                try {
                    fetchWithRetries(index, buf);
                    stored = true;
                } catch (HttpStack.CancelledException e) {
                    return;
                } catch (IOException e) {
                    if (!done) {
                        fatal = e;
                    }
                    return;
                } finally {
                    active.decrementAndGet();
                    synchronized (status) {
                        if (!stored && status[index] == TAKEN) {
                            status[index] = MISSING;
                        }
                        status.notifyAll();
                    }
                }
            }
        } catch (InterruptedException e) {
            // Stopped
        } catch (RuntimeException e) {
            fatal = new IOException(e);
        }
    }

    private void fetchWithRetries(int index, byte[] buf) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                fetch(index, buf);
                return;
            } catch (HttpStack.CancelledException e) {
                throw e;
            } catch (IOException e) {
                if (done || fetcher.isCancelled()) {
                    throw new HttpStack.CancelledException(e);
                }
                if (e instanceof FetchException f && f.reason != FetchException.Reason.HTTP_STATUS) {
                    throw e;
                }
                if (e instanceof FetchException f) {
                    if (f.httpStatus == 429 || f.httpStatus == 503 || f.httpStatus == 403 && active.get() > 1) {
                        governor.onPushback(Fetcher.now(), Math.max(1, active.get() * 3 / 4));
                    } else if (f.httpStatus == 404 && attempt >= 3) {
                        throw e;
                    }
                }
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
            }
            Fetcher.sleep(Math.min(5_000, 150L << attempt));
        }
    }

    private void fetch(int index, byte[] buf) throws IOException {
        var part = parts.get(index);
        var cipher = part.key == null ? null : cipher(part);
        var tmp = new File(fetcher.request.workDir, "part" + index + "." + Thread.currentThread().getId() + ".tmp");
        long received = 0;
        var response = fetcher.open(part.url, part.range);
        try (response; var out = new FileOutputStream(tmp)) {
            if (part.range == null ? !response.isSuccessful() : response.code() != 206) {
                throw response.isSuccessful()
                        ? new FetchException(FetchException.Reason.BAD_PLAYLIST, "Unexpected reply")
                        : FetchException.http(response.code());
            }
            var in = response.body().byteStream();
            int n;
            while ((n = in.read(buf)) >= 0) {
                received += n;
                add(n);
                if (cipher == null) {
                    out.write(buf, 0, n);
                } else {
                    var plain = cipher.update(buf, 0, n);
                    if (plain != null) {
                        out.write(plain);
                    }
                }
            }
            long expected = response.body().contentLength();
            if (expected >= 0 && received != expected) {
                throw new EOFException("The connection was closed early");
            }
            if (cipher != null) {
                out.write(cipher.doFinal());
            }
        } catch (GeneralSecurityException e) {
            receivedBytes(-received);
            tmp.delete();
            throw new IOException("Can't decrypt a part", e);
        } catch (IOException e) {
            receivedBytes(-received);
            tmp.delete();
            throw e;
        }
        synchronized (status) {
            if (status[index] == STORED) {
                // Lost the race for this part
                receivedBytes(-received);
                tmp.delete();
            } else if (tmp.renameTo(file(index))) {
                status[index] = STORED;
                storedCount.incrementAndGet();
                status.notifyAll();
            } else {
                throw new FetchException(FetchException.Reason.STORAGE, "Can't store a part");
            }
        }
    }

    private void add(int n) {
        long now = Fetcher.now();
        lastProgress = now;
        meter.add(now, n);
        receivedBytes(n);
    }

    private synchronized void receivedBytes(long n) {
        receivedBytes += n;
    }

    private Cipher cipher(HlsPlaylist.Part part) throws IOException {
        var key = keys.get(part.key.url);
        if (key == null) {
            try (var response = fetcher.open(part.key.url, null)) {
                if (!response.isSuccessful()) {
                    throw FetchException.http(response.code());
                }
                key = response.peekBody(17).bytes();
            }
            if (key.length != 16) {
                throw new FetchException(FetchException.Reason.PROTECTED_STREAM, "Unusable key");
            }
            keys.put(part.key.url, key);
        }
        var iv = part.key.iv;
        if (iv == null) {
            iv = new byte[16];
            for (int i = 0; i < 8; i++) {
                iv[15 - i] = (byte) (part.sequence >>> (8 * i));
            }
        }
        try {
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher;
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    @Override
    public FetchProgress progress() {
        int count = parts.size();
        int finished = joined + storedCount.get();
        long received = receivedBytes;
        long total = finished == 0 ? -1 : Math.max(received, received / finished * count);
        var spans = new ArrayList<Float>();
        synchronized (status) {
            int start = -1;
            for (int i = 0; i <= count; i++) {
                boolean have = i < count && (i < joined || status[i] == STORED);
                if (have && start < 0) {
                    start = i;
                } else if (!have && start >= 0) {
                    spans.add((float) start / count);
                    spans.add((float) i / count);
                    start = -1;
                }
            }
        }
        var flat = new float[spans.size()];
        for (int i = 0; i < flat.length; i++) {
            flat[i] = spans.get(i);
        }
        return new FetchProgress(fetcher.fileName(), received, total, true,
                meter.speed(Fetcher.now()), active.get(),
                fetcher.stack.isShielded(parts.get(0).url.host()), flat);
    }
}
