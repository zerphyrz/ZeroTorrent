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

package org.proninyaroslav.libretorrent.ui.settings.pages;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;

import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadPrefs;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.video.YtDlp;
import org.proninyaroslav.libretorrent.ui.NavBarFragmentDirections;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerConfig;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerFragment;
import org.proninyaroslav.libretorrent.ui.settings.CustomPreferenceFragment;

import java.io.IOException;

public class DownloaderSettingsFragment extends CustomPreferenceFragment {
    private static final String KEY_CHOOSE_FOLDER_REQUEST =
            DownloaderSettingsFragment.class.getSimpleName() + "_choose_folder";

    private MainActivity activity;
    private HttpDownloadPrefs prefs;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (context instanceof MainActivity a) {
            activity = a;
        }
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.pref_downloader, rootKey);

        prefs = new HttpDownloadPrefs(requireContext());
        Preference folder = findPreference(getString(R.string.pref_key_http_folder));
        if (folder != null) {
            folder.setSummary(prefs.folder());
            folder.setOnPreferenceClickListener(p -> {
                var config = new FileManagerConfig(prefs.folder(), null, FileManagerConfig.Mode.DIR_CHOOSER);
                activity.getRootNavController().navigate(
                        NavBarFragmentDirections.actionOpenDirectoryDialog(config, KEY_CHOOSE_FOLDER_REQUEST));
                return true;
            });
        }
        Preference update = findPreference(getString(R.string.pref_key_video_update));
        if (update != null) {
            var version = YtDlp.version(requireContext());
            update.setSummary(version == null ? getString(R.string.pref_video_version_included)
                    : getString(R.string.pref_video_version, version));
            update.setOnPreferenceClickListener(p -> {
                updateYtDlp(p);
                return true;
            });
        }
    }

    private void updateYtDlp(Preference preference) {
        var app = requireContext().getApplicationContext();
        preference.setEnabled(false);
        preference.setSummary(R.string.pref_video_updating);
        new Thread(() -> {
            String text;
            try {
                text = app.getString(YtDlp.update(app) ? R.string.pref_video_updated : R.string.pref_video_up_to_date);
            } catch (IOException e) {
                text = app.getString(R.string.pref_video_update_failed, e.getMessage());
            }
            var result = text;
            new Handler(Looper.getMainLooper()).post(() -> {
                preference.setEnabled(true);
                preference.setSummary(result);
            });
        }).start();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (activity == null) {
            activity = (MainActivity) requireActivity();
        }
        binding.appBar.setTitle(R.string.http_downloads);

        var navBar = activity.findNavBarFragment(this);
        if (navBar == null) {
            return;
        }
        navBar.getParentFragmentManager().setFragmentResultListener(KEY_CHOOSE_FOLDER_REQUEST, this, (key, bundle) -> {
            FileManagerFragment.Result result = bundle.getParcelable(FileManagerFragment.KEY_RESULT);
            if (result == null || result.uri() == null) {
                return;
            }
            if (!Utils.isFileSystemPath(result.uri()) || result.uri().getPath() == null) {
                Snackbar.make(view, R.string.error_select_folder, Snackbar.LENGTH_SHORT).show();
                return;
            }
            prefs.folder(result.uri().getPath());
            Preference folder = findPreference(getString(R.string.pref_key_http_folder));
            if (folder != null) {
                folder.setSummary(prefs.folder());
            }
        });
    }
}
