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


import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** A tiny HTTP/1.1 server that limits the speed of each connection, as ISPs and file hosts do. */
final class ThrottledServer implements Closeable {
    static final class Resource {
        final byte[] data;
        String extraHeaders = "";
        boolean ranges = true;
        boolean chunkedLength = true;

        Resource(byte[] data) {
            this.data = data;
        }
    }

    final Map<String, Resource> resources = new ConcurrentHashMap<>();
    final AtomicInteger open = new AtomicInteger();
    final AtomicInteger peak = new AtomicInteger();
    final AtomicInteger requests = new AtomicInteger();
    final AtomicInteger rejected = new AtomicInteger();
    /** Bytes per second for each connection; 0 for no limit. */
    volatile int perConnection;
    /** After this many bytes a connection drops to a tenth of its speed; 0 to disable. */
    volatile int burst;
    volatile int maxConnections = Integer.MAX_VALUE;
    volatile int latencyMs;
    /** Every n-th request is cut off in the middle; 0 to disable. */
    volatile int breakEvery;
    /** Gets the request head, may return a full raw response instead of serving a resource. */
    volatile Function<String, String> hook = head -> null;

    private final ServerSocket server = new ServerSocket(0, 512, InetAddress.getByName("127.0.0.1"));

    ThrottledServer() throws IOException {
        start(this::acceptLoop);
    }

    private static void start(Runnable r) {
        var t = new Thread(r);
        t.setDaemon(true);
        t.start();
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getLocalPort() + path;
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                var socket = server.accept();
                start(() -> serve(socket));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        int now = open.incrementAndGet();
        peak.accumulateAndGet(now, Math::max);
        try (socket) {
            socket.setTcpNoDelay(true);
            // A small buffer keeps the pacing honest
            socket.setSendBufferSize(32 * 1024);
            var in = new BufferedInputStream(socket.getInputStream());
            long[] sent = {0};
            while (true) {
                var head = new StringBuilder();
                int b;
                while ((b = in.read()) >= 0) {
                    head.append((char) b);
                    if (head.length() >= 4 && head.substring(head.length() - 4).equals("\r\n\r\n")) {
                        break;
                    }
                }
                if (b < 0) {
                    return;
                }
                if (latencyMs > 0) {
                    Thread.sleep(latencyMs);
                }
                if (!respond(socket, head.toString(), requests.incrementAndGet(), now, sent)) {
                    return;
                }
            }
        } catch (IOException | InterruptedException e) {
            // Client went away
        } finally {
            open.decrementAndGet();
        }
    }

    private boolean respond(Socket socket, String head, int number, int connection, long[] sent)
            throws IOException, InterruptedException {
        var out = socket.getOutputStream();
        var custom = hook.apply(head);
        if (custom != null) {
            out.write(custom.getBytes(StandardCharsets.ISO_8859_1));
            return true;
        }
        if (connection > maxConnections) {
            rejected.incrementAndGet();
            out.write("HTTP/1.1 503 Busy\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
            return false;
        }
        var resource = resources.get(head.split(" ")[1]);
        if (resource == null) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes());
            return true;
        }
        int size = resource.data.length;
        int from = 0;
        int to = size;
        var m = java.util.regex.Pattern.compile("(?i)range: bytes=(\\d+)-(\\d*)").matcher(head);
        boolean partial = resource.ranges && m.find();
        if (partial) {
            from = Integer.parseInt(m.group(1));
            if (!m.group(2).isEmpty()) {
                to = Math.min(size, Integer.parseInt(m.group(2)) + 1);
            }
            if (from >= size) {
                out.write(("HTTP/1.1 416 Bad Range\r\nContent-Length: 0\r\nContent-Range: bytes */" + size + "\r\n\r\n").getBytes());
                return true;
            }
        }
        out.write(((partial ? "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + from + "-" + (to - 1) + "/" + size + "\r\n"
                : "HTTP/1.1 200 OK\r\n")
                + (resource.chunkedLength ? "Content-Length: " + (to - from) + "\r\n" : "Connection: close\r\n")
                + resource.extraHeaders + "\r\n").getBytes());
        boolean cut = breakEvery > 0 && number % breakEvery == 0;
        if (cut) {
            to = from + (to - from) / 2;
        }
        while (from < to) {
            int n = Math.min(to - from, 16 * 1024);
            int limit = perConnection;
            if (limit > 0 && burst > 0 && sent[0] > burst) {
                limit /= 10;
            }
            if (limit > 0) {
                n = Math.min(n, Math.max(1024, limit / 50));
                Thread.sleep(n * 1000L / limit);
            }
            out.write(resource.data, from, n);
            from += n;
            sent[0] += n;
        }
        return !cut && resource.chunkedLength;
    }

    @Override
    public void close() throws IOException {
        try {
            server.close();
        } catch (SocketException ignored) {
        }
    }
}
