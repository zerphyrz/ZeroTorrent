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


import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import okio.Buffer;

/** Runs a TLS server behind a middlebox that resets connections whose first packet names it. */
public class ShieldTest {
    private static final String HOST = "blocked.example.com";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final AtomicInteger blocked = new AtomicInteger();

    private static void pump(InputStream in, Socket to) {
        try {
            var buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                to.getOutputStream().write(buf, 0, n);
            }
        } catch (Exception ignored) {
        } finally {
            try {
                to.close();
            } catch (Exception ignored) {
            }
        }
    }

    private ServerSocket middlebox(int upstreamPort) throws Exception {
        var server = new ServerSocket(0, 100, InetAddress.getByName("127.0.0.1"));
        var acceptor = new Thread(() -> {
            while (true) {
                try {
                    var client = server.accept();
                    new Thread(() -> {
                        try {
                            var first = new byte[16384];
                            int n = client.getInputStream().read(first);
                            if (n <= 0 || new String(first, 0, n, StandardCharsets.ISO_8859_1).contains(HOST)) {
                                blocked.incrementAndGet();
                                client.setSoLinger(true, 0);
                                client.close();
                                return;
                            }
                            var upstream = new Socket();
                            upstream.connect(new InetSocketAddress("127.0.0.1", upstreamPort));
                            upstream.getOutputStream().write(first, 0, n);
                            new Thread(() -> pump2(upstream, client)).start();
                            pump(client.getInputStream(), upstream);
                        } catch (Exception ignored) {
                        }
                    }).start();
                } catch (Exception e) {
                    return;
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
        return server;
    }

    private static void pump2(Socket from, Socket to) {
        try {
            pump(from.getInputStream(), to);
        } catch (Exception ignored) {
        }
    }

    @Test
    public void autoModeGetsPastServerNameFiltering() throws Exception {
        var data = new byte[5_000_000];
        new Random(1).nextBytes(data);
        var held = new HeldCertificate.Builder().addSubjectAlternativeName(HOST).build();
        var serverCerts = new HandshakeCertificates.Builder().heldCertificate(held).build();
        var clientCerts = new HandshakeCertificates.Builder().addTrustedCertificate(held.certificate()).build();
        Dns dns = host -> List.of(InetAddress.getByName("127.0.0.1"));

        try (var web = new MockWebServer()) {
            web.useHttps(serverCerts.sslSocketFactory(), false);
            web.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest r) {
                    var range = r.getHeader("Range").substring(6).split("-");
                    int from = Integer.parseInt(range[0]);
                    int to = Math.min(data.length, Integer.parseInt(range[1]) + 1);
                    return new MockResponse().setResponseCode(206)
                            .setHeader("Content-Range", "bytes " + from + "-" + (to - 1) + "/" + data.length)
                            .setBody(new Buffer().write(data, from, to - from));
                }
            });
            web.start(InetAddress.getByName("127.0.0.1"), 0);
            try (var box = middlebox(web.getPort())) {
                var client = new OkHttpClient.Builder()
                        .proxySelector(new ProxySelector() {
                            @Override
                            public List<Proxy> select(URI uri) {
                                return List.of(Proxy.NO_PROXY);
                            }

                            @Override
                            public void connectFailed(URI uri, SocketAddress sa, IOException e) {
                            }
                        })
                        .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager()).build();
                var config = new FetchConfig();
                var stack = new HttpStack(config, client, dns, dns);
                var request = new FetchRequest("https://" + HOST + ":" + box.getLocalPort() + "/v.mkv",
                        null, tmp.newFolder("out"), null, new File(tmp.getRoot(), "work"));
                var file = new Fetcher(stack, config, request).run();
                assertArrayEquals(data, Files.readAllBytes(file.toPath()));
                assertTrue("nothing was blocked", blocked.get() > 0);
                assertTrue("not shielded", stack.isShielded(HOST));
            }
        }
    }

    @Test
    public void relayRefusesStrangers() throws Exception {
        try (var relay = new ShieldRelay(Dns.SYSTEM, 1000); var socket = new Socket()) {
            socket.connect(relay.address());
            socket.getOutputStream().write("CONNECT 127.0.0.1:22 HTTP/1.1\r\n\r\n".getBytes());
            var reply = new byte[12];
            assertEquals(12, socket.getInputStream().read(reply));
            assertEquals("HTTP/1.1 407", new String(reply));
        }
    }

    @Test
    public void splitterLeavesOtherTrafficAlone() {
        var junk = "GET / HTTP/1.1\r\n\r\n".getBytes();
        assertEquals(1, ClientHello.split(junk, junk.length, true).length);
        assertFalse(ClientHello.findSplitOffset(new byte[]{0x16, 3, 1, 0, 4, 1, 0, 0, 0}, 9) >= 0);
    }
}
