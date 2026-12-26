// BDDM item 204 & 209 (MAIN world, Telegram Web hosts only):
// 1. Fetches Telegram Web virtual stream / HLS URLs with the PAGE's own
//    window.fetch so requests go through Telegram's Service Worker instead of
//    hitting web.telegram.org's server (HTTP 302).
// 2. Observes page fetch/XHR calls and MAIN-world <video>.src overrides so
//    Telegram Web K HLS videos (whose isolated-world currentSrc is blob:) are
//    discovered reliably.
//
// Talks to the isolated-world content script (telegram_content.js) only via
// window.postMessage on this same window and origin:
//   in : {ns:"bddm-tg-main-v1", type:"ping"|"fetch"|"abort"|"scan", id, url, range}
//   out: {ns:"bddm-tg-main-v1", type:"pong"}
//        {ns:"bddm-tg-main-v1", type:"media", url}
//        {ns:"bddm-tg-main-v1", type:"scanResult", id, urls, videoSrcs}
//        {ns:"bddm-tg-main-v1", type:"result", id, status, redirected, contentRange, contentType, contentLength, buffer}
//        {ns:"bddm-tg-main-v1", type:"error", id, name, message}
(() => {
  const NS = "bddm-tg-main-v1";
  if (window.__bddmTgMainBridge) return;
  window.__bddmTgMainBridge = true;

  // Keep the original page fetch (bound to the page window).
  const pageFetch = window.fetch.bind(window);
  const inflight = new Map(); // id -> AbortController
  const seenUrls = []; // most recent first, max 64

  function normalizeStreamUrl(u) {
    let x;
    try { x = new URL(String(u || ""), location.href); } catch (e) { return ""; }
    if (x.origin !== location.origin) return "";
    const p = x.pathname.toLowerCase();
    const ok = p.startsWith("/k/stream/") || p.startsWith("/stream/") ||
      p.startsWith("/k/hls/") || p.startsWith("/hls/") ||
      p.startsWith("/k/hls_quality_file/") || p.startsWith("/hls_quality_file/") ||
      p.startsWith("/k/hls_stream/") || p.startsWith("/hls_stream/") ||
      p.startsWith("/a/progressive/") || p.startsWith("/z/progressive/") || p.startsWith("/progressive/");
    return ok ? x.href : "";
  }

  function isStreamPath(u) {
    return !!normalizeStreamUrl(u);
  }

  function reply(msg, transfer) {
    try { window.postMessage(msg, location.origin, transfer || []); } catch (e) { /* ignore */ }
  }

  function recordUrl(raw) {
    const href = normalizeStreamUrl(raw);
    if (!href) return;
    const idx = seenUrls.indexOf(href);
    if (idx === 0) return;
    if (idx > 0) seenUrls.splice(idx, 1);
    seenUrls.unshift(href);
    if (seenUrls.length > 64) seenUrls.length = 64;
    reply({ ns: NS, type: "media", url: href });
  }

  // Lightly observe fetch() and XMLHttpRequest.open() for Telegram stream/HLS URLs.
  try {
    const wrappedFetch = function (input, init) {
      try {
        const raw = typeof input === "string" ? input : (input && typeof input.url === "string" ? input.url : (input instanceof URL ? input.href : ""));
        if (raw) recordUrl(raw);
      } catch (e) { /* never break page fetch */ }
      return pageFetch(input, init);
    };
    window.fetch = wrappedFetch;
  } catch (e) { /* ignore */ }

  try {
    const origOpen = XMLHttpRequest.prototype.open;
    if (typeof origOpen === "function") {
      XMLHttpRequest.prototype.open = function (method, url) {
        try {
          if (url) recordUrl(url instanceof URL ? url.href : String(url));
        } catch (e) { /* ignore */ }
        return origOpen.apply(this, arguments);
      };
    }
  } catch (e) { /* ignore */ }

  function collectScan() {
    const videoSrcs = [];
    try {
      const nodes = document.querySelectorAll("video");
      for (let i = 0; i < nodes.length; i++) {
        const v = nodes[i];
        let s = "";
        let cs = "";
        let attr = "";
        try { s = String(v.src || ""); } catch (e) {}
        try { cs = String(v.currentSrc || ""); } catch (e) {}
        try { attr = String((v.getAttribute && v.getAttribute("src")) || ""); } catch (e) {}
        const matched = normalizeStreamUrl(s) || normalizeStreamUrl(cs) || normalizeStreamUrl(attr);
        if (matched) recordUrl(matched);
        videoSrcs.push({ index: i, url: matched });
      }
    } catch (e) { /* ignore */ }
    return { urls: seenUrls.slice(), videoSrcs };
  }

  window.addEventListener("message", async (event) => {
    if (event.source !== window || event.origin !== location.origin) return;
    const m = event.data;
    if (!m || typeof m !== "object" || m.ns !== NS || typeof m.type !== "string") return;

    if (m.type === "ping") {
      reply({ ns: NS, type: "pong" });
      return;
    }
    if (m.type === "scan") {
      const res = collectScan();
      reply({ ns: NS, type: "scanResult", id: m.id || "", urls: res.urls, videoSrcs: res.videoSrcs });
      return;
    }
    if (m.type === "abort") {
      const c = inflight.get(m.id);
      if (c) { try { c.abort(); } catch (e) {} }
      return;
    }
    if (m.type !== "fetch" || typeof m.id !== "string") return;

    const id = m.id;
    if (!isStreamPath(m.url)) {
      reply({ ns: NS, type: "error", id, name: "Error", message: "Not a Telegram Web video stream." });
      return;
    }
    const ctrl = new AbortController();
    inflight.set(id, ctrl);
    try {
      const headers = {};
      if (typeof m.range === "string" && /^bytes=\d+-\d*$/.test(m.range)) headers.Range = m.range;
      const resp = await pageFetch(m.url, { method: "GET", credentials: "include", headers, signal: ctrl.signal });
      const buf = await resp.arrayBuffer();
      const h = resp.headers;
      reply({
        ns: NS, type: "result", id,
        status: resp.status,
        redirected: !!resp.redirected,
        contentRange: (h && h.get("content-range")) || "",
        contentType: (h && h.get("content-type")) || "",
        contentLength: (h && h.get("content-length")) || "",
        buffer: buf,
      }, [buf]);
    } catch (err) {
      reply({ ns: NS, type: "error", id, name: (err && err.name) || "Error", message: (err && err.message) || String(err) });
    } finally {
      inflight.delete(id);
    }
  });
})();
