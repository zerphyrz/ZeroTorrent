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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Tracks which bytes of a file are missing and hands them out to connections.
 * <p>
 * Connections lease ranges sized to their own speed. When nothing is left to lease, an idle
 * connection takes over half of the slowest lease, and near the very end it races the slowest
 * one for the same bytes, so a single slow connection can't hold up the file.
 */
final class RangeBoard {
    static final long MIN_LEASE = 1024 * 1024;
    static final long MAX_LEASE = 32 * 1024 * 1024;
    static final long MIN_STEAL = 256 * 1024;

    static final class Lease {
        final long start;
        long pos;
        long end;
        /** The other connection of a race for the same bytes. */
        Lease rival;
        double speed;
        Runnable onLost;

        Lease(long pos, long end) {
            this.start = pos;
            this.pos = pos;
            this.end = end;
        }
    }

    final long total;
    private final List<long[]> free = new ArrayList<>();
    private final List<Lease> leases = new ArrayList<>();

    /** @param missing flat list of [start, end) pairs, or null if nothing is downloaded yet */
    RangeBoard(long total, long[] missing) {
        this.total = total;
        if (missing == null) {
            if (total > 0) {
                free.add(new long[]{0, total});
            }
        } else {
            for (int i = 0; i + 1 < missing.length; i += 2) {
                if (missing[i] < missing[i + 1]) {
                    free.add(new long[]{missing[i], missing[i + 1]});
                }
            }
        }
    }

    /** @return a range to download, or null if there is nothing useful to do right now */
    synchronized Lease acquire(double speed) {
        if (!free.isEmpty()) {
            long want = Math.max(MIN_LEASE, Math.min(MAX_LEASE, (long) (speed * 4)));
            var range = free.get(0);
            long end = range[1] - range[0] < want + MIN_STEAL ? range[1] : range[0] + want;
            var lease = add(new Lease(range[0], end), speed);
            if (end == range[1]) {
                free.remove(0);
            } else {
                range[0] = end;
            }
            return lease;
        }
        Lease slowest = null;
        double worst = 0;
        for (var lease : leases) {
            double eta = (lease.end - lease.pos) / Math.max(1024, lease.speed);
            if (lease.rival == null && eta > worst) {
                worst = eta;
                slowest = lease;
            }
        }
        if (slowest == null) {
            return null;
        }
        long left = slowest.end - slowest.pos;
        if (left >= MIN_STEAL * 2) {
            long mid = slowest.pos + left / 2;
            var lease = add(new Lease(mid, slowest.end), speed);
            slowest.end = mid;
            return lease;
        }
        if (worst > 1 && left > 0) {
            var lease = add(new Lease(slowest.pos, slowest.end), speed);
            lease.rival = slowest;
            slowest.rival = lease;
            return lease;
        }
        return null;
    }

    /** Leases the exact range that an already open response covers. */
    synchronized Lease acquireHead(long end) {
        var range = free.get(0);
        var lease = add(new Lease(0, Math.min(end, range[1])), 0);
        if (lease.end == range[1]) {
            free.remove(0);
        } else {
            range[0] = lease.end;
        }
        return lease;
    }

    private Lease add(Lease lease, double speed) {
        lease.speed = speed;
        leases.add(lease);
        return lease;
    }

    /** @return how many bytes from the current position still belong to the lease */
    synchronized long left(Lease lease) {
        return leases.contains(lease) ? lease.end - lease.pos : 0;
    }

    /**
     * Records that n bytes were written at the position of the lease.
     *
     * @return how many of these bytes were missing until now
     */
    synchronized long advance(Lease lease, long n) {
        if (!leases.contains(lease)) {
            return 0;
        }
        long before = frontier(lease);
        lease.pos = Math.min(lease.end, lease.pos + n);
        return frontier(lease) - before;
    }

    private static long frontier(Lease lease) {
        return lease.rival == null ? lease.pos : Math.max(lease.pos, lease.rival.pos);
    }

    /** Ends the lease; whatever is left of it becomes available to others. */
    void release(Lease lease) {
        Runnable onLost = null;
        synchronized (this) {
            if (!leases.remove(lease)) {
                return;
            }
            var rival = lease.rival;
            if (rival != null) {
                rival.rival = null;
                if (lease.pos >= lease.end) {
                    leases.remove(rival);
                    onLost = rival.onLost;
                } else if (lease.pos > rival.pos) {
                    // Keep the bytes the leaver was ahead by: the rival re-downloads them,
                    // which is harmless since they are identical
                    lease.pos = rival.pos;
                }
            } else if (lease.pos < lease.end) {
                insertFree(lease.pos, lease.end);
            }
        }
        if (onLost != null) {
            onLost.run();
        }
    }

    private void insertFree(long start, long end) {
        int i = 0;
        while (i < free.size() && free.get(i)[0] < start) {
            i++;
        }
        free.add(i, new long[]{start, end});
        if (i + 1 < free.size() && free.get(i + 1)[0] == end) {
            free.get(i)[1] = free.remove(i + 1)[1];
        }
        if (i > 0 && free.get(i - 1)[1] == start) {
            free.get(i - 1)[1] = free.remove(i)[1];
        }
    }

    synchronized boolean isComplete() {
        return free.isEmpty() && leases.isEmpty();
    }

    /** @return flat, ordered list of [start, end) pairs */
    synchronized long[] missing() {
        var all = new ArrayList<long[]>(free);
        for (Iterator<Lease> it = leases.iterator(); it.hasNext(); ) {
            var lease = it.next();
            long pos = frontier(lease);
            boolean second = lease.rival != null && leases.indexOf(lease.rival) < leases.indexOf(lease);
            if (!second && pos < lease.end) {
                all.add(new long[]{pos, lease.end});
            }
        }
        all.sort((a, b) -> Long.compare(a[0], b[0]));
        var flat = new long[all.size() * 2];
        for (int i = 0; i < all.size(); i++) {
            flat[i * 2] = all.get(i)[0];
            flat[i * 2 + 1] = all.get(i)[1];
        }
        return flat;
    }
}
