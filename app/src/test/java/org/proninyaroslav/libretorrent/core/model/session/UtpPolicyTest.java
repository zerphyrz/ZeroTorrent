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

package org.proninyaroslav.libretorrent.core.model.session;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UtpPolicyTest {
    private final UtpPolicy policy = new UtpPolicy();

    @Test
    public void joinsOnlyAfterAWhileWithFewPeers() {
        assertFalse(policy.isAllowed());
        assertFalse(policy.update(0, 3));
        assertFalse(policy.update(14_000, 5));
        assertTrue(policy.update(15_000, 5));
        assertTrue(policy.isAllowed());
    }

    @Test
    public void startsOverWhenPeersWereFound() {
        policy.update(0, 3);
        policy.update(10_000, 25);
        assertFalse(policy.update(16_000, 5));
        assertFalse(policy.isAllowed());
    }

    @Test
    public void staysUntilThereAreEnoughPeers() {
        policy.update(0, 3);
        policy.update(15_000, 3);
        assertFalse(policy.update(20_000, 30));
        assertTrue(policy.isAllowed());
        assertTrue(policy.update(21_000, 40));
        assertFalse(policy.isAllowed());
    }

    @Test
    public void newTorrentsStartWithTcp() {
        policy.update(0, 0);
        policy.update(15_000, 0);
        assertTrue(policy.restart());
        assertFalse(policy.isAllowed());
        assertFalse(policy.restart());
        assertFalse(policy.update(16_000, 0));
        assertTrue(policy.update(31_000, 0));
    }

    @Test
    public void endsWithTheLastDownload() {
        policy.update(0, 0);
        policy.update(15_000, 0);
        assertTrue(policy.update(16_000, -1));
        assertFalse(policy.isAllowed());
    }
}
