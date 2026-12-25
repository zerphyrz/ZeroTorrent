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

import java.util.Arrays;

/**
 * Splits the first TLS record of a connection in the middle of the server name.
 * Middleboxes that match on the name in a single packet don't see it; servers
 * reassemble it, as handshake messages may legally span records (RFC 8446, 5.1).
 */
final class ClientHello {
    private static final int RECORD_HEADER = 5;

    private ClientHello() {
    }

    /** @return offset in the record of the middle of the SNI host name, or -1 if there is none */
    static int findSplitOffset(byte[] rec, int len) {
        try {
            if (len < RECORD_HEADER + 4 || rec[0] != 0x16 || rec[RECORD_HEADER] != 0x01) {
                return -1;
            }
            int p = RECORD_HEADER + 4 + 2 + 32;
            p += 1 + u8(rec, p); // session id
            p += 2 + u16(rec, p); // cipher suites
            p += 1 + u8(rec, p); // compression methods
            int end = Math.min(len, p + 2 + u16(rec, p));
            p += 2;
            while (p + 4 <= end) {
                int type = u16(rec, p);
                int size = u16(rec, p + 2);
                p += 4;
                if (type == 0) {
                    // list length (2), name type (1), name length (2), name
                    int nameLen = u16(rec, p + 3);
                    int split = p + 5 + nameLen / 2;
                    return nameLen > 1 && split < end ? split : -1;
                }
                p += size;
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            // Truncated or not a ClientHello
        }
        return -1;
    }

    /** @return the pieces to send as separate TCP segments */
    static byte[][] split(byte[] rec, int len, boolean splitRecord) {
        int at = findSplitOffset(rec, len);
        if (at < 0) {
            return new byte[][]{Arrays.copyOf(rec, len)};
        }
        if (!splitRecord) {
            return new byte[][]{Arrays.copyOf(rec, at), Arrays.copyOfRange(rec, at, len)};
        }
        return new byte[][]{record(rec, RECORD_HEADER, at), record(rec, at, len)};
    }

    private static byte[] record(byte[] src, int from, int to) {
        int size = to - from;
        byte[] out = new byte[RECORD_HEADER + size];
        System.arraycopy(src, 0, out, 0, 3); // type and version
        out[3] = (byte) (size >> 8);
        out[4] = (byte) size;
        System.arraycopy(src, from, out, RECORD_HEADER, size);
        return out;
    }

    private static int u8(byte[] b, int p) {
        return b[p] & 0xff;
    }

    private static int u16(byte[] b, int p) {
        return (b[p] & 0xff) << 8 | (b[p + 1] & 0xff);
    }
}
