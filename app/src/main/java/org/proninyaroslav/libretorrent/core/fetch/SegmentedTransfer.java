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
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Response;

/** Downloads a single file over many connections at once. */
final class SegmentedTransfer implements Fetcher.Transfer {
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    private static final int BUFFER = 128 * 1024;
    private static final long FLUSH_MS = 250;
    private static final long TICK_MS = 250;
    private static final long SAVE_MS = 3_000;
    private static final long LANE_WARMUP_MS = 5_000;
    private static final int MAX_FATAL_REPLIES = 6;

    /** A connection slot. */
    private static final class Lane {
        final int index;
        final SpeedMeter meter = new SpeedMeter();
        volatile Call call;
        volatile boolean active;
        volatile long since;
        volatile double peak;
        volatile double speed;

        Lane(int index) {
            this.index = index;
        }
    }

    private final Fetcher fetcher;
    private final RangeBoard board;
    /** Null if the server can't send parts of the file; then there is just one connection. */
    private final Governor governor;
    private final HttpUrl origin;
    private volatile HttpUrl url;
    private Response head;
    private final SpeedMeter meter = new SpeedMeter();
    private final List<Lane> lanes = new ArrayList<>();
    private final Object signal = new Object();
    private FileChannel channel;
    private volatile IOException fatal;
    private volatile boolean done;
    private volatile long lastProgress;
    private volatile long holdUntil;
    private int fatalReplies;
    private volatile boolean verified;
    private volatile long streamed;

    private SegmentedTransfer(Fetcher fetcher, HttpUrl url, RangeBoard board, Response head, boolean ranges) {
        this.fetcher = fetcher;
        this.origin = HttpUrl.get(fetcher.request.url);
        this.url = url;
        this.board = board;
        this.head = head;
        this.verified = head != null;
        this.governor = ranges ? new Governor(fetcher.config.maxConnections, Fetcher.now()) : null;
    }

    /** Takes over the response to the first request, so that no round trip is wasted. */
    static SegmentedTransfer start(Fetcher fetcher, Response head) throws IOException {
        var url = head.request().url();
        long total = head.body().contentLength();
        boolean ranges = false;
        if (head.code() == 206) {
            var m = CONTENT_RANGE.matcher(head.header("Content-Range", ""));
            if (m.matches() && m.group(1).equals("0")) {
                total = Long.parseLong(m.group(3));
                ranges = true;
            } else {
                // Partial content of an unknown whole: ask for all of it
                head.close();
                head = fetcher.open(url, null);
                if (head.code() != 200) {
                    head.close();
                    throw FetchException.http(head.code());
                }
                total = head.body().contentLength();
            }
        }
        if (ranges) {
            fetcher.state.setProperty("total", Long.toString(total));
            fetcher.state.setProperty("modified", head.header("Last-Modified", ""));
        }
        return new SegmentedTransfer(fetcher, url, new RangeBoard(total, null), head, ranges);
    }

    static SegmentedTransfer resume(Fetcher fetcher) throws IOException {
        try {
            long total = Long.parseLong(fetcher.state.getProperty("total"));
            var text = fetcher.state.getProperty("missing");
            var missing = text.isEmpty() ? new long[0]
                    : Arrays.stream(text.split(",")).mapToLong(Long::parseLong).toArray();
            var url = HttpUrl.get(fetcher.request.url);
            return new SegmentedTransfer(fetcher, url, new RangeBoard(total, missing), null, true);
        } catch (RuntimeException e) {
            throw new IOException("Damaged resume data", e);
        }
    }

    @Override
    public void run() throws IOException, InterruptedException {
        lastProgress = Fetcher.now();
        try (var file = new RandomAccessFile(fetcher.partFile(), "rw")) {
            channel = file.getChannel();
            if (board.total > 0) {
                long usable = fetcher.request.dir.getUsableSpace();
                if (usable > 0 && usable < missingBytes()) {
                    throw new FetchException(FetchException.Reason.STORAGE, "Not enough free space");
                }
                file.setLength(board.total);
            }
            if (governor == null) {
                runSingle();
            } else {
                runParallel();
            }
            channel.force(false);
        } catch (IOException e) {
            throw isNoSpace(e)
                    ? new FetchException(FetchException.Reason.STORAGE, "Not enough free space", 0, e)
                    : e;
        } finally {
            if (head != null) {
                head.close();
            }
        }
    }

