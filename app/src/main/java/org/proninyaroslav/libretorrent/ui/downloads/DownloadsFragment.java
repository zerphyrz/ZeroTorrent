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

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.download.HttpDownload;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadItem;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadManager;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.utils.WindowInsetsSide;
import org.proninyaroslav.libretorrent.databinding.FragmentDownloadsBinding;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class DownloadsFragment extends Fragment implements DownloadsAdapter.Listener {
    private FragmentDownloadsBinding binding;
    private HttpDownloadManager manager;
    private DownloadsAdapter adapter;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentDownloadsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // Without a bottom bar the list reaches down to the system bar
        Utils.applyWindowInsets(binding.content, WindowInsetsSide.TOP | WindowInsetsSide.RIGHT
                | (Utils.isLargeScreenDevice(requireContext()) ? WindowInsetsSide.BOTTOM : 0));

        manager = HttpDownloadManager.getInstance(requireContext());
        adapter = new DownloadsAdapter(this);
        binding.list.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.list.setAdapter(adapter);

        binding.addLink.setOnClickListener(v ->
                startActivity(new Intent(requireContext(), DownloaderActivity.class)));
        binding.toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.pause_all) {
                manager.pauseAll();
            } else if (id == R.id.resume_all) {
                manager.resumeAll();
            } else if (id == R.id.remove_finished) {
                manager.removeFinished();
            }
            return true;
        });

        manager.observe().observe(getViewLifecycleOwner(), this::show);
        // After the first frame, so that a slow start of the app doesn't delay the service
        view.post(manager::restore);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private void show(List<HttpDownloadItem> items) {
        adapter.submitList(items);
        binding.empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);

        var rings = new ArrayList<float[]>();
        double speed = 0;
        int connections = 0;
        int running = 0;
        int waiting = 0;
        boolean shielded = false;
        for (var item : items) {
            if (item.state == HttpDownload.State.RUNNING) {
                running++;
                speed += item.speed;
                connections += item.connections;
                shielded |= item.shielded;
                if (rings.size() < RingsView.RINGS) {
                    rings.add(item.spans);
                }
            } else if (item.isActive()) {
                waiting++;
            }
        }
        binding.rings.setRings(rings);
        boolean busy = running > 0;
        binding.speed.setVisibility(busy ? View.VISIBLE : View.GONE);
        binding.speedUnit.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (busy) {
            var text = DownloadText.speed(requireContext(), speed);
            binding.speed.setText(text[0]);
            binding.speedUnit.setText(text[1]);
            binding.summary.setText(getResources().getQuantityString(
                    shielded ? R.plurals.http_connections_shielded : R.plurals.http_connections,
                    connections, connections));
        } else {
            binding.summary.setText(waiting > 0 ? R.string.http_state_waiting : R.string.http_idle);
        }
    }

    @Override
    public void onClick(HttpDownloadItem item) {
        switch (item.state) {
            case FINISHED -> send(item, Intent.ACTION_VIEW);
            case FAILED, PAUSED -> manager.resume(item.id);
            default -> {
            }
        }
    }

    @Override
    public void onToggle(HttpDownloadItem item) {
        if (item.isActive()) {
            manager.pause(item.id);
        } else {
            manager.resume(item.id);
        }
    }

    @Override
    public void onMenu(HttpDownloadItem item, View anchor) {
        var popup = new PopupMenu(requireContext(), anchor);
        popup.inflate(R.menu.download_item);
        boolean finished = item.state == HttpDownload.State.FINISHED;
        popup.getMenu().findItem(R.id.share_file).setVisible(finished);
        popup.getMenu().findItem(R.id.delete_file).setVisible(finished);
        popup.setOnMenuItemClickListener(menuItem -> {
            int id = menuItem.getItemId();
            if (id == R.id.share_file) {
                send(item, Intent.ACTION_SEND);
            } else if (id == R.id.copy_link) {
                var clipboard = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText(item.name, item.url));
            } else if (id == R.id.delete_file) {
                confirm(R.string.http_delete_file_question, R.string.delete, () -> manager.remove(item.id, true));
            } else if (id == R.id.remove) {
                if (finished) {
                    manager.remove(item.id, false);
                } else {
                    confirm(R.string.http_remove_question, R.string.http_remove, () -> manager.remove(item.id, false));
                }
            }
            return true;
        });
        popup.show();
    }

    private void confirm(int message, int button, Runnable action) {
        new MaterialAlertDialogBuilder(requireContext())
                .setMessage(message)
                .setPositiveButton(button, (d, w) -> action.run())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void send(HttpDownloadItem item, String action) {
        var file = new File(item.path);
        if (!file.isFile()) {
            Snackbar.make(binding.getRoot(), R.string.http_file_missing, Snackbar.LENGTH_LONG).show();
            return;
        }
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(requireContext(), requireContext().getPackageName() + ".provider", file);
        } catch (IllegalArgumentException e) {
            Snackbar.make(binding.getRoot(), R.string.http_no_app, Snackbar.LENGTH_LONG).show();
            return;
        }
        int dot = item.name.lastIndexOf('.');
        var type = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(item.name.substring(dot + 1).toLowerCase(Locale.ROOT));
        if (type == null) {
            type = "*/*";
        }
        var intent = new Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (Intent.ACTION_VIEW.equals(action)) {
            intent.setDataAndType(uri, type);
        } else {
            intent.setType(type).putExtra(Intent.EXTRA_STREAM, uri);
            intent.setClipData(ClipData.newRawUri(null, uri));
        }
        try {
            startActivity(Intent.createChooser(intent, null));
        } catch (ActivityNotFoundException e) {
            Snackbar.make(binding.getRoot(), R.string.http_no_app, Snackbar.LENGTH_LONG).show();
        }
    }
}
