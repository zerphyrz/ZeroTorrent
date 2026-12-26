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

package org.proninyaroslav.libretorrent.core.video;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.google.gson.Gson;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs the JavaScript of video sites for yt-dlp in an invisible WebView, whose engine compiles it.
 * <p>
 * The code comes from websites. It runs in a worker of a page without network access, in the
 * sandboxed process of the WebView. Only processes of this app may use the socket.
 */
final class WebViewJs {
    private static final String TAG = WebViewJs.class.getSimpleName();
    private static final String ORIGIN = "https://zerotor.invalid/";
    private static final int MAX_CODE = 40_000_000;
    private static final int IDLE_TIMEOUT = 60_000;
    /** Less than what ytdlp_webview.py waits. */
    private static final long TIMEOUT = 60_000;

    /**
     * The scripts expect a JavaScript engine without a browser around it, such as Deno: they create
     * a location themselves, for example. A worker comes close to that, and can be stopped.
     */
    private static final String BEFORE = """
            var __zerotor = {lines: [], post: self.postMessage.bind(self)};
            for (const name of ["location", "XMLHttpRequest"]) {
                Object.defineProperty(self, name, {value: undefined, writable: true, configurable: true});
            }
            self.console = {log: x => __zerotor.lines.push(String(x))};
            for (const name of ["debug", "info", "warn", "error", "trace"]) {
                self.console[name] = () => {};
            }
            """;
    private static final String AFTER = "\n;__zerotor.post(__zerotor.lines.join('\\n'));";
    private static final String RUN = """
            (function (id, code) {
                var url = URL.createObjectURL(new Blob([code], {type: "text/javascript"}));
                var worker = new Worker(url);
                function end() {
                    worker.terminate();
                    URL.revokeObjectURL(url);
                }
                worker.onmessage = function (e) {
                    end();
                    ZeroTor.done(id, String(e.data));
                };
                worker.onerror = function (e) {
                    end();
                    e.preventDefault();
                    ZeroTor.failed(id, String(e.message));
                };
            })""";

    private static WebViewJs instance;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LocalServerSocket server;
    private final String name = "zerotor-js-" + UUID.randomUUID();

    // Only for the main thread
    private WebView web;
    private boolean ready;
    private Runnable whenReady;
    private final Runnable close = this::close;

    private volatile String task;
    private volatile CompletableFuture<String> result;

    private WebViewJs(Context context) throws IOException {
        this.context = context;
        server = new LocalServerSocket(name);
        var thread = new Thread(this::accept, "webview-js");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * The WebView itself is only created when a site needs it.
     *
     * @return name of the abstract Unix socket, or null if it isn't possible
     */
    @Nullable
    static synchronized String start(@NonNull Context context) {
        try {
            if (instance == null) {
                instance = new WebViewJs(context.getApplicationContext());
            }
            return instance.name;
        } catch (IOException e) {
            Log.w(TAG, "Unable to listen", e);
            return null;
        }
    }

    private void accept() {
        while (true) {
            LocalSocket socket;
            try {
                socket = server.accept();
            } catch (IOException e) {
                Log.w(TAG, "Unable to accept", e);
                synchronized (WebViewJs.class) {
                    instance = null;
                }
                return;
            }
            var thread = new Thread(() -> serve(socket), "webview-js-client");
            thread.setDaemon(true);
            thread.start();
        }
    }

    private void serve(LocalSocket socket) {
        try (socket) {
            if (socket.getPeerCredentials().getUid() != Process.myUid()) {
                return;
            }
            socket.setSoTimeout(20_000);
            var code = new ByteArrayOutputStream(1 << 20);
            var buf = new byte[65536];
            var in = socket.getInputStream();
            for (int n; (n = in.read(buf)) >= 0; ) {
                code.write(buf, 0, n);
                if (code.size() > MAX_CODE) {
                    return;
                }
            }
            String answer;
            try {
                long start = System.nanoTime();
                answer = "+" + run(code.toString("UTF-8"));
                Log.i(TAG, "Finished in " + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + " ms");
            } catch (IOException e) {
                Log.w(TAG, "Unable to run", e);
                answer = "-" + e.getMessage();
            }
            var out = socket.getOutputStream();
            out.write(answer.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            // yt-dlp was stopped, most likely
            Log.w(TAG, "Connection lost", e);
        }
    }

    private synchronized String run(String code) throws IOException {
        var id = UUID.randomUUID().toString();
        var future = new CompletableFuture<String>();
        // Gson also escapes the line breaks that old engines don't accept
        var gson = new Gson();
        var script = RUN + "(" + gson.toJson(id) + "," + gson.toJson(BEFORE + code + AFTER) + ")";
        result = future;
        task = id;
        main.post(() -> {
            open();
            if (web == null) {
                future.completeExceptionally(new IOException("No WebView"));
                return;
            }
            main.removeCallbacks(close);
            Runnable start = () -> web.evaluateJavascript(script, null);
            if (ready) {
                start.run();
            } else {
                whenReady = start;
            }
        });
        boolean done = false;
        try {
            var text = future.get(TIMEOUT, TimeUnit.MILLISECONDS);
            done = true;
            return text;
        } catch (ExecutionException e) {
            throw new IOException(e.getCause() == null ? e.toString() : e.getCause().getMessage(), e);
        } catch (TimeoutException e) {
            throw new IOException("Timed out", e);
        } catch (InterruptedException e) {
            throw new IOException(e);
        } finally {
            task = null;
            // Also stops a script that goes on forever
            boolean keep = done;
            main.post(() -> {
                if (keep) {
                    closeLater();
                } else {
                    close();
                }
            });
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void open() {
        if (web != null) {
            return;
        }
        try {
            web = new WebView(context);
        } catch (RuntimeException e) {
            // Missing, or just being updated
            Log.w(TAG, "No WebView", e);
            return;
        }
        ready = false;
        var settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setBlockNetworkLoads(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "ZeroTor");
        web.setWebViewClient(new Client());
        web.loadDataWithBaseURL(ORIGIN, "<!DOCTYPE html><title></title>", "text/html", "UTF-8", null);
    }

    private void closeLater() {
        main.removeCallbacks(close);
        main.postDelayed(close, IDLE_TIMEOUT);
    }

    private void close() {
        main.removeCallbacks(close);
        whenReady = null;
        ready = false;
        if (web != null) {
            web.destroy();
            web = null;
        }
    }

    /** Its methods are called on a thread of the WebView. */
    @Keep
    private final class Bridge {
        @JavascriptInterface
        public void done(String id, String text) {
            if (id.equals(task)) {
                result.complete(text);
            }
        }

        @JavascriptInterface
        public void failed(String id, String error) {
            if (id.equals(task)) {
                result.completeExceptionally(new IOException(error));
            }
        }
    }

    private final class Client extends WebViewClient {
        @Override
        public void onPageFinished(WebView view, String url) {
            if (view == web && !ready) {
                ready = true;
                if (whenReady != null) {
                    whenReady.run();
                    whenReady = null;
                }
            }
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            if ("blob".equals(request.getUrl().getScheme())) {
                return null;
            }
            return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true;
        }

        @RequiresApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // Out of memory, most likely. Without this, the app would end, too.
            if (view == web) {
                close();
                if (task != null) {
                    result.completeExceptionally(new IOException("The WebView has crashed"));
                }
            }
            return true;
        }
    }
}
