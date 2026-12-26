"use strict";

const DEFAULTS = {enabled: true, app: "idm.internet.download.manager.adm.lite"};
const MAX_MEDIA = 30;
/** Smaller files are previews and sounds of the page. */
const MIN_MEDIA_SIZE = 300_000;
/** After a link was given to the app, the browser may only come back to it if there is no app. */
const HANDED_TIME = 5_000;

const FILE_TYPES = new RegExp("^(?:application/(?:octet-stream|zip|gzip|x-(?:zip-compressed|rar(?:-compressed)?|7z-compressed|tar"
    + "|gzip|bzip2|xz|msdownload|iso9660-image)|vnd\\.(?:rar|android\\.package-archive)|java-archive|force-download)"
    + "|binary/octet-stream)$");
const PLAYLIST_TYPES = /^(?:application|audio)\/(?:x-|vnd\.apple\.)mpegurl$|^application\/dash\+xml$/;

const handed = new Map();
const posted = new Map();

function remember(map, url) {
    const now = Date.now();
    for (const [key, time] of map) {
        if (now - time > HANDED_TIME) {
            map.delete(key);
        }
    }
    map.set(url, now);
}

function isRecent(map, url) {
    return Date.now() - (map.get(url) ?? 0) < HANDED_TIME;
}

const settings = () => chrome.storage.local.get(DEFAULTS);

function isWeb(url) {
    return /^https?:\/\//i.test(url ?? "");
}

/** A link that opens the app. It names the app, so that no other one gets the cookies. */
async function linkFor({kind, url, name, referer}) {
    const {app} = await settings();
    const params = new URLSearchParams({url: url.replace(/#.*$/s, ""), ua: navigator.userAgent});
    if (name) {
        params.set("name", name);
    }
    if (isWeb(referer)) {
        params.set("referer", referer);
    }
    try {
        const cookies = await chrome.cookies.getAll({url});
        if (cookies.length) {
            params.set("cookies", cookies.map(c => `${c.name}=${c.value}`).join("; "));
        }
    } catch (e) {
        console.warn("No cookies", e);
    }
    return `intent://${kind}?${params}#Intent;scheme=zerotor;package=${app};`
        + `S.browser_fallback_url=${encodeURIComponent(url)};end`;
}

/** Opens the app from the page, or lets the page show a button if the browser wants a tap first. */
async function send(tabId, item) {
    const link = await linkFor(item);
    const label = item.kind === "video" ? "Video" : item.name || nameOf(item.url);
    try {
        await chrome.tabs.sendMessage(tabId, {type: "open", link, label, url: item.url}, {frameId: 0});
    } catch (e) {
        // A page without our script, such as the empty tab that a download was opened in
        await chrome.storage.session.set({pending: {link, label, url: item.url}});
        await chrome.tabs.create({url: chrome.runtime.getURL("open.html")});
    }
}

function nameOf(url) {
    try {
        const {pathname, hostname} = new URL(url);
        return decodeURIComponent(pathname.split("/").pop()) || hostname;
    } catch (e) {
        return url;
    }
}

// Media of the pages, for the popup

let media = null;

const mediaLoaded = chrome.storage.session.get({media: {}}).then(stored => {
    media = stored.media;
});

function saveMedia(tabId) {
    chrome.storage.session.set({media});
    const count = media[tabId]?.length ?? 0;
    chrome.action.setBadgeText({tabId, text: count ? String(count) : ""})?.catch?.(() => {});
}

async function addMedia(tabId, item) {
    await mediaLoaded;
    const list = media[tabId] ??= [];
    if (list.some(other => other.url === item.url)) {
        return;
    }
    // Playlists stand for the whole video, so they come first
    list.push(item);
    list.sort((a, b) => b.playlist - a.playlist);
    list.splice(MAX_MEDIA);
    saveMedia(tabId);
}

async function forgetMedia(tabId) {
    await mediaLoaded;
    if (media[tabId]) {
        delete media[tabId];
        saveMedia(tabId);
    }
}

chrome.tabs.onRemoved.addListener(forgetMedia);

chrome.webRequest.onBeforeRequest.addListener(details => {
    if (details.type === "main_frame") {
        forgetMedia(details.tabId);
    }
    if (details.method !== "GET") {
        remember(posted, details.url);
    }
}, {urls: ["http://*/*", "https://*/*"]});

function headersOf(details) {
    const headers = {};
    for (const {name, value} of details.responseHeaders ?? []) {
        headers[name.toLowerCase()] = value ?? "";
    }
    return headers;
}

function fileNameOf(disposition) {
    const encoded = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(disposition);
    if (encoded) {
        try {
            return decodeURIComponent(encoded[1].trim());
        } catch (e) {
            // Use the other one
        }
    }
    const plain = /filename\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;]+))/i.exec(disposition);
    return plain ? (plain[1]?.replace(/\\(.)/g, "$1") ?? plain[2].trim()) : "";
}


