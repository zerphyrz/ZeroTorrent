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

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Dns;

/**
 * Caches answers and rotates them, so that parallel connections are spread over all the
 * addresses of a CDN instead of piling up on the first one.
 */
final class SpreadDns implements Dns {
    private static final long TTL_MS = 5 * 60_000;

    private record Entry(List<InetAddress> v4, List<InetAddress> v6, long expires) {
    }

    private final Dns[] resolvers;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    private final AtomicInteger counter = new AtomicInteger();

    /** @param resolvers tried in order until one answers */
    SpreadDns(Dns... resolvers) {
        this.resolvers = resolvers;
    }

    @Override
    public List<InetAddress> lookup(String host) throws UnknownHostException {
        var now = System.nanoTime() / 1_000_000;
        var entry = cache.get(host);
        if (entry == null || entry.expires - now < 0) {
            entry = resolve(host, now);
            cache.put(host, entry);
        }
        int n = counter.getAndIncrement();
        // IPv4 goes first: a broken IPv6 route would cost a connect timeout per connection
        var result = rotate(entry.v4, n);
        result.addAll(rotate(entry.v6, n));
        return result;
    }

    void clear() {
        cache.clear();
    }

    private Entry resolve(String host, long now) throws UnknownHostException {
        UnknownHostException error = null;
        for (var resolver : resolvers) {
            try {
                var v4 = new ArrayList<InetAddress>();
                var v6 = new ArrayList<InetAddress>();
                for (var address : resolver.lookup(host)) {
                    (address instanceof Inet4Address ? v4 : v6).add(address);
                }
                if (!v4.isEmpty() || !v6.isEmpty()) {
                    return new Entry(v4, v6, now + TTL_MS);
                }
            } catch (UnknownHostException e) {
                error = e;
            }
        }
        throw error == null ? new UnknownHostException(host) : error;
    }

    private static List<InetAddress> rotate(List<InetAddress> list, int n) {
        var copy = new ArrayList<>(list);
        if (copy.size() > 1) {
            Collections.rotate(copy, -Math.floorMod(n, copy.size()));
        }
        return copy;
    }
}
