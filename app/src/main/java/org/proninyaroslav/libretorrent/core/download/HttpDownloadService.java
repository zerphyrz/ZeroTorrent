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

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.text.format.Formatter;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.Observer;

import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.ui.TorrentNotifier;

import java.util.List;

/** Keeps the process alive while there is something to download. */
public class HttpDownloadService extends android.app.Service {
    private static final String TAG = HttpDownloadService.class.getSimpleName();
    private static final int NOTIFICATION_ID = 0x5a54;
    private static final String ACTION_PAUSE_ALL = "zerotor.action.PAUSE_ALL";

    private HttpDownloadManager manager;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private boolean started;
    private int lastStartId;
    private final Observer<List<HttpDownloadItem>> observer = this::onItems;

    static void start(@NonNull Context context) {
        try {
            ContextCompat.startForegroundService(context, new Intent(context, HttpDownloadService.class));
        } catch (IllegalStateException e) {
            // Not allowed from the background; the download runs for as long as the process does
            Log.w(TAG, "Unable to start in the background", e);
        }
    }

    static void notifyFinished(@NonNull Context context, @NonNull String id, @NonNull String name) {
        var notification = new NotificationCompat.Builder(context, TorrentNotifier.FINISH_NOTIFY_CHAN_ID)
                .setSmallIcon(R.drawable.ic_app_notification)
                .setContentTitle(name)
                .setContentText(context.getString(R.string.http_state_finished))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build();
        var nm = (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
        nm.notify(id, NOTIFICATION_ID, notification);
    }

    private static PendingIntent openApp(Context context) {
        var intent = new Intent(context, MainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onCreate() {
        super.onCreate();

        // First of all, because the system only waits a few seconds for it
        show(getString(R.string.http_notify_preparing), null, 0, true);
        manager = HttpDownloadManager.getInstance(this);
        var pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZeroTor:download");
        wakeLock.setReferenceCounted(false);
        var wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ZeroTor:download");
        wifiLock.setReferenceCounted(false);
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        lastStartId = startId;
        show(getString(R.string.http_notify_preparing), null, 0, true);
        if (intent == null) {
            // Restarted by the system
            manager.restore();
        } else if (ACTION_PAUSE_ALL.equals(intent.getAction())) {
            manager.pauseAll();
        }
        if (!started) {
            started = true;
            manager.observe().observeForever(observer);
        }
        return START_STICKY;
    }

    private void onItems(List<HttpDownloadItem> items) {
        int running = 0;
        int active = 0;
        long done = 0;
        long total = 0;
        double speed = 0;
        HttpDownloadItem last = null;
        for (var item : items) {
            active += item.isActive() ? 1 : 0;
            if (item.state == HttpDownload.State.RUNNING) {
                running++;
                last = item;
                speed += item.speed;
                if (item.total > 0) {
                    done += item.done;
                    total += item.total;
                }
            }
        }
        if (active == 0) {
            // The list may be older than the queue
            if (!manager.hasActive()) {
                stop();
            }
            return;
        }
        setAwake(running > 0);
        if (running == 0) {
            // No bar: a moving one would keep the device busy while nothing happens
            show(getString(R.string.http_state_waiting), null, -1, false);
            return;
        }
        var title = running == 1 ? last.name
                : getResources().getQuantityString(R.plurals.http_downloading, running, running);
        var text = getString(R.string.http_speed, Formatter.formatShortFileSize(this, (long) speed));
        show(title, text, total > 0 ? (int) (done * 100 / total) : 0, total <= 0);
    }

    private void setAwake(boolean awake) {
        if (awake) {
            if (!wakeLock.isHeld()) {
                wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
            if (!wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } else {
            if (wakeLock.isHeld()) {
                wakeLock.release();
            }
            if (wifiLock.isHeld()) {
                wifiLock.release();
            }
        }
    }

    private void show(String title, @Nullable String text, int percent, boolean indeterminate) {
        var pause = PendingIntent.getService(this, 1,
                new Intent(this, HttpDownloadService.class).setAction(ACTION_PAUSE_ALL),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, TorrentNotifier.FOREGROUND_NOTIFY_CHAN_ID)
                .setSmallIcon(R.drawable.ic_app_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(percent < 0 ? 0 : 100, Math.max(0, percent), indeterminate)
                .setContentIntent(openApp(this))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .addAction(R.drawable.ic_pause_24px, getString(R.string.pause_all), pause)
                .build();
        int type = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
        } catch (IllegalStateException e) {
            Log.w(TAG, "Unable to go to the foreground", e);
        }
    }

    private void stop() {
        manager.observe().removeObserver(observer);
        started = false;
        setAwake(false);
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        // Does nothing if another start is on its way: stopping then would crash the app
        stopSelf(lastStartId);
    }

    @Override
    public void onDestroy() {
        manager.observe().removeObserver(observer);
        setAwake(false);
        super.onDestroy();
    }

    @Nullable
    @Override
    public android.os.IBinder onBind(Intent intent) {
        return null;
    }
}