chrome.webRequest.onHeadersReceived.addListener(details => {
    if (details.tabId < 0 || details.statusCode < 200 || details.statusCode > 299 || details.method !== "GET") {
        return;
    }
    const headers = headersOf(details);
    const type = (headers["content-type"] ?? "").split(";")[0].trim().toLowerCase();
    const disposition = headers["content-disposition"] ?? "";
    const referer = details.documentUrl ?? (details.initiator ? details.initiator + "/" : "");
    if (details.type === "main_frame" || details.type === "sub_frame") {
        if (/^\s*attachment/i.test(disposition) || FILE_TYPES.test(type)) {
            // Where the browser tells about its downloads, the listener below also stops them
            if (!chrome.downloads?.onCreated) {
                take(details.tabId, {kind: "download", url: details.url, name: fileNameOf(disposition), referer});
            }
        }
        return;
    }
    const path = new URL(details.url).pathname;
    const playlist = PLAYLIST_TYPES.test(type) || /\.(?:m3u8|mpd)$/i.test(path);
    const range = /\/(\d+)$/.exec(headers["content-range"] ?? "");
    const size = Number(range?.[1] ?? headers["content-length"] ?? 0);
    const file = /^(?:video|audio)\//.test(type) && type !== "video/mp2t" && !/\.(?:ts|m4s|aac)$/i.test(path)
        && size >= MIN_MEDIA_SIZE && !/(?:^|\.)googlevideo\.com$/.test(new URL(details.url).hostname);
    if (playlist || file) {
        addMedia(details.tabId, {
            kind: /\.mpd$/i.test(path) || type === "application/dash+xml" ? "video" : "download",
            url: details.url, referer, playlist, size: playlist ? 0 : size,
        });
    }
}, {urls: ["http://*/*", "https://*/*"]}, ["responseHeaders"]);

/** A download that the browser has started by itself. */
async function take(tabId, item) {
    if (isRecent(handed, item.url) || isRecent(posted, item.url)) {
        return false;
    }
    const {enabled} = await settings();
    if (!enabled) {
        return false;
    }
    await send(tabId, item);
    return true;
}

chrome.downloads?.onCreated?.addListener(async item => {
    const url = item.finalUrl || item.url;
    if (!isWeb(url) || item.state !== "in_progress" || item.byExtensionId
        || isRecent(handed, item.url) || isRecent(posted, item.url)) {
        return;
    }
    const [tab] = await chrome.tabs.query({active: true, lastFocusedWindow: true});
    if (!tab) {
        return;
    }
    const name = item.filename?.split(/[/\\]/).pop();
    if (await take(tab.id, {kind: "download", url, name, referer: item.referrer || tab.url})) {
        try {
            await chrome.downloads.cancel(item.id);
            await chrome.downloads.erase({id: item.id});
        } catch (e) {
            console.warn("The browser goes on with its download", e);
        }
    }
});

chrome.runtime.onMessage.addListener((message, sender, answer) => {
    (async () => {
        switch (message.type) {
            case "link":
                return linkFor(message.item);
            case "opened":
                remember(handed, message.url);
                return true;
            case "send":
                await send(message.tabId, message.item);
                return true;
            case "media":
                await mediaLoaded;
                return media[message.tabId] ?? [];
        }
    })().then(answer, e => {
        console.warn(e);
        answer(null);
    });
    return true;
});
