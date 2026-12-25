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

/** Tunables of the download engine. Has no Android dependencies, so it can be tested on the JVM. */
public class FetchConfig {
    public enum Shield {
        /** Always connect directly. */
        OFF,
        /** Connect directly, use the shield only for hosts where a direct connection fails. */
        AUTO,
        /** Encrypted DNS and split TLS handshakes for every HTTPS connection. */
        ALWAYS
    }

    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/131.0.0.0 Mobile Safari/537.36";

    public static final int DEFAULT_MAX_CONNECTIONS = 64;

    /** Upper bound; the engine only opens more connections while the server tolerates them. */
    public volatile int maxConnections = DEFAULT_MAX_CONNECTIONS;
    public volatile Shield shield = Shield.AUTO;
    public String userAgent = DEFAULT_USER_AGENT;

    public int connectTimeoutMs = 8_000;
    public int readTimeoutMs = 12_000;
    /** Give up when not a single byte has arrived for this long. */
    public int giveUpMs = 60_000;
}
