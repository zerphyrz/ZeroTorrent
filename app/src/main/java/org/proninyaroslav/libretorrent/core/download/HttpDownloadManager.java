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
import android.media.MediaScannerConnection;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.AtomicFile;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import org.proninyaroslav.libretorrent.core.fetch.DownloadTask;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.FetchException;
import org.proninyaroslav.libretorrent.core.fetch.FetchRequest;
import org.proninyaroslav.libretorrent.core.fetch.Fetcher;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.video.VideoTask;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** The queue of HTTP downloads. */
public class HttpDownloadManager {
    private static final String TAG = HttpDownloadManager.class.getSimpleName();
    private static final int MAX_RETRIES = 8;
    private static final long PUBLISH_MS = 400;

    private static volatile HttpDownloadManager INSTANCE;

    private final Context context;
    private final HttpDownloadPrefs prefs;
    private final FetchConfig config = new FetchConfig();
    private final HttpStack stack = new HttpStack(config);
    private final Gson gson = new Gson();
    private final AtomicFile store;
    private final File workRoot;
    private final Map<String, HttpDownload> items = new LinkedHashMap<>();
    private final Map<String, Job> jobs = new HashMap<>();
    private final Map<String, Integer> retries = new HashMap<>();
    private final MutableLiveData<List<HttpDownloadItem>> live;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        var t = new Thread(r, "http-downloads");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> ticker;

    private final class Job extends Thread {
        final HttpDownload download;
        final DownloadTask task;

        Job(HttpDownload d) {
            super("http-download");
            download = d;
            task = d.video == null
                    ? new Fetcher(stack, config, request(d))
                    : new VideoTask(context, stack, config, d.video, d.url, d.id, d.fileName,
                    new File(d.dir), workDir(d.id));
        }

        @Override
        public void run() {
            File result = null;
            Exception error = null;
            try {
                if (download.fromAniyomi) {
                    AniyomiHandoff.awaitFolder(new File(download.dir));
                }
                result = task.run();
            } catch (IOException | RuntimeException e) {
                error = e;
            } catch (InterruptedException e) {
                // Cancelled while waiting
            }
            onJobEnd(this, result, error);
        }

        void cancel() {
            task.cancel();
            interrupt();
        }
    }

