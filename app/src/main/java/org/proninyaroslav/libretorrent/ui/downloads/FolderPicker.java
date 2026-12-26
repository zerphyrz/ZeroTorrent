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

package org.proninyaroslav.libretorrent.ui.downloads;

import android.app.Activity;
import android.os.Environment;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.fetch.FileNames;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Lets the user tap through the folders of the device. The picker of the system can't be used,
 * because it doesn't allow the download folder and others.
 */
public final class FolderPicker {
    private final Activity activity;
    private final Consumer<String> onChosen;
    private final List<File> volumes;
    private final List<File> targets = new ArrayList<>();
    private final ArrayAdapter<String> names;
    private final AlertDialog dialog;
    /** Null for the list of storage volumes. */
    @Nullable
    private File folder;

    private FolderPicker(Activity activity, String start, Consumer<String> onChosen) {
        this.activity = activity;
        this.onChosen = onChosen;
        volumes = volumes(activity);
        names = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1);
        dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.http_folder)
                .setAdapter(names, null)
                .setPositiveButton(R.string.http_folder_use, (d, w) -> onChosen.accept(folder.getPath()))
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.show();
        // Otherwise, a tap would close the dialog
        dialog.getListView().setOnItemClickListener((parent, v, position, id) -> {
            if (folder != null && position == 0) {
                askForName();
            } else {
                open(targets.get(position));
            }
        });

        var first = new File(start);
        while (first != null && !(first.isDirectory() && volumeOf(first) != null)) {
            first = first.getParentFile();
        }
        open(first != null ? first : volumes.get(0));
    }

    /** @return to be dismissed with the activity */
    @NonNull
    public static AlertDialog show(@NonNull Activity activity, @NonNull String start,
                                   @NonNull Consumer<String> onChosen) {
        return new FolderPicker(activity, start, onChosen).dialog;
    }

    /** The internal storage and memory cards. */
    private static List<File> volumes(Activity activity) {
        var result = new ArrayList<File>();
        result.add(Environment.getExternalStorageDirectory());
        for (var dir : activity.getExternalFilesDirs(null)) {
            int end = dir == null ? -1 : dir.getPath().indexOf("/Android/");
            if (end > 0) {
                var volume = new File(dir.getPath().substring(0, end));
                if (!result.contains(volume)) {
                    result.add(volume);
                }
            }
        }
        return result;
    }

    @Nullable
    private File volumeOf(File file) {
        for (var volume : volumes) {
            if (file.equals(volume) || file.getPath().startsWith(volume.getPath() + "/")) {
                return volume;
            }
        }
        return null;
    }

    private void open(@Nullable File target) {
        folder = target;
        targets.clear();
        names.clear();
        if (target == null) {
            for (var volume : volumes) {
                targets.add(volume);
                names.add(volume.getPath());
            }
        } else {
            targets.add(null);
            names.add(activity.getString(R.string.http_folder_new));
            if (!volumes.contains(target)) {
                targets.add(target.getParentFile());
                names.add(activity.getString(R.string.http_folder_up));
            } else if (volumes.size() > 1) {
                targets.add(null);
                names.add(activity.getString(R.string.http_folder_up));
            }
            var children = target.listFiles(f -> f.isDirectory() && !f.isHidden());
            if (children != null) {
                Arrays.sort(children, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (var child : children) {
                    targets.add(child);
                    names.add(child.getName());
                }
            }
        }
        dialog.setTitle(target == null ? activity.getString(R.string.http_folder) : target.getPath());
        dialog.getListView().setSelection(0);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(target != null);
    }

    private void askForName() {
        var input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setSingleLine();
        var frame = new FrameLayout(activity);
        int margin = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        frame.setPadding(margin, margin / 2, margin, 0);
        frame.addView(input);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.http_folder_new_title)
                .setView(frame)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    var name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        return;
                    }
                    var created = new File(folder, FileNames.sanitize(name));
                    if (created.isDirectory() || created.mkdir()) {
                        open(created);
                    } else {
                        Toast.makeText(activity, R.string.http_folder_failed, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
        input.requestFocus();
    }
}
