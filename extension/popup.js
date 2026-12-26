"use strict";

const $ = id => document.getElementById(id);

function sizeText(bytes) {
    return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(2)} GB` : `${(bytes / 1e6).toFixed(1)} MB`;
}

(async () => {
    const settings = await chrome.storage.local.get({enabled: true, app: $("app").value});
    $("enabled").checked = settings.enabled;
    $("app").value = settings.app;
    $("enabled").onchange = () => chrome.storage.local.set({enabled: $("enabled").checked});
    $("app").onchange = () => chrome.storage.local.set({app: $("app").value});

    const [tab] = await chrome.tabs.query({active: true, lastFocusedWindow: true});
    const isPage = /^https?:/.test(tab?.url ?? "");
    $("video").disabled = !isPage;
    if (!isPage) {
        return;
    }

    async function send(item) {
        await chrome.runtime.sendMessage({type: "send", tabId: tab.id, item});
        window.close();
    }

    $("video").onclick = () => send({kind: "video", url: tab.url});
    const media = await chrome.runtime.sendMessage({type: "media", tabId: tab.id}) ?? [];
    $("found").hidden = !media.length;
    for (const item of media) {
        const button = document.createElement("button");
        button.className = "button item";
        const name = document.createElement("span");
        const {hostname, pathname} = new URL(item.url);
        name.textContent = pathname.split("/").pop() || hostname;
        const details = document.createElement("small");
        details.textContent = [item.playlist ? "Whole stream" : sizeText(item.size), hostname].join(" · ");
        button.append(name, details);
        // Names such as "master.m3u8" say nothing, the title of the page does
        const file = /\.([a-z0-9]{2,4})$/i.exec(pathname);
        const title = tab.title && item.playlist ? `${tab.title}.ts` : tab.title && file ? `${tab.title}.${file[1]}` : "";
        button.onclick = () => send({...item, name: item.kind === "video" ? "" : title});
        $("media").append(button);
    }
})();
