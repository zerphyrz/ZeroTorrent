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

import java.io.IOException;

/** A failure that retrying the same request can't fix. */
public class FetchException extends IOException {
    public enum Reason {
        HTTP_STATUS, LIVE_STREAM, SEPARATE_AUDIO, PROTECTED_STREAM, UNSUPPORTED_STREAM,
        BAD_PLAYLIST, NO_PROGRESS, FILE_CHANGED, STORAGE,
        /** yt-dlp gave up; the message says why. */
        EXTRACTOR
    }

    public final Reason reason;
    public final int httpStatus;

    public FetchException(Reason reason, String message) {
        this(reason, message, 0, null);
    }

    public FetchException(Reason reason, String message, int httpStatus, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.httpStatus = httpStatus;
    }

    static FetchException http(int code) {
        return new FetchException(Reason.HTTP_STATUS, "HTTP " + code, code, null);
    }
}
