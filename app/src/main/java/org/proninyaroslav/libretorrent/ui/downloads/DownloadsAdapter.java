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

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.download.HttpDownload;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadItem;
import org.proninyaroslav.libretorrent.databinding.ItemDownloadBinding;

class DownloadsAdapter extends ListAdapter<HttpDownloadItem, DownloadsAdapter.Holder> {
    interface Listener {
        void onClick(HttpDownloadItem item);

        void onToggle(HttpDownloadItem item);

        void onMenu(HttpDownloadItem item, View anchor);
    }

    private static final Object UPDATE = new Object();

    private final Listener listener;

    DownloadsAdapter(Listener listener) {
        super(new DiffUtil.ItemCallback<>() {
            @Override
            public boolean areItemsTheSame(@NonNull HttpDownloadItem a, @NonNull HttpDownloadItem b) {
                return a.id.equals(b.id);
            }

            @Override
            public boolean areContentsTheSame(@NonNull HttpDownloadItem a, @NonNull HttpDownloadItem b) {
                return a.sameContent(b);
            }

            @Override
            public Object getChangePayload(@NonNull HttpDownloadItem a, @NonNull HttpDownloadItem b) {
                // Updates the row in place instead of cross-fading it several times a second
                return UPDATE;
            }
        });
        this.listener = listener;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemDownloadBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(getItem(position));
    }

    class Holder extends RecyclerView.ViewHolder {
        private final ItemDownloadBinding binding;
        private HttpDownloadItem item;

        Holder(ItemDownloadBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.getRoot().setOnClickListener(v -> listener.onClick(item));
            binding.getRoot().setOnLongClickListener(v -> {
                listener.onMenu(item, binding.menu);
                return true;
            });
            binding.toggle.setOnClickListener(v -> listener.onToggle(item));
            binding.menu.setOnClickListener(v -> listener.onMenu(item, v));
        }

        void bind(HttpDownloadItem item) {
            this.item = item;
            var context = itemView.getContext();
            boolean finished = item.state == HttpDownload.State.FINISHED;
            boolean failed = item.state == HttpDownload.State.FAILED;
            binding.name.setText(item.name);
            binding.status.setText(DownloadText.status(context, item));
            binding.bar.setVisibility(finished ? View.GONE : View.VISIBLE);
            binding.bar.setSpans(item.spans, failed);
            if (item.state == HttpDownload.State.RUNNING && item.done > 0) {
                var speed = DownloadText.speed(context, item.speed);
                binding.speed.setText(context.getString(R.string.http_number_unit, speed[0], speed[1]));
                binding.speed.setVisibility(View.VISIBLE);
            } else {
                binding.speed.setVisibility(View.GONE);
            }
            binding.toggle.setVisibility(finished ? View.GONE : View.VISIBLE);
            boolean active = item.isActive();
            binding.toggle.setIconResource(active ? R.drawable.ic_pause_24px
                    : failed ? R.drawable.ic_refresh_24px : R.drawable.ic_play_arrow_24px);
            binding.toggle.setContentDescription(context.getString(
                    active ? R.string.pause_torrent : failed ? R.string.http_retry : R.string.resume_torrent));
        }
    }
}
