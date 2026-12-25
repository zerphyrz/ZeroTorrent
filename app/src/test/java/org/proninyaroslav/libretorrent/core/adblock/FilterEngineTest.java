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

package org.proninyaroslav.libretorrent.core.adblock;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import okhttp3.HttpUrl;

public class FilterEngineTest {
    private static final HttpUrl PAGE = HttpUrl.get("https://news.example.co.uk/story");

    private static FilterEngine engine(String... lines) throws IOException {
        var engine = new FilterEngine();
        engine.load(new StringReader(String.join("\n", lines)));
        return engine;
    }

    private static boolean blocks(FilterEngine engine, String url) {
        return engine.blocks(url, FilterEngine.SCRIPT, PAGE);
    }

    @Test
    public void hosts() throws IOException {
        var e = engine("||ads.com^");
        assertTrue(blocks(e, "https://ads.com/x.js"));
        assertTrue(blocks(e, "https://cdn.ads.com:8443/x.js"));
        assertFalse(blocks(e, "https://loads.com/x.js"));
        assertFalse(blocks(e, "https://ads.com.example.org/x.js"));
        assertFalse(blocks(e, "https://example.org/?u=https://ads.com/"));
        assertFalse(blocks(e, "https://ads.com@example.org/"));
    }

    @Test
    public void patterns() throws IOException {
        var e = engine("/banner/*/img^", "|http://exact.com/a.js|", "-ad-300x", "/Track\\d+\\.js/$script,match-case");
        assertTrue(blocks(e, "https://x.org/banner/foo/img?1"));
        assertTrue(blocks(e, "https://x.org/banner/foo/img"));
        assertFalse(blocks(e, "https://x.org/banner/foo/images"));
        assertTrue(blocks(e, "http://exact.com/a.js"));
        assertFalse(blocks(e, "http://exact.com/a.js?1"));
        assertTrue(blocks(e, "https://x.org/big-ad-300x250.js"));
        assertTrue(blocks(e, "https://x.org/Track12.js"));
        assertFalse(blocks(e, "https://x.org/track12.js"));
    }

    @Test
    public void options() throws IOException {
        var e = engine("||t.com^$third-party", "||i.com^$image", "||n.com^$~script", "||d.com^$domain=example.co.uk",
                "||e.com^$domain=~news.example.co.uk", "||own.example.co.uk^$third-party", "||c.com^$csp=script-src");
        assertTrue(blocks(e, "https://t.com/a"));
        assertFalse(e.blocks("https://t.com/a", FilterEngine.SCRIPT, HttpUrl.get("https://www.t.com/")));
        assertFalse(blocks(e, "https://i.com/a"));
        assertTrue(e.blocks("https://i.com/a", FilterEngine.IMAGE, PAGE));
        assertFalse(blocks(e, "https://n.com/a"));
        assertTrue(blocks(e, "https://d.com/a"));
        assertFalse(e.blocks("https://d.com/a", FilterEngine.SCRIPT, HttpUrl.get("https://else.org/")));
        assertFalse(blocks(e, "https://e.com/a"));
        assertFalse(blocks(e, "https://own.example.co.uk/a"));
        assertFalse(blocks(e, "https://c.com/a"));
    }

    @Test
    public void exceptions() throws IOException {
        var e = engine("||ads.com^", "@@||ads.com/needed.js", "||pop.com^$popup", "@@||free.org^$document");
        assertTrue(blocks(e, "https://ads.com/x.js"));
        assertFalse(blocks(e, "https://ads.com/needed.js"));
        assertFalse(e.blocks("https://ads.com/x.js", FilterEngine.SCRIPT, HttpUrl.get("https://free.org/")));
        assertFalse(blocks(e, "https://pop.com/"));
        assertTrue(e.blocks("https://pop.com/", FilterEngine.POPUP, PAGE));
    }

    @Test
    public void hiding() throws IOException {
        var e = engine("##.ad-box", "###banner", "##div[id^=\"ad-\"]", "example.co.uk##.promo", "other.org##.x",
                "news.example.co.uk#@#.ad-box", "~news.example.co.uk##a[href*=\"ads\"]", "example.co.uk#?#div:-abp-has(a)",
                "@@||quiet.org^$generichide", "@@||off.org^$elemhide");
        assertEquals(List.of("div[id^=\"ad-\"]", ".promo"), e.selectorsFor(PAGE));
        var names = List.of(".ad-box", "#banner", ".content");
        assertEquals(List.of("#banner"), e.selectorsFor(PAGE, names));
        assertEquals(List.of(".ad-box", "#banner"), e.selectorsFor(HttpUrl.get("https://a.org/"), names));
        assertTrue(e.selectorsFor(HttpUrl.get("https://quiet.org/"), names).isEmpty());
        assertTrue(e.selectorsFor(HttpUrl.get("https://off.org/")).isEmpty());
    }

    @Test
    public void easyList() throws IOException {
        var e = new FilterEngine();
        long start = System.nanoTime();
        try (var in = new InputStreamReader(new FileInputStream("src/main/assets/adblock/easylist.txt"),
                StandardCharsets.UTF_8)) {
            e.load(in);
        }
        long loaded = System.nanoTime();
        assertTrue(e.size() > 70_000);
        for (var url : new String[]{
                "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
                "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
                "https://taboola.com/vpaid/units/1.js",
                "https://ib.adnxs.com/ut/v3/prebid"}) {
            assertTrue(url, blocks(e, url));
        }
        for (var url : new String[]{
                "https://news.example.co.uk/app.js",
                "https://cdn.jsdelivr.net/npm/jquery@3/dist/jquery.min.js",
                "https://code.jquery.com/jquery-3.7.1.min.js",
                "https://www.youtube.com/s/player/abc/base.js",
                "https://upload.wikimedia.org/wikipedia/commons/a/a9/Example.jpg",
                "https://rr3---sn-4g5e6nsz.googlevideo.com/videoplayback?expire=1&itag=137"}) {
            assertFalse(url, blocks(e, url));
        }
        long checks = System.nanoTime();
        for (int i = 0; i < 5000; i++) {
            blocks(e, "https://cdn" + i + ".example.org/assets/js/vendor/main-" + i + ".js?v=1.2.3&lang=en");
        }
        long end = System.nanoTime();
        System.out.printf("EasyList: %d filters in %d ms, %d µs per request%n", e.size(),
                (loaded - start) / 1_000_000, (end - checks) / 5_000_000);
        assertTrue("Too slow", (end - checks) / 5_000 < 2_000_000);
    }
}
