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
import java.util.Collections;
import java.util.Map;

/** What to download and where to put it. */
public class FetchRequest {
    public final String url;
    public final Map<String, String> headers;
    public final File dir;
    /** Null to take the name from the server. */
    public final String fileName;
    /** Private directory for resume data. It must be the same when resuming. */
    public final File workDir;

    public FetchRequest(String url, Map<String, String> headers, File dir, String fileName, File workDir) {
        this.url = url;
        this.headers = headers == null ? Collections.emptyMap() : headers;
        this.dir = dir;
        this.fileName = fileName;
        this.workDir = workDir;
    }
}
