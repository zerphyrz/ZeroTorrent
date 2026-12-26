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

import android.Manifest;
import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import org.proninyaroslav.libretorrent.MainActivity;
import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.download.AniyomiHandoff;
import org.proninyaroslav.libretorrent.core.download.HttpDownload;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadManager;
import org.proninyaroslav.libretorrent.core.download.HttpDownloadPrefs;
import org.proninyaroslav.libretorrent.core.fetch.FileNames;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.core.video.YouTubePreview;
import org.proninyaroslav.libretorrent.core.video.YtDlp;
import org.proninyaroslav.libretorrent.databinding.SheetAddDownloadBinding;
import org.proninyaroslav.libretorrent.ui.video.VideoActivity;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Takes links from other apps and from the user.
 * <p>
 * It understands the extras that download manager integrations commonly send. Aniyomi-type apps
 * start it through the alias in the manifest; if they also say where the file belongs, the
 * download starts without asking.
 */
public class DownloaderActivity extends AppCompatActivity {
    private static final Pattern LINK = Pattern.compile("(?i)\\b(?:https?://|magnet:\\?)\\S+");
    private static final String KEY_CLIPBOARD_READ = "clipboard_read";

    private SheetAddDownloadBinding binding;
    private BottomSheetDialog sheet;
    private HttpDownloadPrefs prefs;
    private ActivityResultLauncher<String> storagePermission;
    private final Map<String, String> headers = new HashMap<>();
    private File aniyomiFolder;
    private boolean aniyomiMatches;
    private boolean clipboardRead;
    private boolean fromBrowser;
    private AlertDialog folderDialog;
    private String userAgent;
    private String cookies;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        prefs = new HttpDownloadPrefs(this);
        clipboardRead = savedInstanceState != null && savedInstanceState.getBoolean(KEY_CLIPBOARD_READ);
        storagePermission = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> updatePermissionHint());

        var intent = getIntent();
        var link = readLink(intent);
        fromBrowser = BrowserLink.is(link);
        if (fromBrowser) {
            var sent = BrowserLink.parse(link);
            if (sent == null) {
                Toast.makeText(this, R.string.http_bad_link, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            link = sent.url;
            // In the form that other apps use
            intent = new Intent().putExtra("title", sent.name).putExtra("extra_referer", sent.referer)
                    .putExtra("extra_useragent", sent.userAgent).putExtra("extra_cookies", sent.cookies);
            userAgent = sent.userAgent;
            cookies = sent.cookies;
            if (sent.video && savedInstanceState == null) {
                openVideo(link);
                return;
            }
        }
        if (link != null && isTorrent(link)) {
            openTorrent(link);
            return;
        }
        if (link != null && savedInstanceState == null && !intent.hasExtra("extra_filename") && VideoSites.isVideoPage(link)) {
            openVideo(link);
            return;
        }
        readHeaders(intent);

        binding = SheetAddDownloadBinding.inflate(getLayoutInflater());
        if (link != null) {
            binding.link.setText(link);
        }
        binding.name.setText(readName(intent));
        binding.link.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                onLink();
            }
        });
        onLink();
        binding.folder.setOnClickListener(v -> chooseFolder());
        binding.folderLayout.setEndIconOnClickListener(v -> chooseFolder());
        if (!intent.hasExtra("extra_filename") && !fromBrowser) {
            // Quite likely a video is next
            YtDlp.warmUp(this);
        }
        binding.download.setOnClickListener(v -> submit());
        binding.video.setOnClickListener(v -> {
            var url = okhttp3.HttpUrl.parse(textOf(binding.link.getText()));
            if (url == null) {
                binding.linkLayout.setError(getString(R.string.http_bad_link));
            } else {
                openVideo(url.toString());
            }
        });
        binding.allowAccess.setOnClickListener(v -> requestAccess());
        if (clipboardRead) {
            showSheet();
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(KEY_CLIPBOARD_READ, clipboardRead);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);

        // Only an app that has the focus may read the clipboard
        if (hasFocus && !clipboardRead && binding != null && !isFinishing()) {
            clipboardRead = true;
            readClipboard();
            if (aniyomiMatches && !fromBrowser && prefs.startAniyomiAtOnce() && canWriteAnywhere()) {
                submit();
            } else {
                showSheet();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Back from the system settings
        updatePermissionHint();
    }

    @Override
    protected void onDestroy() {
        if (folderDialog != null) {
            folderDialog.dismiss();
        }
        if (sheet != null) {
            sheet.setOnDismissListener(null);
            sheet.dismiss();
        }
        super.onDestroy();
    }

    @Nullable
    private static String readLink(Intent intent) {
        if (intent.getData() != null) {
            return intent.getDataString();
        }
        var text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        return text == null ? null : findLink(text);
    }

    @Nullable
    private static String findLink(CharSequence text) {
        var m = LINK.matcher(text);
        return m.find() ? m.group() : null;
    }

    private static boolean isTorrent(String link) {
        var lower = link.toLowerCase(Locale.ROOT);
        return lower.startsWith("magnet:") || lower.replaceFirst("[?#].*$", "").endsWith(".torrent");
    }

    @Nullable
    private static String readName(Intent intent) {
        for (var key : new String[]{"extra_filename", "title", "filename"}) {
            var name = intent.getStringExtra(key);
            if (!TextUtils.isEmpty(name)) {
                return FileNames.sanitize(name);
            }
        }
        return null;
    }

    private void readHeaders(Intent intent) {
        var bundle = intent.getBundleExtra("extra_headers");
        if (bundle != null) {
            for (var key : bundle.keySet()) {
                putHeader(key, bundle.getString(key));
            }
        }
        var pairs = intent.getStringArrayExtra("headers");
        if (pairs != null) {
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                putHeader(pairs[i], pairs[i + 1]);
            }
        }
        putHeader("Referer", intent.getStringExtra("extra_referer"));
        putHeader("User-Agent", intent.getStringExtra("extra_useragent"));
        putHeader("Cookie", intent.getStringExtra("extra_cookies"));
    }

    private void putHeader(String name, String value) {
        if (!TextUtils.isEmpty(name) && !TextUtils.isEmpty(value)) {
            headers.put(name, value);
        }
    }

    private void readClipboard() {
        var clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        var clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return;
        }
        var text = clip.getItemAt(0).getText();
        if (text == null) {
            return;
        }
        var name = textOf(binding.name.getText());
        if (TextUtils.isEmpty(binding.link.getText())) {
            var link = findLink(text);
            if (link != null) {
                binding.link.setText(link);
            }
            return;
        }
        aniyomiFolder = AniyomiHandoff.folder(clip.getDescription().getLabel(), text);
        aniyomiMatches = AniyomiHandoff.matches(aniyomiFolder, name);
        if (aniyomiMatches) {
            binding.folder.setText(aniyomiFolder.getPath());
        }
    }

    private void showSheet() {
        if (sheet != null) {
            return;
        }
        sheet = new BottomSheetDialog(this);
        sheet.setContentView(binding.getRoot());
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.setOnDismissListener(d -> finish());
        updatePermissionHint();
        sheet.show();
    }

    private boolean canWriteAnywhere() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void updatePermissionHint() {
        if (binding != null) {
            boolean needed = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                    || Utils.hasManageExternalStoragePermission(getApplicationContext());
            binding.accessHint.setVisibility(needed && !canWriteAnywhere() ? View.VISIBLE : View.GONE);
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    public static void openAccessSettings(@NonNull Activity activity) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.fromParts("package", activity.getPackageName(), null)));
        } catch (android.content.ActivityNotFoundException e) {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    private boolean isAudio() {
        var link = textOf(binding.link.getText());
        return VideoSites.isMusic(link) || VideoSites.isAudioFile(link)
                || VideoSites.isVideoPage(link) && prefs.videoAudioOnly();
    }

    private void onLink() {
        var folder = prefs.folder(isAudio());
        if (!aniyomiMatches && !folder.equals(textOf(binding.folder.getText()))) {
            binding.folder.setText(folder);
        }
        YouTubePreview.start(this, textOf(binding.link.getText()));
    }

    private void chooseFolder() {
        if (!canWriteAnywhere()) {
            Toast.makeText(this, R.string.http_access_hint, Toast.LENGTH_LONG).show();
            requestAccess();
            return;
        }
        folderDialog = FolderPicker.show(this, textOf(binding.folder.getText()), path -> {
            binding.folderLayout.setError(null);
            binding.folder.setText(path);
            if (!aniyomiMatches) {
                prefs.folder(isAudio(), path);
            }
        });
    }

    private void requestAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            openAccessSettings(this);
        } else {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
    }

    private static String textOf(CharSequence text) {
        return text == null ? "" : text.toString().trim();
    }

    private void submit() {
        var link = textOf(binding.link.getText());
        if (isTorrent(link)) {
            openTorrent(link);
            return;
        }
        if (VideoSites.isVideoPage(link)) {
            openVideo(link);
            return;
        }
        var url = okhttp3.HttpUrl.parse(link);
        if (url == null) {
            binding.linkLayout.setError(getString(R.string.http_bad_link));
            showSheet();
            return;
        }
        var folder = textOf(binding.folder.getText());
        if (!folder.startsWith("/")) {
            binding.folderLayout.setError(getString(R.string.http_bad_folder));
            showSheet();
            return;
        }
        var name = textOf(binding.name.getText());

        var download = new HttpDownload();
        download.url = url.toString();
        download.headers = headers;
        download.dir = folder;
        download.fileName = name.isEmpty() ? null : FileNames.sanitize(name);
        download.fromAniyomi = aniyomiMatches && folder.equals(aniyomiFolder.getPath());
        HttpDownloadManager.getInstance(this).add(download);
        Toast.makeText(this, R.string.http_added, Toast.LENGTH_SHORT).show();
        finish();
    }

    private void openVideo(String link) {
        startActivity(new Intent(this, VideoActivity.class).setData(Uri.parse(link))
                .putExtra(VideoActivity.EXTRA_USER_AGENT, userAgent)
                .putExtra(VideoActivity.EXTRA_COOKIES, cookies));
        finish();
    }

    private void openTorrent(String link) {
        startActivity(new Intent(this, MainActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse(link))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        finish();
    }
}