    private static boolean isNoSpace(IOException e) {
        return e.getMessage() != null && e.getMessage().contains("ENOSPC");
    }

    private void runSingle() throws IOException {
        long total = board.total;
        var lane = newLane();
        lane.active = true;
        var buf = new byte[BUFFER];
        long pos = 0;
        try (var body = head.body()) {
            var in = body.byteStream();
            int n;
            while ((n = in.read(buf)) >= 0) {
                write(buf, n, pos);
                pos += n;
                streamed = pos;
                meter.add(Fetcher.now(), n);
            }
        }
        if (total > 0 && pos != total) {
            throw new EOFException("The connection was closed early");
        }
        channel.truncate(pos);
    }

    private void runParallel() throws IOException, InterruptedException {
        var threads = new ArrayList<Thread>();
        long lastSave = Fetcher.now();
        try {
            while (!board.isComplete() && fatal == null) {
                int target = governor.target();
                while (lanes.size() < target) {
                    var lane = newLane();
                    var thread = new Thread(() -> runLane(lane), "fetch-" + lane.index);
                    thread.setDaemon(true);
                    threads.add(thread);
                    thread.start();
                }
                synchronized (signal) {
                    if (!board.isComplete() && fatal == null) {
                        signal.wait(TICK_MS);
                    }
                }
                long now = Fetcher.now();
                governor.onTick(now, meter.speed(now));
                refreshSlowLanes(now);
                if (now - lastProgress > fetcher.config.giveUpMs) {
                    throw new FetchException(FetchException.Reason.NO_PROGRESS, "No data received");
                }
                if (now - lastSave >= SAVE_MS) {
                    lastSave = now;
                    save();
                }
            }
            if (fatal != null) {
                throw fatal;
            }
        } finally {
            synchronized (signal) {
                done = true;
                signal.notifyAll();
            }
            for (var lane : lanes) {
                cancel(lane);
            }
            // Lanes must not be interrupted: that would close the channel they share
            boolean interrupted = Thread.interrupted();
            for (var thread : threads) {
                // The channel must not be closed under a writer
                boolean joined = false;
                while (!joined) {
                    try {
                        thread.join();
                        joined = true;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            }
            save();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private Lane newLane() {
        synchronized (lanes) {
            var lane = new Lane(lanes.size());
            lanes.add(lane);
            return lane;
        }
    }

    private void save() throws IOException {
        var missing = board.missing();
        // Everything that isn't listed as missing has to be on the disk first.
        // An interrupted thread can't do that: it would close the channel.
        if (channel.isOpen() && !Thread.currentThread().isInterrupted()) {
            channel.force(false);
        }
        var sb = new StringBuilder();
        for (var n : missing) {
            sb.append(sb.length() == 0 ? "" : ",").append(n);
        }
        fetcher.state.setProperty("missing", sb.toString());
        fetcher.saveState();
    }

    /**
     * Reconnects lanes that fell far behind the others or behind their own peak. Limits that
     * apply to a connection after its first megabytes start from zero on a new one.
     */
    private void refreshSlowLanes(long now) {
        var speeds = new ArrayList<Double>();
        for (var lane : lanes) {
            lane.speed = lane.active ? lane.meter.speed(now) : 0;
            lane.peak = Math.max(lane.peak * 0.995, lane.speed);
            if (lane.active && now - lane.since > LANE_WARMUP_MS) {
                speeds.add(lane.speed);
            }
        }
        if (speeds.size() < 4) {
            return;
        }
        speeds.sort(Double::compare);
        double median = speeds.get(speeds.size() / 2);
        int budget = Math.max(1, speeds.size() / 8);
        for (var lane : lanes) {
            if (budget == 0) {
                break;
            }
            if (lane.active && now - lane.since > LANE_WARMUP_MS
                    && (lane.speed < median * 0.25 || lane.speed < lane.peak * 0.15)) {
                budget--;
                lane.since = now;
                lane.peak = 0;
                cancel(lane);
            }
        }
    }

    private static void cancel(Lane lane) {
        var call = lane.call;
        if (call != null) {
            call.cancel();
        }
    }

    private void runLane(Lane lane) {
        var buf = new byte[BUFFER];
        int failures = 0;
        try {
            while (!done && !fetcher.isCancelled()) {
                long now = Fetcher.now();
                if (lane.index >= governor.target() || now < holdUntil && lane.index > 0) {
                    pause(TICK_MS);
                    continue;
                }
                RangeBoard.Lease lease;
                Response opened = null;
                synchronized (this) {
                    if (head != null) {
                        long length = head.body().contentLength();
                        lease = board.acquireHead(length > 0 ? length : board.total);
                        opened = head;
                        head = null;
                    } else {
                        lease = board.acquire(lane.meter.speed(now));
                    }
                }
                if (lease == null) {
                    if (board.isComplete()) {
                        return;
                    }
                    pause(TICK_MS);
                    continue;
                }
                lease.onLost = () -> cancel(lane);
                long before = lease.pos;
                try {
                    lane.since = now;
                    lane.active = true;
                    download(lane, lease, opened, buf);
                    failures = 0;
                } catch (FetchException e) {
                    onRefused(e);
                    failures++;
                } catch (IOException e) {
                    if (e instanceof StorageFailure) {
                        fail((IOException) e.getCause());
                        return;
                    }
                    failures = lease.pos > before ? 0 : failures + 1;
                } finally {
                    lane.active = false;
                    lane.call = null;
                    board.release(lease);
                }
                if (board.isComplete()) {
                    synchronized (signal) {
                        signal.notifyAll();
                    }
                    return;
                }
                if (failures > 0) {
                    pause(Math.min(5_000, 100L << Math.min(failures, 6)));
                }
            }
        } catch (InterruptedException e) {
            // Stopped
        } catch (RuntimeException e) {
            fail(new IOException(e));
        }
    }

    private void pause(long ms) throws InterruptedException {
        synchronized (signal) {
            if (!done) {
                signal.wait(ms);
            }
        }
    }

    private void fail(IOException e) {
        fatal = e;
        synchronized (signal) {
            signal.notifyAll();
        }
    }

    /** The server answered, but not with the data. */
    private void onRefused(FetchException e) {
        if (e.reason != FetchException.Reason.HTTP_STATUS) {
            fail(e);
            return;
        }
        int working = 0;
        synchronized (lanes) {
            for (var lane : lanes) {
                if (lane.active && lane.speed > 0) {
                    working++;
                }
            }
        }
        long now = Fetcher.now();
        if (working > 0) {
            // Others are being served, so this is about the number of connections
            governor.onPushback(now, working);
            return;
        }
        if (!url.equals(origin)) {
            // Links that a redirect leads to may expire. Ask for a new one.
            url = origin;
            return;
        }
        if (e.httpStatus == 429 || e.httpStatus >= 500) {
            governor.onPushback(now, 1);
            holdUntil = now + 2_000;
            return;
        }
        synchronized (this) {
            if (++fatalReplies >= MAX_FATAL_REPLIES) {
                fail(e);
            }
        }
    }

    private static final class StorageFailure extends IOException {
        StorageFailure(IOException cause) {
            super(cause);
        }
    }

    private void write(byte[] buf, int len, long at) throws IOException {
        var data = ByteBuffer.wrap(buf, 0, len);
        while (data.hasRemaining()) {
            at += channel.write(data, at);
        }
    }

    private void download(Lane lane, RangeBoard.Lease lease, Response opened, byte[] buf) throws IOException {
        long pos = lease.pos;
        var response = opened;
        if (response == null) {
            long end = pos + board.left(lease);
            var target = url;
            response = fetcher.open(target, "bytes=" + pos + "-" + (end - 1), call -> {
                lane.call = call;
                if (done) {
                    call.cancel();
                }
            });
            try {
                verify(response, pos);
            } catch (IOException e) {
                response.close();
                throw e;
            }
            var actual = response.request().url();
            if (!actual.equals(target)) {
                url = actual;
            }
        }
        int filled = 0;
        long received = 0;
        long lastFlush = Fetcher.now();
        try (var body = response.body()) {
            var in = body.byteStream();
            while (true) {
                long left = board.left(lease) - filled;
                if (left <= 0) {
                    filled = flush(lane, lease, buf, filled);
                    break;
                }
                int n = -1;
                IOException error = null;
                try {
                    n = in.read(buf, filled, (int) Math.min(buf.length - filled, left));
                } catch (IOException e) {
                    error = e;
                }
                if (n > 0) {
                    filled += n;
                    received += n;
                }
                long now = Fetcher.now();
                if (n < 0 || filled == buf.length || now - lastFlush >= FLUSH_MS || n == left) {
                    lastFlush = now;
                    filled = flush(lane, lease, buf, filled);
                }
                if (error != null) {
                    throw error;
                }
                if (n < 0) {
                    if (board.left(lease) > 0) {
                        throw new EOFException("The connection was closed early");
                    }
                    break;
                }
            }
            if (received < body.contentLength()) {
                // Another lane took over the rest. Drop the connection instead of draining it.
                cancel(lane);
            }
        }
    }

    private int flush(Lane lane, RangeBoard.Lease lease, byte[] buf, int filled) throws IOException {
        if (filled > 0) {
            try {
                write(buf, filled, lease.pos);
            } catch (IOException e) {
                throw done || fetcher.isCancelled() ? e : new StorageFailure(e);
            }
            board.advance(lease, filled);
            long now = Fetcher.now();
            lane.meter.add(now, filled);
            meter.add(now, filled);
            lastProgress = now;
            synchronized (this) {
                fatalReplies = 0;
            }
        }
        return 0;
    }

    private void verify(Response response, long pos) throws IOException {
        if (response.code() == 200 && pos == 0) {
            if (response.body().contentLength() != board.total) {
                throw changed();
            }
            return;
        }
        if (response.code() != 206) {
            throw response.code() == 200 || response.code() == 416 ? changed() : FetchException.http(response.code());
        }
        var m = CONTENT_RANGE.matcher(response.header("Content-Range", ""));
        if (!m.matches() || Long.parseLong(m.group(1)) != pos || Long.parseLong(m.group(3)) != board.total) {
            throw changed();
        }
        if (verified) {
            // Servers of one CDN may disagree on the date, so it only matters when resuming
            return;
        }
        var expected = fetcher.state.getProperty("modified", "");
        var actual = response.header("Last-Modified", "");
        if (!expected.isEmpty() && !actual.isEmpty() && !expected.equals(actual)) {
            throw changed();
        }
        verified = true;
    }

    private static FetchException changed() {
        return new FetchException(FetchException.Reason.FILE_CHANGED, "The file on the server has changed");
    }

    private long missingBytes() {
        long sum = 0;
        var missing = board.missing();
        for (int i = 0; i < missing.length; i += 2) {
            sum += missing[i + 1] - missing[i];
        }
        return sum;
    }

    @Override
    public FetchProgress progress() {
        int active = 0;
        synchronized (lanes) {
            for (var lane : lanes) {
                active += lane.active ? 1 : 0;
            }
        }
        double speed = meter.speed(Fetcher.now());
        boolean shielded = fetcher.stack.isShielded(url.host());
        long total = board.total > 0 ? board.total : -1;
        if (governor == null) {
            var spans = total > 0 ? new float[]{0, (float) streamed / total} : new float[0];
            return new FetchProgress(fetcher.fileName(), streamed, total, false, speed, active, shielded, spans);
        }
        var missing = board.missing();
        var spans = new float[missing.length + 2];
        long from = 0;
        long downloaded = 0;
        for (int i = 0; i <= missing.length; i += 2) {
            long to = i < missing.length ? missing[i] : board.total;
            spans[i] = (float) from / board.total;
            spans[i + 1] = (float) to / board.total;
            downloaded += to - from;
            from = i < missing.length ? missing[i + 1] : 0;
        }
        return new FetchProgress(fetcher.fileName(), downloaded, total, false, speed, active, shielded, spans);
    }
}
