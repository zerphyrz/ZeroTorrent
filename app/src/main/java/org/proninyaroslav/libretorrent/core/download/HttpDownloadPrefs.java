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
import android.os.Build;
import android.os.Environment;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.system.SystemFacadeHelper;

public class HttpDownloadPrefs {
    private static final int DEFAULT_PARALLEL = 3;
    private static final String KEY_AUDIO_FOLDER = "http_folder_audio";
    private static final String KEY_VIDEO_AUDIO_ONLY = "video_audio_only";
    private static final String KEY_VIDEO_HEIGHT = "video_height";
    private static final String KEY_VIDEO_AUDIO_FORMAT = "video_audio_format";
    private static final String KEY_VIDEO_METADATA = "video_metadata";
    private static final String KEY_VIDEO_COOKIES = "video_cookies";
    private static final String KEY_VIDEO_SUBTITLES = "video_subtitles";
    private static final String KEY_VIDEO_SPONSORS = "video_sponsors";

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

    /** Sound has a folder of its own, and each is remembered. */
    @NonNull
    public String folder(boolean audio) {
        if (!audio) {
            return folder();
        }
        var folder = pref.getString(KEY_AUDIO_FOLDER, null);
        if (folder != null) {
            return folder;
        }
        // Without that access, the system only lets certain files into the music folder
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager() ? folder()
                : Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC).getPath();
    }

    public void folder(boolean audio, @NonNull String path) {
        if (audio) {
            pref.edit().putString(KEY_AUDIO_FOLDER, path).apply();
        } else {
            folder(path);
        }
    }

    private String text(int key, String def) {
        return pref.getString(context.getString(key), def);
    }

    public boolean videoMkv() {
        return "MKV".equals(text(R.string.pref_key_video_container, "MP4"));
    }

    /** Comma-separated codes; the language of the device and English by default. */
    @NonNull
    public String videoSubtitleLanguages() {
        var languages = text(R.string.pref_key_video_sub_langs, "").trim();
        if (!languages.isEmpty()) {
            return languages;
        }
        var own = java.util.Locale.getDefault().getLanguage();
        var english = "en,en-[A-Z]{2}";
        return own.isEmpty() || own.equals("en") ? english : own + "," + own + "-[A-Z]{2}," + english;
    }

    public String videoExtraArguments() {
        return text(R.string.pref_key_video_extra_args, "");
    }

    public boolean videoAudioOnly() {
        return pref.getBoolean(KEY_VIDEO_AUDIO_ONLY, false);
    }

    public void videoAudioOnly(boolean audioOnly) {
        pref.edit().putBoolean(KEY_VIDEO_AUDIO_ONLY, audioOnly).apply();
    }

    /** 0 for the best quality. */
    public int videoHeight() {
        return pref.getInt(KEY_VIDEO_HEIGHT, 0);
    }

    public String videoAudioFormat() {
        return pref.getString(KEY_VIDEO_AUDIO_FORMAT, "ORIGINAL");
    }

    public boolean videoMetadata() {
        return pref.getBoolean(KEY_VIDEO_METADATA, true);
    }

    /** Whether to use the sign-in from the browser. */
    public boolean videoCookies() {
        return pref.getBoolean(KEY_VIDEO_COOKIES, true);
    }

    public void videoCookies(boolean use) {
        pref.edit().putBoolean(KEY_VIDEO_COOKIES, use).apply();
    }

    public boolean videoSubtitles() {
        return pref.getBoolean(KEY_VIDEO_SUBTITLES, false);
    }

    public boolean videoRemoveSponsors() {
        return pref.getBoolean(KEY_VIDEO_SPONSORS, false);
    }

    /**
     * Keeps the choice for the next video.
     *
     * @param height      -1 to leave it as it is
     * @param audioFormat null to leave it as it is
     */
    public void rememberVideo(boolean audioOnly, int height, String audioFormat, boolean metadata,
                              boolean subtitles, boolean removeSponsors) {
        var edit = pref.edit()
                .putBoolean(KEY_VIDEO_AUDIO_ONLY, audioOnly)
                .putBoolean(KEY_VIDEO_METADATA, metadata)
                .putBoolean(KEY_VIDEO_SUBTITLES, subtitles)
                .putBoolean(KEY_VIDEO_SPONSORS, removeSponsors);
        if (audioOnly && audioFormat != null) {
            edit.putString(KEY_VIDEO_AUDIO_FORMAT, audioFormat);
        } else if (!audioOnly && height >= 0) {
            edit.putInt(KEY_VIDEO_HEIGHT, height);
        }
        edit.apply();
    }

    public boolean startAniyomiAtOnce() {
        return pref.getBoolean(context.getString(R.string.pref_key_http_aniyomi), true);
    }
}
