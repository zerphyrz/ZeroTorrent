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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class FetcherTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ThrottledServer server;
    private FetchConfig config;
    private File dir;
    private File work;

    @Before
    public void setUp() throws Exception {
        server = new ThrottledServer();
        config = new FetchConfig();
        dir = tmp.newFolder("out");
        work = new File(tmp.getRoot(), "work");
    }

    @After
    public void tearDown() throws Exception {
        server.close();
    }

    private static byte[] random(int size) {
        var data = new byte[size];
        new Random(size).nextBytes(data);
        return data;
    }

    private FetchRequest request(String path, String name) {
        return new FetchRequest(server.url(path), Map.of("Referer", "https://example.org/"), dir, name, work);
    }

    private Fetcher fetcher(FetchRequest request) {
        return new Fetcher(new HttpStack(config), config, request);
    }

    private void assertClean() {
        assertFalse("work dir is left behind", work.exists());
        assertEquals(1, dir.list().length);
    }

    @Test
    public void downloadsInParallel() throws Exception {
        var data = random(20_000_003);
        server.resources.put("/f/video%20one.mkv", new ThrottledServer.Resource(data));
        server.perConnection = 1_000_000;
        var file = fetcher(request("/f/video%20one.mkv", null)).run();
        assertEquals("video one.mkv", file.getName());
        assertArrayEquals(data, Files.readAllBytes(file.toPath()));
        assertTrue("peak " + server.peak, server.peak.get() >= 16);
        assertClean();
    }

    @Test
    public void survivesBrokenConnections() throws Exception {
        var data = random(12_345_678);
        server.resources.put("/a.bin", new ThrottledServer.Resource(data));
        server.perConnection = 2_000_000;
        server.breakEvery = 3;
        var file = fetcher(request("/a.bin", null)).run();
        assertArrayEquals(data, Files.readAllBytes(file.toPath()));
    }

    @Test
    public void respectsConnectionLimitOfServer() throws Exception {
        var data = random(8_000_000);
        server.resources.put("/a.bin", new ThrottledServer.Resource(data));
        server.perConnection = 500_000;
        server.maxConnections = 4;
        var file = fetcher(request("/a.bin", null)).run();
        assertArrayEquals(data, Files.readAllBytes(file.toPath()));
        // It has to settle, not hammer the server
        assertTrue("rejected " + server.rejected, server.rejected.get() < 60);
    }

    @Test
    public void resumesAfterCancel() throws Exception {
        var data = random(16_000_000);
        server.resources.put("/a.bin", new ThrottledServer.Resource(data));
        server.perConnection = 250_000;
        var request = request("/a.bin", null);
        var first = fetcher(request);
        var result = new AtomicReference<File>(new File("x"));
        var thread = new Thread(() -> {
            try {
                result.set(first.run());
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        thread.start();
        while (first.progress() == null || first.progress().done < 4_000_000) {
            Thread.sleep(20);
        }
        first.cancel();
        thread.join(5000);
        assertFalse(thread.isAlive());
        assertNull(result.get());
        long done = first.progress().done;

        server.perConnection = 0;
        var second = fetcher(request);
        long[] seen = {Long.MAX_VALUE};
        var watcher = new Thread(() -> {
            while (second.progress() == null) {
                Thread.onSpinWait();
            }
            seen[0] = second.progress().done;
        });
        watcher.start();
        var file = second.run();
        watcher.join();
        assertTrue("resumed at " + seen[0] + ", stopped at " + done, seen[0] >= done);
        assertArrayEquals(data, Files.readAllBytes(file.toPath()));
        assertClean();
    }

    @Test
    public void restartsWhenFileChanged() throws Exception {
        server.resources.put("/a.bin", new ThrottledServer.Resource(random(6_000_000)));
        server.perConnection = 100_000;
        var request = request("/a.bin", null);
        var first = fetcher(request);
        var thread = new Thread(() -> {
            try {
                first.run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        thread.start();
        while (first.progress() == null || first.progress().done < 500_000) {
            Thread.sleep(20);
        }
        first.cancel();
        thread.join();
        var data = random(6_000_001);
        server.perConnection = 0;
        server.resources.put("/a.bin", new ThrottledServer.Resource(data));
        assertArrayEquals(data, Files.readAllBytes(fetcher(request).run().toPath()));
        assertClean();
    }

    @Test
    public void worksWithoutRanges() throws Exception {
        var data = random(3_000_000);
        var known = new ThrottledServer.Resource(data);
        known.ranges = false;
        known.extraHeaders = "Content-Disposition: attachment; filename*=UTF-8''my%20film.mp4\r\n";
        server.resources.put("/known", known);
        assertArrayEquals(data, Files.readAllBytes(fetcher(request("/known", null)).run().toPath()));
        assertTrue(new File(dir, "my film.mp4").isFile());

        var unknown = new ThrottledServer.Resource(data);
        unknown.ranges = false;
        unknown.chunkedLength = false;
        server.resources.put("/unknown", unknown);
        assertArrayEquals(data, Files.readAllBytes(fetcher(request("/unknown", null)).run().toPath()));
    }

    @Test
    public void guessesNames() {
        assertEquals("\u6620.mp4", FileNames.guess("https://a/b", "attachment; filename=\"x\"; filename*=UTF-8''%E6%98%A0.mp4"));
        assertEquals("a \"b.zip".replace('"', '_'), FileNames.guess("https://a/b", "attachment; filename=\"a \\\"b.zip\""));
        assertEquals("a+b.zip", FileNames.guess("https://a/x/a+b.zip?token=1/2", null));
        assertEquals("download", FileNames.guess("https://example.org", null));
        assertEquals("_etc", FileNames.sanitize("../etc"));
    }

    @Test
    public void downloadsTinyAndEmptyFiles() throws Exception {
        server.resources.put("/empty", new ThrottledServer.Resource(new byte[0]));
        server.resources.put("/one", new ThrottledServer.Resource(new byte[]{42}));
        assertEquals(0, fetcher(request("/empty", null)).run().length());
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(fetcher(request("/one", null)).run().toPath()));
    }

    @Test
    public void neverOverwritesOrEscapesTheFolder() throws Exception {
        server.resources.put("/a", new ThrottledServer.Resource(random(100)));
        Files.write(new File(dir, "x.bin").toPath(), new byte[]{1});
        assertEquals("x (1).bin", fetcher(request("/a", "x.bin")).run().getName());
        assertEquals(dir, fetcher(request("/a", "../../evil.bin")).run().getParentFile());
        assertEquals(1, new File(dir, "x.bin").length());
    }

    @Test
    public void reportsHttpErrors() throws Exception {
        try {
            fetcher(request("/missing", null)).run();
            fail();
        } catch (FetchException e) {
            assertEquals(404, e.httpStatus);
        }
    }

    @Test
    public void sendsCustomHeaders() throws Exception {
        server.resources.put("/a", new ThrottledServer.Resource(random(100)));
        var head = new AtomicReference<String>();
        server.hook = h -> {
            head.compareAndSet(null, h);
            return null;
        };
        fetcher(new FetchRequest(server.url("/a"),
                Map.of("Referer", "https://ani.example/", "User-Agent", "UA/1", "Range", "bytes=5-", "Bad\nName", "x"),
                dir, null, work)).run();
        assertTrue(head.get().contains("Referer: https://ani.example/\r\n"));
        assertTrue(head.get().contains("User-Agent: UA/1\r\n"));
        assertTrue(head.get().contains("Range: bytes=0-1048575\r\n"));
        assertFalse(head.get().contains("Bad"));
    }

    @Test
    public void asksForNewLinkWhenRedirectTargetExpires() throws Exception {
        var data = random(10_000_000);
        server.resources.put("/signed1", new ThrottledServer.Resource(data));
        server.resources.put("/signed2", new ThrottledServer.Resource(data));
        server.perConnection = 400_000;
        long start = System.nanoTime();
        server.hook = head -> {
            boolean expired = System.nanoTime() - start > 1_000_000_000L;
            if (head.startsWith("GET /link ")) {
                return "HTTP/1.1 302 Found\r\nLocation: /signed" + (expired ? 2 : 1) + "\r\nContent-Length: 0\r\n\r\n";
            }
            return expired && head.startsWith("GET /signed1 ")
                    ? "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n" : null;
        };
        assertArrayEquals(data, Files.readAllBytes(fetcher(request("/link", "f")).run().toPath()));
    }

    private static byte[] encrypt(byte[] data, byte[] key, int sequence) throws Exception {
        var iv = new byte[16];
        iv[15] = (byte) sequence;
        var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(data);
    }

    private byte[] publishHls(boolean encrypted) throws Exception {
        var key = random(16);
        var whole = random(200 * 50_000);
        var list = new StringBuilder("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n");
        if (encrypted) {
            server.resources.put("/hls/key", new ThrottledServer.Resource(key));
            list.append("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n");
        }
        for (int i = 0; i < 200; i++) {
            var part = Arrays.copyOfRange(whole, i * 50_000, (i + 1) * 50_000);
            server.resources.put("/hls/hi/" + i + ".ts",
                    new ThrottledServer.Resource(encrypted ? encrypt(part, key, 7 + i) : part));
            list.append("#EXTINF:4,\nhi/").append(i).append(".ts\n");
        }
        list.append("#EXT-X-ENDLIST\n");
        server.resources.put("/hls/hi.m3u8", new ThrottledServer.Resource(list.toString().getBytes()));
        server.resources.put("/hls/master.m3u8", new ThrottledServer.Resource((
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=640x360\nlo.m3u8\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS=\"a,b\"\nhi.m3u8\n"
        ).getBytes(StandardCharsets.UTF_8)));
        return whole;
    }

    @Test
    public void downloadsEncryptedHls() throws Exception {
        var data = publishHls(true);
        server.perConnection = 1_000_000;
        server.breakEvery = 9;
        var file = fetcher(request("/hls/master.m3u8", null)).run();
        assertEquals("master.ts", file.getName());
        assertArrayEquals(data, Files.readAllBytes(file.toPath()));
        assertClean();
    }

    @Test
    public void resumesHls() throws Exception {
        var data = publishHls(false);
        server.perConnection = 100_000;
        var request = request("/hls/master.m3u8", "Episode 1.mkv");
        var first = fetcher(request);
        var thread = new Thread(() -> {
            try {
                first.run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        thread.start();
        while (first.progress() == null || first.progress().done < 3_000_000) {
            Thread.sleep(20);
        }
        first.cancel();
        thread.join(5000);
        assertFalse(thread.isAlive());
        server.perConnection = 0;
        int before = server.requests.get();
        var file = fetcher(request).run();
        assertNotNull(file);
        assertTrue(server.requests.get() - before < 190);
        assertArrayEquals(data, Files.readAllBytes(file.toPath()));
        assertClean();
    }

    @Test
    public void explainsUnsupportedStreams() throws Exception {
        server.resources.put("/live", new ThrottledServer.Resource("#EXTM3U\n#EXTINF:4,\na.ts\n".getBytes()));
        server.resources.put("/drm", new ThrottledServer.Resource(
                "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST".getBytes()));
        server.resources.put("/audio", new ThrottledServer.Resource((
                "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"a.m3u8\"\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv.m3u8\n").getBytes()));
        var expected = Map.of("/live", FetchException.Reason.LIVE_STREAM,
                "/drm", FetchException.Reason.PROTECTED_STREAM,
                "/audio", FetchException.Reason.SEPARATE_AUDIO);
        for (var e : expected.entrySet()) {
            var request = request(e.getKey(), null);
            try {
                fetcher(request).run();
                fail();
            } catch (FetchException x) {
                assertEquals(e.getValue(), x.reason);
            }
            Fetcher.discard(request);
            assertEquals(0, dir.list().length);
        }
    }
}
