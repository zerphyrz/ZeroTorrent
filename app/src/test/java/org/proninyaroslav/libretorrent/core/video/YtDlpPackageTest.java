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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class YtDlpPackageTest {
    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static byte[] zip(String... names) throws IOException {
        var out = new ByteArrayOutputStream();
        out.write("#!/usr/bin/env python3\n".getBytes(StandardCharsets.US_ASCII));
        try (var zip = new ZipOutputStream(out)) {
            for (var name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(name.getBytes(StandardCharsets.US_ASCII));
            }
        }
        return out.toByteArray();
    }

    @Test
    public void unpacksReleases() throws IOException {
        var dir = new File(tmp.getRoot(), "a");
        YtDlpPackage.unpack(new ByteArrayInputStream(zip("yt_dlp/version.py", "__main__.py")), dir);
        assertTrue(YtDlpPackage.isComplete(dir));
        assertEquals(17, new File(dir, "yt_dlp/version.py").length());
    }

    @Test
    public void unpacksTheBundledVersion() throws IOException {
        var dir = new File(tmp.getRoot(), "a");
        YtDlpPackage.unpack(new FileInputStream("src/main/res/raw/ytdlp"), dir);
        assertTrue(YtDlpPackage.isComplete(dir));
        assertTrue(new File(dir, "yt_dlp_ejs/yt/solver/core.min.js").isFile());
    }

    @Test
    public void refusesOtherFiles() {
        var dir = new File(tmp.getRoot(), "a");
        assertThrows(IOException.class, () -> YtDlpPackage.unpack(new ByteArrayInputStream(
                "<html>Blocked by your provider</html>".getBytes(StandardCharsets.US_ASCII)), dir));
        assertThrows(IOException.class, () -> YtDlpPackage.unpack(new ByteArrayInputStream(
                zip("yt_dlp/version.py", "__main__.py", "../evil.py")), dir));
        assertFalse(dir.exists());
        assertFalse(new File(tmp.getRoot(), "evil.py").exists());
    }

    private String download(String installed, File dir) throws IOException {
        var body = zip("yt_dlp/version.py", "__main__.py");
        try (var server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            var base = "http://127.0.0.1:" + server.getLocalPort();
            var thread = new Thread(() -> {
                try {
                    for (int i = 0; i < 2; i++) {
                        try (var socket = server.accept()) {
                            socket.getInputStream().read(new byte[4096]);
                            var out = socket.getOutputStream();
                            out.write((i == 0 ? "HTTP/1.1 302 Found\r\nContent-Length: 0\r\nLocation: "
                                    + base + "/releases/download/2027.01.02/yt-dlp\r\n"
                                    : "HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\n")
                                    .concat("Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                            if (i == 1) {
                                out.write(body);
                            }
                        }
                    }
                } catch (IOException e) {
                    // The client didn't want the body
                }
            });
            thread.setDaemon(true);
            thread.start();
            return YtDlpPackage.download(new HttpStack(new FetchConfig()), base + "/latest", installed, dir, 5000);
        }
    }

    @Test
    public void downloadsOnlyNewVersions() throws IOException {
        var dir = new File(tmp.getRoot(), "a");
        assertNull(download("2027.01.02", dir));
        assertFalse(dir.exists());
        assertEquals("2027.01.02", download("2026.12.12", dir));
        assertTrue(YtDlpPackage.isComplete(dir));
    }

    /** Some networks accept the connection and then stay silent. */
    @Test(timeout = 10_000)
    public void givesUpOnSilentServers() throws IOException {
        try (var server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            var url = "http://127.0.0.1:" + server.getLocalPort() + "/";
            var e = assertThrows(IOException.class, () -> YtDlpPackage.download(new HttpStack(new FetchConfig()),
                    url, "", new File(tmp.getRoot(), "a"), 700));
            assertEquals("Timed out", e.getMessage());
        }
    }

    @Test
    public void findsTheData() throws IOException {
        assertEquals("{\"a\":1}", YtDlp.jsonOf("[youtube] abc: Downloading webpage\n{\"a\":1}\n"));
        assertThrows(IOException.class, () -> YtDlp.jsonOf("[youtube] abc\n"));
    }
}
