// BDDM item 204 (MAIN world, Telegram Web hosts only): fetches Telegram Web
// virtual stream chunks with the PAGE's own window.fetch, so the request goes
// through Telegram's Service Worker (which serves the bytes over MTProto).
// In Chrome/Edge, fetch() from an extension content script (isolated world)
// skips the page's Service Worker and reaches web.telegram.org's server,
// which answers HTTP 302.
//
// Talks to the isolated-world content script (telegram_content.js) only via
// window.postMessage on this same window and origin:
//   in : {ns:"bddm-tg-main-v1", type:"ping"|"fetch"|"abort", id, url, range}
//   out: {ns:"bddm-tg-main-v1", type:"pong"}
//        {ns:"bddm-tg-main-v1", type:"result", id, status, contentRange, contentType, contentLength, buffer}
//        {ns:"bddm-tg-main-v1", type:"error", id, name, message}
(() => {
  const NS = "bddm-tg-main-v1";
  if (window.__bddmTgMainBridge) return;
  window.__bddmTgMainBridge = true;

  // Keep the original page fetch (bound to the page window).
  const pageFetch = window.fetch.bind(window);
  const inflight = new Map(); // id -> AbortController

  function isStreamPath(u) {
    let x;
    try { x = new URL(u, location.href); } catch (e) { return false; }
    if (x.origin !== location.origin) return false;
    const p = x.pathname.toLowerCase();
    return p.startsWith("/k/stream/") || p.startsWith("/stream/") ||
      p.startsWith("/a/progressive/") || p.startsWith("/z/progressive/") || p.startsWith("/progressive/");
  }

  function reply(msg, transfer) {
    try { window.postMessage(msg, location.origin, transfer || []); } catch (e) { /* ignore */ }
  }

  window.addEventListener("message", async (event) => {
    if (event.source !== window || event.origin !== location.origin) return;
    const m = event.data;
    if (!m || typeof m !== "object" || m.ns !== NS || typeof m.type !== "string") return;

    if (m.type === "ping") {
      reply({ ns: NS, type: "pong" });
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
