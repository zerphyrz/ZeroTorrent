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

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Credentials;
import okhttp3.Dns;

/**
 * A CONNECT relay on the loopback interface that splits the TLS ClientHello.
 * <p>
 * It has to be a relay: Android's TLS sockets write straight to the file descriptor, so a wrapped
 * socket never sees the handshake. The relay only forwards ciphertext; TLS, including certificate
 * verification, stays end-to-end between the HTTP client and the server. Each request must carry
 * a random token, so other apps on the device can't use the port.
 */
final class ShieldRelay implements Closeable {
    static final String MODE_RECORD = "record";
    static final String MODE_SEGMENT = "segment";

    private static final int BUFFER = 64 * 1024;
    private static final int MAX_HEADER = 16 * 1024;
    private static final int MAX_RECORD = 5 + 16 * 1024 + 256;

    private final ServerSocket server;
    private final Dns dns;
    private final int connectTimeoutMs;
    private final String token;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        var t = new Thread(r, "shield-relay");
        t.setDaemon(true);
        return t;
    });

    ShieldRelay(Dns dns, int connectTimeoutMs) throws IOException {
        this.dns = dns;
        this.connectTimeoutMs = connectTimeoutMs;
        var random = new byte[24];
        new SecureRandom().nextBytes(random);
        var sb = new StringBuilder();
        for (var b : random) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        token = sb.toString();
        server = new ServerSocket(0, 256, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        pool.execute(this::acceptLoop);
    }

    InetSocketAddress address() {
        return new InetSocketAddress(server.getInetAddress(), server.getLocalPort());
    }

    String credentials(String mode) {
        return Credentials.basic(mode, token);
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                var client = server.accept();
                pool.execute(() -> serve(client));
            } catch (IOException e) {
                if (server.isClosed()) {
                    return;
                }
            }
        }
    }

    private void serve(Socket client) {
        Socket remote = null;
        try {
            client.setTcpNoDelay(true);
            client.setSoTimeout(connectTimeoutMs * 2);
            var in = new DataInputStream(client.getInputStream());
            var out = client.getOutputStream();
            var lines = readHeader(in).split("\r\n");
            var request = lines[0].split(" ");
            String auth = null;
            for (var line : lines) {
                if (line.regionMatches(true, 0, "Proxy-Authorization:", 0, 20)) {
                    auth = line.substring(20).trim();
                }
            }
            boolean record = matches(auth, credentials(MODE_RECORD));
            if (!record && !matches(auth, credentials(MODE_SEGMENT))) {
                reply(out, "407 Proxy Authentication Required");
                return;
            }
            if (request.length < 2 || !request[0].equals("CONNECT")) {
                reply(out, "405 Method Not Allowed");
                return;
            }
            int colon = request[1].lastIndexOf(':');
            var host = request[1].substring(0, colon).replace("[", "").replace("]", "");
            try {
                remote = connect(host, Integer.parseInt(request[1].substring(colon + 1)));
            } catch (IOException e) {
                reply(out, "502 Bad Gateway");
                return;
            }
            reply(out, "200 Connection Established");

            sendHello(in, remote.getOutputStream(), record);

            client.setSoTimeout(0);
            var upstream = remote;
            pool.execute(() -> pump(client, in, upstream));
            pump(upstream, upstream.getInputStream(), client);
        } catch (IOException | RuntimeException e) {
            // The HTTP client sees a closed connection and retries
        } finally {
            closeQuietly(client);
            closeQuietly(remote);
        }
    }

    private Socket connect(String host, int port) throws IOException {
        IOException error = null;
        for (var address : dns.lookup(host)) {
            var socket = new Socket();
            try {
                socket.setTcpNoDelay(true);
                socket.connect(new InetSocketAddress(address, port), connectTimeoutMs);
                return socket;
            } catch (IOException e) {
                closeQuietly(socket);
                error = e;
            }
        }
        throw error == null ? new IOException("No address for " + host) : error;
    }

    private static void sendHello(DataInputStream in, OutputStream out, boolean splitRecord) throws IOException {
        var rec = new byte[MAX_RECORD];
        in.readFully(rec, 0, 5);
        int len = 5 + ((rec[3] & 0xff) << 8 | (rec[4] & 0xff));
        if (rec[0] != 0x16 || len > MAX_RECORD) {
            out.write(rec, 0, 5);
            return;
        }
        in.readFully(rec, 5, len - 5);
        var parts = ClientHello.split(rec, len, splitRecord);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                try {
                    // Keeps the kernel from coalescing the pieces into a single segment
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            out.write(parts[i]);
            out.flush();
        }
    }

    private static void pump(Socket from, InputStream in, Socket to) {
        var buf = new byte[BUFFER];
        try {
            var out = to.getOutputStream();
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        } catch (IOException e) {
            // Either side hung up
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    private static String readHeader(InputStream in) throws IOException {
        var header = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException();
            }
            if (header.size() > MAX_HEADER) {
                throw new IOException("Header is too large");
            }
            header.write(b);
            state = b == (state % 2 == 0 ? '\r' : '\n') ? state + 1 : (b == '\r' ? 1 : 0);
        }
        return new String(header.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static boolean matches(String actual, String expected) {
        return actual != null && MessageDigest.isEqual(
                actual.getBytes(StandardCharsets.ISO_8859_1),
                expected.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void reply(OutputStream out, String status) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\n"
                + (status.startsWith("200") ? "" : "Content-Length: 0\r\nConnection: close\r\n")
                + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private static void closeQuietly(Socket socket) {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        pool.shutdownNow();
    }
}
