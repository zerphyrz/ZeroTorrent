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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Request;

public class CookieRedirectTest {
    /** Answers one request on each connection. */
    private static List<String> serve(ServerSocket server, String... responses) {
        var requests = new ArrayList<String>();
        var thread = new Thread(() -> {
            for (var response : responses) {
                try (var socket = server.accept()) {
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                    var text = new StringBuilder();
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty(); ) {
                        text.append(line.toLowerCase()).append('\n');
                    }
                    requests.add(text.toString());
                    socket.getOutputStream().write((response + "Connection: close\r\nContent-Length: 0\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                } catch (IOException e) {
                    return;
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
        return requests;
    }

    private static List<String> redirect(String target) throws IOException {
        try (var server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            var base = ":" + server.getLocalPort();
            var requests = serve(server, "HTTP/1.1 302 Found\r\nLocation: http://" + target + base + "/b\r\n",
                    "HTTP/1.1 200 OK\r\n");
            var request = new Request.Builder().url("http://127.0.0.1" + base + "/a")
                    .header("Cookie", "session=1").header("Referer", "http://a.b/").build();
            try (var response = new HttpStack(new FetchConfig()).open(request, call -> {
            })) {
                assertEquals(200, response.code());
            }
            return requests;
        }
    }

    @Test
    public void keepsCookiesOnTheSameSite() throws IOException {
        var requests = redirect("127.0.0.1");
        assertTrue(requests.get(0).contains("cookie: session=1"));
        assertTrue(requests.get(1).contains("cookie: session=1"));
    }

    @Test
    public void dropsCookiesOnOtherSites() throws IOException {
        var requests = redirect("localhost");
        assertTrue(requests.get(0).contains("cookie: session=1"));
        assertFalse(requests.get(1).contains("cookie"));
        assertTrue(requests.get(1).contains("referer"));
    }
}
