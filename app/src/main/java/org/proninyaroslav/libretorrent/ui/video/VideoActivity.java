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

package org.proninyaroslav.libretorrent.ui.video;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.JsonParseException;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.download.HttpDownload;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadManager;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadPrefs;
import org.proninyaroslav.libretorrent.core.fetch.FetchConfig;
import org.proninyaroslav.libretorrent.core.fetch.HttpStack;
import org.proninyaroslav.libretorrent.core.video.VideoInfo;
import org.proninyaroslav.libretorrent.core.video.VideoOptions;
import org.proninyaroslav.libretorrent.core.video.VideoPage;
import org.proninyaroslav.libretorrent.core.video.VideoTask;
import org.proninyaroslav.libretorrent.databinding.SheetVideoBinding;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** Shows what yt-dlp has found on a page and lets the user choose what to download. */
public class VideoActivity extends AppCompatActivity {
    /** The browser that the page was open in. Its cookies are used, too. */
    public static final String EXTRA_USER_AGENT = "user_agent";
    /** As in the Cookie header, if it was another browser than the one of this app. */
    public static final String EXTRA_COOKIES = "cookies";

    /** Survives a rotation, because finding the video takes a while. */
    public static class Model extends AndroidViewModel {
        final MutableLiveData<VideoInfo> info = new MutableLiveData<>();
        final MutableLiveData<String> error = new MutableLiveData<>();
        final MutableLiveData<String> status = new MutableLiveData<>();
        final MutableLiveData<Bitmap> thumbnail = new MutableLiveData<>();
        final String id = UUID.randomUUID().toString();
        final File workDir;
        String json;
        boolean accepted;
        boolean[] chosen;
        private VideoPage page;
        private Thread thread;

        public Model(@NonNull android.app.Application app) {
            super(app);
            workDir = HttpDownloadManager.getInstance(app).workDir(id);
        }

        void load(String url, @Nullable String cookies, @Nullable String userAgent) {
            cancel();
            info.setValue(null);
            error.setValue(null);
            chosen = null;
            var page = new VideoPage(getApplication(), url, userAgent, workDir);
            this.page = page;
            thread = new Thread(() -> {
                try {
                    page.cookies(cookies);
                    var text = page.load(status::postValue);
                    var result = VideoInfo.parse(text);
                    if (this.page != page) {
                        return;
                    }
                    json = text;
                    info.postValue(result);
                    if (result.thumbnail != null) {
                        thumbnail.postValue(image(result.thumbnail));
                    }
                } catch (InterruptedException e) {
                    // Closed
                } catch (IOException | JsonParseException e) {
                    if (this.page == page) {
                        error.postValue(e.getMessage() == null ? "" : e.getMessage());
                    }
                }
            }, "video-page");
            thread.start();
        }

        private void cancel() {
            if (page != null) {
                page.cancel();
                page = null;
                thread.interrupt();
            }
        }

