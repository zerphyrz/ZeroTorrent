"use strict";

chrome.storage.session.get("pending").then(({pending}) => {
    if (!pending) {
        return;
    }
    document.getElementById("label").textContent = pending.label;
    const open = document.getElementById("open");
    open.href = pending.link;
    open.addEventListener("click", () => chrome.runtime.sendMessage({type: "opened", url: pending.url}));
});
