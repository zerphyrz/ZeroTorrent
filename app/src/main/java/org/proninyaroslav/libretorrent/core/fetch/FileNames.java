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

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class FileNames {
    private static final Pattern EXTENDED =
            Pattern.compile("filename\\*\\s*=\\s*([\\w-]+)'[^']*'([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLAIN =
            Pattern.compile("filename\\s*=\\s*(?:\"((?:\\\\.|[^\"])*)\"|([^;]+))", Pattern.CASE_INSENSITIVE);
    private static final int MAX_BYTES = 230;

    private FileNames() {
    }

    public static String guess(String url, String contentDisposition) {
        if (contentDisposition != null) {
            Matcher m = EXTENDED.matcher(contentDisposition);
            if (m.find()) {
                try {
                    // A plus sign is literal here, unlike in form encoding
                    return sanitize(URLDecoder.decode(m.group(2).trim().replace("+", "%2B"), m.group(1)));
                } catch (UnsupportedEncodingException | IllegalArgumentException e) {
                    // Try the plain form
                }
            }
            m = PLAIN.matcher(contentDisposition);
            if (m.find()) {
                return sanitize(m.group(1) != null ? m.group(1).replaceAll("\\\\(.)", "$1") : m.group(2).trim());
            }
        }
        var path = url.replaceFirst("[?#].*$", "").replaceFirst("^\\w+://[^/]*", "");
        var last = path.substring(path.lastIndexOf('/') + 1);
        try {
            last = URLDecoder.decode(last.replace("+", "%2B"), "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            // Keep it encoded
        }
        return sanitize(last);
    }

    /** Makes the name safe to use as a single path component. */
    public static String sanitize(String name) {
        var clean = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f\\x7f]", "_").trim();
        clean = clean.replaceAll("^\\.+", "").replaceAll("[. ]+$", "");
        if (clean.isEmpty()) {
            return "download";
        }
        int dot = clean.lastIndexOf('.');
        var ext = dot > 0 && clean.length() - dot <= 10 ? clean.substring(dot) : "";
        var base = clean.substring(0, clean.length() - ext.length());
        while ((base + ext).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BYTES) {
            base = base.substring(0, base.offsetByCodePoints(base.length(), -1));
        }
        return base + ext;
    }

    /** @return a file that doesn't exist yet, "name (1).ext" if needed */
    public static File unique(File dir, String name) {
        var file = new File(dir, name);
        int dot = name.lastIndexOf('.');
        var base = dot > 0 ? name.substring(0, dot) : name;
        var ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; file.exists(); i++) {
            file = new File(dir, base + " (" + i + ")" + ext);
        }
        return file;
    }
}