    public static HttpDownloadManager getInstance(@NonNull Context context) {
        if (INSTANCE == null) {
            synchronized (HttpDownloadManager.class) {
                if (INSTANCE == null) {
                    INSTANCE = new HttpDownloadManager(context.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private HttpDownloadManager(Context context) {
        this.context = context;
        prefs = new HttpDownloadPrefs(context);
        // Headers may contain session cookies, so they are kept out of backups
        store = new AtomicFile(new File(context.getNoBackupFilesDir(), "http_downloads.json"));
        workRoot = new File(context.getNoBackupFilesDir(), "http_downloads");
        load();
        // Observers must never see an empty list first: the service would stop at once
        live = new MutableLiveData<>(snapshot());

        var cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                executor.execute(() -> {
                    stack.onNetworkChanged();
                    onNetwork();
                });
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
                executor.execute(HttpDownloadManager.this::onNetwork);
            }
        });
    }

    @NonNull
    public LiveData<List<HttpDownloadItem>> observe() {
        return live;
    }

    public synchronized void add(@NonNull HttpDownload d) {
        addAll(List.of(d));
    }

    public synchronized void addAll(@NonNull List<HttpDownload> downloads) {
        for (var d : downloads) {
            items.put(d.id, d);
        }
        changed();
        HttpDownloadService.start(context);
    }

    /** Continues what was running when the process ended. */
    public synchronized void restore() {
        if (hasActive()) {
            schedule();
            HttpDownloadService.start(context);
        }
    }

    public synchronized void pause(@NonNull String id) {
        var d = items.get(id);
        if (d == null || d.state == HttpDownload.State.FINISHED || d.state == HttpDownload.State.FAILED) {
            return;
        }
        d.state = HttpDownload.State.PAUSED;
        d.error = null;
        cancelJob(d);
        changed();
    }

    public synchronized void resume(@NonNull String id) {
        var d = items.get(id);
        if (d == null || d.state == HttpDownload.State.FINISHED || d.state == HttpDownload.State.RUNNING) {
            return;
        }
        d.state = HttpDownload.State.QUEUED;
        d.error = null;
        retries.remove(id);
        changed();
        HttpDownloadService.start(context);
    }

    public synchronized void pauseAll() {
        for (var d : new ArrayList<>(items.values())) {
            pause(d.id);
        }
    }

    public synchronized void resumeAll() {
        for (var d : new ArrayList<>(items.values())) {
            if (d.state == HttpDownload.State.PAUSED || d.state == HttpDownload.State.FAILED) {
                resume(d.id);
            }
        }
    }

    /** @param withFile also delete the finished file; unfinished ones are always deleted */
    public synchronized void remove(@NonNull String id, boolean withFile) {
        var d = items.remove(id);
        if (d == null) {
            return;
        }
        retries.remove(id);
        if (jobs.containsKey(id)) {
            // onJobEnd cleans up
            cancelJob(d);
        } else {
            executor.execute(() -> {
                discard(d);
                if (withFile && d.path != null && new File(d.path).delete()) {
                    MediaScannerConnection.scanFile(context, new String[]{d.path}, null, null);
                }
            });
        }
        changed();
    }

    public synchronized void removeFinished() {
        for (var d : new ArrayList<>(items.values())) {
            if (d.state == HttpDownload.State.FINISHED) {
                remove(d.id, false);
            }
        }
    }

    private FetchRequest request(HttpDownload d) {
        return new FetchRequest(d.url, d.headers, new File(d.dir), d.fileName, workDir(d.id));
    }

    /** Private files of a download that isn't finished. */
    @NonNull
    public File workDir(@NonNull String id) {
        return new File(workRoot, id);
    }

    private void discard(HttpDownload d) {
        if (d.video == null) {
            Fetcher.discard(request(d));
        } else {
            VideoTask.discard(new File(d.dir), workDir(d.id), d.id);
        }
    }

    private void cancelJob(HttpDownload d) {
        var job = jobs.get(d.id);
        if (job != null) {
            remember(d, job);
            job.cancel();
        }
    }

    private static void remember(HttpDownload d, Job job) {
        var p = job.task.progress();
        if (p != null) {
            d.done = p.done;
            d.total = p.total;
        }
    }

    private synchronized void changed() {
        schedule();
        save();
        publish();
    }

    private synchronized void schedule() {
        config.maxConnections = prefs.connections();
        config.shield = prefs.shield();
        boolean allowed = Utils.isNetworkTypeAllowed(context);
        int limit = prefs.parallelDownloads();
        for (var d : items.values()) {
            if (d.state != HttpDownload.State.QUEUED) {
                continue;
            }
            if (!allowed) {
                d.state = HttpDownload.State.WAITING;
                d.error = HttpDownload.ERROR_METERED;
            } else if (jobs.size() < limit && !jobs.containsKey(d.id)) {
                d.state = HttpDownload.State.RUNNING;
                d.error = null;
                var job = new Job(d);
                jobs.put(d.id, job);
                job.start();
            }
        }
        if (jobs.isEmpty() && ticker != null) {
            ticker.cancel(false);
            ticker = null;
        } else if (!jobs.isEmpty() && ticker == null) {
            ticker = executor.scheduleWithFixedDelay(this::publish, PUBLISH_MS, PUBLISH_MS, TimeUnit.MILLISECONDS);
        }
    }

    private synchronized void onNetwork() {
        boolean allowed = Utils.isNetworkTypeAllowed(context);
        boolean changed = false;
        for (var d : items.values()) {
            if (allowed && d.state == HttpDownload.State.WAITING) {
                d.state = HttpDownload.State.QUEUED;
                changed = true;
            } else if (!allowed && d.state == HttpDownload.State.RUNNING) {
                d.state = HttpDownload.State.WAITING;
                d.error = HttpDownload.ERROR_METERED;
                cancelJob(d);
                changed = true;
            }
        }
        if (changed) {
            changed();
        }
    }

    private void onJobEnd(Job job, File result, Exception error) {
        var d = job.download;
        if (error != null) {
            Log.w(TAG, "Download failed", error);
        }
        boolean finished = false;
        synchronized (this) {
            jobs.remove(d.id);
            remember(d, job);
            if (items.get(d.id) != d) {
                if (result != null) {
                    // Removed in the very moment it finished
                    result.delete();
                }
                discard(d);
            } else if (result != null) {
                d.state = HttpDownload.State.FINISHED;
                d.error = null;
                d.path = result.getPath();
                d.fileName = result.getName();
                d.done = d.total = result.length();
                retries.remove(d.id);
                finished = true;
            } else if (error != null && d.state == HttpDownload.State.RUNNING) {
                onError(d, error);
            }
            changed();
        }
        if (finished) {
            MediaScannerConnection.scanFile(context, new String[]{d.path}, null, null);
            HttpDownloadService.notifyFinished(context, d.id, d.fileName);
        }
    }

    private void onError(HttpDownload d, Exception error) {
        d.errorDetail = error.getMessage();
        boolean temporary = true;
        d.error = HttpDownload.ERROR_NETWORK;
        if (error instanceof FetchException e) {
            d.error = e.reason.name();
            temporary = e.reason == FetchException.Reason.NO_PROGRESS
                    || e.httpStatus == 429 || e.httpStatus >= 500;
        }
        int attempt = retries.merge(d.id, 1, Integer::sum);
        if (!temporary || error instanceof RuntimeException || attempt > MAX_RETRIES) {
            d.state = HttpDownload.State.FAILED;
            return;
        }
        d.state = HttpDownload.State.WAITING;
        executor.schedule(() -> retry(d), Math.min(120, 3L << attempt), TimeUnit.SECONDS);
    }

    private synchronized void retry(HttpDownload d) {
        if (items.get(d.id) == d && d.state == HttpDownload.State.WAITING) {
            d.state = HttpDownload.State.QUEUED;
            changed();
        }
    }

    private synchronized void publish() {
        live.postValue(snapshot());
    }

    synchronized boolean hasActive() {
        for (var d : items.values()) {
            if (d.state == HttpDownload.State.QUEUED || d.state == HttpDownload.State.WAITING
                    || d.state == HttpDownload.State.RUNNING) {
                return true;
            }
        }
        return false;
    }

    private List<HttpDownloadItem> snapshot() {
        var list = new ArrayList<HttpDownloadItem>(items.size());
        for (var d : items.values()) {
            var job = jobs.get(d.id);
            list.add(0, new HttpDownloadItem(d, job == null ? null : job.task.progress()));
        }
        return list;
    }

    private void load() {
        try {
            var text = new String(store.readFully(), StandardCharsets.UTF_8);
            var saved = gson.fromJson(text, HttpDownload[].class);
            if (saved == null) {
                return;
            }
            for (var d : saved) {
                if (d == null || d.id == null || d.url == null || d.dir == null || d.state == null) {
                    continue;
                }
                if (d.state == HttpDownload.State.RUNNING) {
                    d.state = HttpDownload.State.QUEUED;
                }
                items.put(d.id, d);
            }
        } catch (IOException e) {
            // Nothing was saved yet
        } catch (JsonParseException e) {
            Log.e(TAG, "Unable to read the list of downloads", e);
        }
    }

    private void save() {
        var bytes = gson.toJson(items.values()).getBytes(StandardCharsets.UTF_8);
        executor.execute(() -> {
            FileOutputStream out = null;
            try {
                out = store.startWrite();
                out.write(bytes);
                store.finishWrite(out);
            } catch (IOException e) {
                Log.e(TAG, "Unable to save the list of downloads", e);
                if (out != null) {
                    store.failWrite(out);
                }
            }
        });
    }
}
