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

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Starts yt-dlp. Loading it takes seconds on a phone, and a video needs it three times, so one
 * process that has loaded everything waits for the next task.
 */
final class Python {
    private static final String TAG = Python.class.getSimpleName();
    private static final long MAX_IDLE = 120;

    /**
     * Ends when its input does, so also with the app. FFmpeg must end with it, so both are in a
     * process group of their own.
     */
    static final String BOOT = """
            import os, queue, signal, sys, threading
            os.setpgid(0, 0)
            source = os.dup(0)
            null = os.open(os.devnull, os.O_RDONLY)
            os.dup2(null, 0)
            os.close(null)
            lines = queue.Queue()
            def watch():
                data = b''
                while True:
                    part = os.read(source, 65536)
                    if not part:
                        os.killpg(0, signal.SIGKILL)
                    data += part
                    if data.endswith(b'\\n'):
                        lines.put(data)
                        data = b''
            threading.Thread(target=watch, daemon=True).start()
            program = sys.argv[1]
            sys.path[0] = program
            sys.argv = [program + '/__main__.py']
            import json
            import yt_dlp
            try:
                import yt_dlp.extractor.youtube
                import yt_dlp.postprocessor
            except ImportError:
                pass
            yt_dlp.main(json.loads(lines.get()))
            """;

    /** @param environment in addition to the one of the app */
    record Setup(String python, String program, Map<String, String> environment) {
    }

    private static Process spare;
    private static Setup spareSetup;
    private static ScheduledFuture<?> end;

    private Python() {
    }

    private static Process boot(Setup setup) throws IOException {
        var builder = new ProcessBuilder(setup.python, "-c", BOOT, setup.program);
        builder.environment().putAll(setup.environment);
        return builder.start();
    }

    private static boolean isAlive(Process process) {
        try {
            process.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    /** Has a process ready for the next {@link #run}. */
    static synchronized void warm(@NonNull Setup setup) {
        if (spare == null || !isAlive(spare) || !setup.equals(spareSetup)) {
            discard();
            try {
                spare = boot(setup);
                spareSetup = setup;
            } catch (IOException e) {
                Log.w(TAG, "Unable to start", e);
                return;
            }
        }
        if (end != null) {
            end.cancel(false);
        }
        var process = spare;
        end = YtDlpPackage.TIMER.schedule(() -> discard(process), MAX_IDLE, TimeUnit.SECONDS);
    }

    /** Needed before yt-dlp is replaced. */
    static synchronized void discard() {
        discard(spare);
    }

    private static synchronized void discard(@Nullable Process process) {
        if (process != null && process == spare) {
            spare = null;
            stop(process);
        }
    }

    @Nullable
    private static synchronized Process take(Setup setup) {
        var process = spare;
        if (process == null || !setup.equals(spareSetup) || !isAlive(process)) {
            return null;
        }
        spare = null;
        return process;
    }

    @NonNull
    static Process run(@NonNull Setup setup, @NonNull List<String> args) throws IOException {
        var line = (new Gson().toJson(args) + "\n").getBytes(StandardCharsets.UTF_8);
        var process = take(setup);
        if (process != null) {
            try {
                send(process, line);
                return process;
            } catch (IOException e) {
                // The system may end it at any time to get memory
                stop(process);
            }
        }
        process = boot(setup);
        try {
            send(process, line);
        } catch (IOException e) {
            // Its error output tells why
            Log.w(TAG, "Unable to send the arguments", e);
        }
        return process;
    }

    private static void send(Process process, byte[] line) throws IOException {
        var out = process.getOutputStream();
        out.write(line);
        out.flush();
    }

    /** Also ends what it has started. */
    static void stop(@NonNull Process process) {
        try {
            process.getOutputStream().close();
        } catch (IOException e) {
            Log.w(TAG, "Unable to stop", e);
        }
        // In case it doesn't get to it
        YtDlpPackage.TIMER.schedule(process::destroy, 2, TimeUnit.SECONDS);
    }
}
