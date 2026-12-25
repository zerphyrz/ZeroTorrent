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

package org.proninyaroslav.libretorrent.ui.browser;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.util.ArrayList;
import java.util.List;

/** Bookmarks, history and open tabs. */
class BrowserStore {
    static class Page {
        String url;
        String title;

        Page(String url, String title) {
            this.url = url;
            this.title = title;
        }

        @NonNull
        @Override
        public String toString() {
            return title == null || title.isEmpty() ? url : title;
        }
    }

    private static final int MAX_HISTORY = 300;
    private static final String BOOKMARKS = "bookmarks";
    private static final String HISTORY = "history";
    private static final String TABS = "tabs";

    private final SharedPreferences pref;
    private final Gson gson = new Gson();

    BrowserStore(Context context) {
        pref = context.getSharedPreferences("browser", Context.MODE_PRIVATE);
    }

    private List<Page> read(String key) {
        var result = new ArrayList<Page>();
        try {
            var pages = gson.fromJson(pref.getString(key, "[]"), Page[].class);
            for (var page : pages) {
                if (page != null && page.url != null) {
                    result.add(page);
                }
            }
        } catch (JsonParseException e) {
            // Start over
        }
        return result;
    }

    private void write(String key, List<Page> pages) {
        pref.edit().putString(key, gson.toJson(pages)).apply();
    }

    List<Page> bookmarks() {
        return read(BOOKMARKS);
    }

    boolean isBookmark(String url) {
        for (var page : bookmarks()) {
            if (page.url.equals(url)) {
                return true;
            }
        }
        return false;
    }

    void addBookmark(String url, String title) {
        var pages = bookmarks();
        pages.add(new Page(url, title));
        write(BOOKMARKS, pages);
    }

    void removeBookmark(String url) {
        var pages = bookmarks();
        pages.removeIf(p -> p.url.equals(url));
        write(BOOKMARKS, pages);
    }

    /** The latest first. */
    List<Page> history() {
        return read(HISTORY);
    }

    void visited(String url, String title) {
        var pages = history();
        pages.removeIf(p -> p.url.equals(url));
        pages.add(0, new Page(url, title));
        write(HISTORY, pages.size() > MAX_HISTORY ? pages.subList(0, MAX_HISTORY) : pages);
    }

    void clearHistory() {
        pref.edit().remove(HISTORY).apply();
    }

    List<Page> tabs() {
        return read(TABS);
    }

    int currentTab() {
        return pref.getInt("tab", 0);
    }

    void tabs(List<Page> tabs, int current) {
        write(TABS, tabs);
        pref.edit().putInt("tab", current).apply();
    }
}