        @Nullable
        private static Bitmap image(String url) {
            try (var response = new HttpStack(new FetchConfig()).open(
                    new Request.Builder().url(url).build(), call -> {
                    })) {
                if (!response.isSuccessful() || response.body() == null
                        || response.body().contentLength() > 5_000_000) {
                    return null;
                }
                var bytes = response.body().bytes();
                var options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                options.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, options.outWidth / 640)));
                options.inJustDecodeBounds = false;
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            } catch (IOException | IllegalArgumentException e) {
                return null;
            }
        }

        @Override
        protected void onCleared() {
            cancel();
            if (!accepted) {
                var files = workDir.listFiles();
                if (files != null) {
                    for (var file : files) {
                        file.delete();
                    }
                }
                workDir.delete();
            }
        }
    }

    private SheetVideoBinding binding;
    private BottomSheetDialog sheet;
    private Model model;
    private HttpDownloadPrefs prefs;
    private String url;
    private String userAgent;
    private String cookies;
    private ActivityResultLauncher<String> storagePermission;
    /** What the entries of the quality menu stand for. */
    private final List<VideoOptions> qualities = new ArrayList<>();
    private int quality;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        url = getIntent().getDataString();
        if (url == null || !URLUtil.isNetworkUrl(url)) {
            finish();
            return;
        }
        userAgent = getIntent().getStringExtra(EXTRA_USER_AGENT);
        cookies = getIntent().getStringExtra(EXTRA_COOKIES);
        if (cookies == null) {
            cookies = CookieManager.getInstance().getCookie(url);
        }
        prefs = new HttpDownloadPrefs(this);
        storagePermission = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                    if (granted) {
                        submit();
                    } else {
                        Toast.makeText(this, R.string.http_error_no_access, Toast.LENGTH_LONG).show();
                    }
                });
        model = new ViewModelProvider(this).get(Model.class);

        binding = SheetVideoBinding.inflate(getLayoutInflater());
        // Signing in is what makes the difference, and only the browser can tell which cookies matter
        binding.cookies.setVisibility(TextUtils.isEmpty(cookies) ? View.GONE : View.VISIBLE);
        if (savedInstanceState == null) {
            binding.cookies.setChecked(userAgent != null && !isYouTube(url));
            binding.metadata.setChecked(prefs.videoMetadata());
            binding.subtitles.setChecked(prefs.videoSubtitles());
            binding.sponsors.setChecked(prefs.videoRemoveSponsors());
            binding.kind.check(prefs.videoAudioOnly() ? R.id.kind_audio : R.id.kind_video);
        }
        binding.kind.addOnButtonCheckedListener((group, id, checked) -> {
            if (checked) {
                showQualities();
            }
        });
        binding.quality.setOnItemClickListener((parent, v, position, id) -> quality = position);
        binding.cookies.setOnCheckedChangeListener((v, checked) -> load());
        binding.retry.setOnClickListener(v -> load());
        binding.choose.setOnClickListener(v -> chooseEntries());
        binding.download.setOnClickListener(v -> submit());

        model.info.observe(this, info -> show());
        model.status.observe(this, binding.status::setText);
        model.error.observe(this, error -> show());
        model.thumbnail.observe(this, bitmap -> {
            binding.thumbnail.setImageBitmap(bitmap);
            binding.thumbnail.setVisibility(bitmap == null ? View.GONE : View.VISIBLE);
        });
        if (model.info.getValue() == null && model.error.getValue() == null && model.page == null) {
            load();
        }

        sheet = new BottomSheetDialog(this);
        sheet.setContentView(binding.getRoot());
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.setOnDismissListener(d -> finish());
        sheet.show();
    }

    @Override
    protected void onDestroy() {
        if (sheet != null) {
            sheet.setOnDismissListener(null);
            sheet.dismiss();
        }
        super.onDestroy();
    }

    /** Accounts that download a lot may get blocked there, so it takes a decision. */
    private static boolean isYouTube(String url) {
        var parsed = HttpUrl.parse(url);
        var site = parsed == null ? null : parsed.topPrivateDomain();
        return "youtube.com".equals(site) || "youtu.be".equals(site);
    }

    private boolean useCookies() {
        return !TextUtils.isEmpty(cookies) && binding.cookies.isChecked();
    }

    private String agent() {
        // Cookies are often tied to the browser that they were given to
        return useCookies() ? userAgent != null ? userAgent
                : android.webkit.WebSettings.getDefaultUserAgent(this) : null;
    }

    private void load() {
        model.load(url, useCookies() ? cookies : null, agent());
    }

    private void show() {
        var info = model.info.getValue();
        var error = model.error.getValue();
        boolean loading = info == null && error == null;
        binding.loading.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.status.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.error.setVisibility(error != null ? View.VISIBLE : View.GONE);
        binding.retry.setVisibility(error != null ? View.VISIBLE : View.GONE);
        binding.error.setText(TextUtils.isEmpty(error) ? getString(R.string.video_error) : error);
        binding.options.setVisibility(info != null ? View.VISIBLE : View.GONE);
        binding.download.setVisibility(info != null ? View.VISIBLE : View.GONE);
        binding.title.setText(info != null ? info.title : getString(loading
                ? R.string.video_loading : R.string.video_nothing));
        binding.details.setVisibility(info == null ? View.GONE : View.VISIBLE);
        if (info == null) {
            binding.thumbnail.setVisibility(View.GONE);
            return;
        }
        boolean list = !info.entries.isEmpty();
        if (list && model.chosen == null) {
            model.chosen = new boolean[info.entries.size()];
            Arrays.fill(model.chosen, true);
        }
        var details = new ArrayList<String>();
        if (info.uploader != null) {
            details.add(info.uploader);
        }
        if (info.duration > 0) {
            details.add(android.text.format.DateUtils.formatElapsedTime((long) info.duration));
        }
        if (info.live) {
            details.add(getString(R.string.video_live));
        }
        binding.details.setText(TextUtils.join(" · ", details));
        binding.details.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);
        binding.choose.setVisibility(list ? View.VISIBLE : View.GONE);
        showChosen();
        showQualities();
    }

    private void showChosen() {
        int count = chosen();
        if (model.chosen == null) {
            binding.download.setText(R.string.http_download);
            binding.download.setEnabled(true);
            return;
        }
        binding.choose.setText(getString(R.string.video_chosen, count, model.chosen.length));
        binding.download.setText(getResources().getQuantityString(R.plurals.video_download, count, count));
        binding.download.setEnabled(count > 0);
    }

    private int chosen() {
        int count = 0;
        if (model.chosen != null) {
            for (boolean b : model.chosen) {
                count += b ? 1 : 0;
            }
        }
        return count;
    }

    private void chooseEntries() {
        var entries = model.info.getValue().entries;
        var titles = new String[entries.size()];
        for (int i = 0; i < titles.length; i++) {
            titles[i] = (i + 1) + ". " + entries.get(i).title;
        }
        var chosen = model.chosen.clone();
        var dialog = new MaterialAlertDialogBuilder(this)
                .setMultiChoiceItems(titles, chosen, (d, i, checked) -> chosen[i] = checked)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    model.chosen = chosen;
                    showChosen();
                })
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.video_all_or_none, null)
                .show();
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            boolean all = true;
            for (boolean b : chosen) {
                all &= b;
            }
            for (int i = 0; i < chosen.length; i++) {
                chosen[i] = !all;
                dialog.getListView().setItemChecked(i, !all);
            }
        });
    }

    private void showQualities() {
        var info = model.info.getValue();
        if (info == null) {
            return;
        }
        boolean audio = binding.kind.getCheckedButtonId() == R.id.kind_audio;
        binding.subtitles.setVisibility(audio ? View.GONE : View.VISIBLE);
        qualities.clear();
        quality = 0;
        var names = new ArrayList<String>();
        if (audio) {
            for (var a : VideoOptions.Audio.values()) {
                var o = new VideoOptions();
                o.audioOnly = true;
                o.audio = a;
                if (a.name().equals(prefs.videoAudioFormat())) {
                    quality = qualities.size();
                }
                qualities.add(o);
                names.add(a == VideoOptions.Audio.ORIGINAL ? getString(R.string.video_audio_original) : a.name());
            }
        } else {
            qualities.add(new VideoOptions());
            names.add(getString(R.string.video_best));
            var heights = info.entries.isEmpty() ? info.heights() : List.of(2160, 1440, 1080, 720, 480, 360);
            for (int height : heights) {
                var o = new VideoOptions();
                o.height = height;
                if (height <= prefs.videoHeight() && quality == 0) {
                    quality = qualities.size();
                }
                qualities.add(o);
                names.add(getString(R.string.video_height, height));
            }
        }
        for (int i = info.formats.size() - 1; i >= 0; i--) {
            var f = info.formats.get(i);
            if (audio == f.video) {
                continue;
            }
            var o = new VideoOptions();
            o.audioOnly = audio;
            o.formatId = f.id;
            o.formatNeedsAudio = !audio && !f.audio;
            qualities.add(o);
            names.add(describe(f));
        }
        binding.quality.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_dropdown_item_1line, names));
        binding.quality.setText(names.get(quality), false);
    }

    private String describe(VideoInfo.Format f) {
        var parts = new ArrayList<String>();
        parts.add(f.id + ": " + f.ext);
        if (f.height > 0) {
            parts.add(getString(R.string.video_height, f.height) + (f.fps > 30 ? Math.round(f.fps) : ""));
        }
        if (!f.codecs.isEmpty()) {
            parts.add(f.codecs);
        }
        if (f.bitrate > 0) {
            parts.add(getString(R.string.video_bitrate, Math.round(f.bitrate)));
        }
        if (f.size > 0) {
            parts.add(Formatter.formatShortFileSize(this, f.size));
        }
        return TextUtils.join(", ", parts);
    }

    private boolean needsPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R && ContextCompat.checkSelfPermission(this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED;
    }

    private void submit() {
        var info = model.info.getValue();
        if (info == null) {
            return;
        }
        if (needsPermission()) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        var o = qualities.get(quality);
        o.mkv = prefs.videoMkv();
        o.metadata = binding.metadata.isChecked();
        o.removeSponsors = binding.sponsors.isChecked();
        o.subtitles = binding.subtitles.isChecked() ? prefs.videoSubtitleLanguages() : null;
        o.extraArguments = prefs.videoExtraArguments();
        o.userAgent = agent();
        prefs.rememberVideo(o.audioOnly, o.formatId == null ? o.height : -1,
                o.formatId == null ? o.audio.name() : null,
                o.metadata, binding.subtitles.isChecked(), o.removeSponsors);

        try {
            if (info.entries.isEmpty()) {
                VideoTask.write(new File(model.workDir, VideoTask.PAGE_FILE), model.json);
                model.accepted = true;
                add(model.id, url, info.title, o);
            } else {
                var manager = HttpDownloadManager.getInstance(this);
                for (int i = 0; i < info.entries.size(); i++) {
                    if (model.chosen[i]) {
                        var entry = info.entries.get(i);
                        var id = UUID.randomUUID().toString();
                        if (useCookies()) {
                            new VideoPage(this, url, null, manager.workDir(id)).cookies(cookies);
                        }
                        add(id, entry.url, entry.title, o);
                    }
                }
            }
        } catch (IOException e) {
            Toast.makeText(this, getString(R.string.http_error_storage, e.getMessage()), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, R.string.http_added, Toast.LENGTH_SHORT).show();
        finish();
    }

    private void add(String id, String url, String title, VideoOptions options) {
        var d = new HttpDownload();
        d.id = id;
        d.url = url;
        d.fileName = title;
        d.dir = prefs.folder();
        d.video = options;
        HttpDownloadManager.getInstance(this).add(d);
    }
}
