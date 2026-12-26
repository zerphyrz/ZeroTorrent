"use strict";

(() => {
    const FILES = new RegExp("\\.(?:zip|rar|7z|tar|t?gz|t?bz2|t?xz|zst|iso|img|dmg|exe|msi|deb|rpm|apk|apks|xapk|apkm|jar|bin"
        + "|mp4|mkv|webm|avi|mov|m4v|flv|wmv|3gp|mpg|mpeg|mp3|m4a|flac|wav|ogg|opus|aac|m3u8|epub|mobi|cbz|cbr|cb7)$", "i");

    let enabled = true;
    chrome.storage.local.get({enabled}).then(stored => {
        enabled = stored.enabled;
    });
    chrome.storage.onChanged.addListener(changes => {
        if (changes.enabled) {
            enabled = changes.enabled.newValue;
        }
    });

    function go(link, url) {
        chrome.runtime.sendMessage({type: "opened", url});
        location.href = link;
    }

    /** Browsers only open apps after a tap on the page. */
    function open({link, label, url}) {
        if (navigator.userActivation?.isActive) {
            go(link, url);
        } else {
            showBar(link, label, url);
        }
    }

    let bar = null;

    function showBar(link, label, url) {
        bar?.remove();
        bar = document.createElement("div");
        const root = bar.attachShadow({mode: "closed"});
        // Unlike a style element, this works whatever the page allows
        const style = new CSSStyleSheet();
        style.replaceSync(`
            :host { all: initial; }
            div { position: fixed; z-index: 2147483647; left: 12px; right: 12px; bottom: 12px; max-width: 480px;
                margin: 0 auto; box-sizing: border-box; display: flex; gap: 8px; align-items: center;
                padding: 12px 12px 12px 20px; border-radius: 24px; background: #111; color: #eee;
                font: 14px/1.4 system-ui, sans-serif; box-shadow: 0 4px 24px #0008; border: 1px solid #333; }
            span { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
            button { font: inherit; border: 0; border-radius: 24px; min-height: 48px; padding: 0 20px;
                background: none; color: #eee; cursor: pointer; }
            .open { background: #fff; color: #000; font-weight: 600; white-space: nowrap; }`);
        const box = document.createElement("div");
        const text = document.createElement("span");
        text.textContent = label;
        const close = document.createElement("button");
        close.textContent = "✕";
        close.setAttribute("aria-label", "Close");
        const start = document.createElement("button");
        start.className = "open";
        start.textContent = "Open in ZeroTor";
        close.onclick = () => bar.remove();
        start.onclick = event => {
            // The page can't press it
            if (event.isTrusted) {
                bar.remove();
                go(link, url);
            }
        };
        box.append(text, close, start);
        root.adoptedStyleSheets = [style];
        root.append(box);
        document.documentElement.append(bar);
    }

    chrome.runtime.onMessage.addListener((message, sender, answer) => {
        if (message.type === "open") {
            open(message);
            answer(true);
        }
    });

    window.addEventListener("click", event => {
        if (!enabled || !event.isTrusted || event.button !== 0) {
            return;
        }
        const a = event.composedPath().find(node => node instanceof HTMLAnchorElement);
        if (!a?.href || !/^https?:$/.test(a.protocol)
            || !a.hasAttribute("download") && !FILES.test(a.pathname)) {
            return;
        }
        const url = a.href;
        const {target, download} = a;
        event.preventDefault();
        event.stopImmediatePropagation();
        const item = {kind: "download", url, name: download, referer: location.href};
        Promise.resolve().then(() => chrome.runtime.sendMessage({type: "link", item})).catch(() => null).then(link => {
            if (link) {
                go(link, url);
            } else if (target === "_blank") {
                window.open(url, "_blank", "noopener");
            } else {
                // The extension was just updated or removed
                location.href = url;
            }
        });
    }, true);
})();
