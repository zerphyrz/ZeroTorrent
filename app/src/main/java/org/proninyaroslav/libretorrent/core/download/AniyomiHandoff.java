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

package org.proninyaroslav.libretorrent.core.download;

import java.io.File;

/**
 * Aniyomi and its forks start an external downloader with the link, the headers and a file name.
 * The folder is only put on the clipboard, for the user to paste. This class recognizes it.
 * <p>
 * When it hands over, Aniyomi has a folder "Episode_tmp", which it renames to "Episode" right
 * afterwards. Creating "Episode" too early would break the renaming.
 */
public final class AniyomiHandoff {
    private static final String CLIP_LABEL = "Episode download location";
    private static final String TMP_SUFFIX = "_tmp";
    private static final long WAIT_MS = 15_000;

    private AniyomiHandoff() {
    }

    /** @return the folder on the clipboard, or null if it wasn't put there by Aniyomi */
    public static File folder(CharSequence clipLabel, CharSequence clipText) {
        if (clipLabel == null || clipText == null || !CLIP_LABEL.contentEquals(clipLabel)) {
            return null;
        }
        var path = clipText.toString();
        if (!path.startsWith("/") || path.contains("/../") || path.endsWith("/..")) {
            return null;
        }
        var dir = new File(path);
        return dir.getParentFile() == null ? null : dir;
    }

    /**
     * Checks that the folder belongs to the file: the clipboard could still hold the folder of
     * another episode. Folders are named ".../Title/[Scanlator_]Episode", files "Title - Episode".
     */
    public static boolean matches(File dir, String fileName) {
        if (dir == null || fileName == null) {
            return false;
        }
        int dot = fileName.lastIndexOf('.');
        var stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        var prefix = dir.getParentFile().getName() + " - ";
        if (!stem.startsWith(prefix)) {
            return false;
        }
        var episode = stem.substring(prefix.length()).trim();
        return !episode.isEmpty()
                && (dir.getName().equals(episode) || dir.getName().endsWith("_" + episode));
    }

    /** Waits until Aniyomi has renamed its temporary folder. */
    static void awaitFolder(File dir) throws InterruptedException {
        var tmp = new File(dir.getPath() + TMP_SUFFIX);
        long deadline = System.nanoTime() + WAIT_MS * 1_000_000;
        while (!dir.isDirectory() && tmp.isDirectory() && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
    }
}
