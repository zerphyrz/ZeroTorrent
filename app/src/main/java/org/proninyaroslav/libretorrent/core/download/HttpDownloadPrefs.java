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

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.system.SystemFacadeHelper;

public class HttpDownloadPrefs {
    private static final int DEFAULT_PARALLEL = 3;

    private final Context context;
    private final SharedPreferences pref;

    public HttpDownloadPrefs(@NonNull Context context) {
        this.context = context;
        pref = PreferenceManager.getDefaultSharedPreferences(context);
    }

    private int number(int key, int def) {
        try {
            return Integer.parseInt(pref.getString(context.getString(key), Integer.toString(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public int connections() {
        return number(R.string.pref_key_http_connections, FetchConfig.DEFAULT_MAX_CONNECTIONS);
    }

    public int parallelDownloads() {
        return number(R.string.pref_key_http_parallel, DEFAULT_PARALLEL);
    }

    public FetchConfig.Shield shield() {
        try {
            return FetchConfig.Shield.valueOf(pref.getString(
                    context.getString(R.string.pref_key_http_shield), FetchConfig.Shield.AUTO.name()));
        } catch (IllegalArgumentException e) {
            return FetchConfig.Shield.AUTO;
        }
    }

    @NonNull
    public String folder() {
        var folder = pref.getString(context.getString(R.string.pref_key_http_folder), null);
        return folder != null ? folder
                : SystemFacadeHelper.getFileSystemFacade(context).getDefaultDownloadPath();
    }

    public void folder(@NonNull String path) {
        pref.edit().putString(context.getString(R.string.pref_key_http_folder), path).apply();
    }

    public boolean startAniyomiAtOnce() {
        return pref.getBoolean(context.getString(R.string.pref_key_http_aniyomi), true);
    }
}
