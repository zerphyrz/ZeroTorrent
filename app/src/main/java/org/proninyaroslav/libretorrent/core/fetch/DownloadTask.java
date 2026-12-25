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
import java.io.IOException;

/** Something that produces a file. Runs once; a new task resumes where this one stopped. */
public interface DownloadTask {
    /** @return the finished file, or null if cancelled */
    File run() throws IOException;

    /** Stops the task and keeps what is needed to resume it. */
    void cancel();

    /** @return null if nothing is known yet */
    FetchProgress progress();
}
