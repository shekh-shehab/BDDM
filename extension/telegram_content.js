// BDDM item 204 (content script): runs on web.telegram.org to discover
// Telegram Web virtual stream videos and stream Range chunks through
// Telegram's own Service Worker, relaying them to the extension background
// script (bypassing web.telegram.org's strict connect-src CSP).
(() => {
  if (typeof isTelegramStreamUrl !== "function") return;
  if (typeof isTelegramWebHost !== "function" || !isTelegramWebHost(location.hostname)) return;

  function resolveUrl(raw) {
    if (!raw) return "";
    try { return new URL(raw, location.href).href; } catch (e) { return String(raw); }
  }

  function scanTelegramVideos() {
    const seen = new Set();
    const out = [];
    for (const el of document.querySelectorAll("video")) {
      const raw = el.currentSrc || el.src || (el.querySelector("source") && el.querySelector("source").src) || "";
      const url = resolveUrl(raw);
      if (!url || seen.has(url) || !isTelegramStreamUrl(url)) continue;
      seen.add(url);
      const meta = parseTelegramStreamUrl(url);
      if (!meta) continue;
      out.push({
        url: meta.url,
        kind: "telegram",
        title: meta.fileName,
        label: formatTelegramLabel(meta),
        size: meta.size,
        mimeType: meta.mimeType,
      });
    }
    return out;
  }


  // MAIN-world bridge: the Range fetch must run in the page's own world so
  // Telegram's Service Worker handles it (an isolated-world fetch in
  // Chrome/Edge bypasses the Service Worker and gets HTTP 302).
  const TG_MAIN_NS = "bddm-tg-main-v1";
  let tgMainReady = null; // Promise<boolean>
  const tgMainPending = new Map(); // id -> {resolve, reject}
  let tgMainSeq = 0;

  window.addEventListener("message", (event) => {
    if (event.source !== window || event.origin !== location.origin) return;
    const m = event.data;
    if (!m || typeof m !== "object" || m.ns !== TG_MAIN_NS) return;
    if (m.type === "result" || m.type === "error") {
      const p = tgMainPending.get(m.id);
      if (!p) return;
      tgMainPending.delete(m.id);
      if (m.type === "error") {
        const err = new Error(m.message || "Telegram stream request failed");
        err.name = m.name || "Error";
        p.reject(err);
      } else {
        p.resolve(m);
      }
    }
  });

  function pingMainWorld(timeoutMs) {
    return new Promise((resolve) => {
      let done = false;
      const onMsg = (event) => {
        if (event.source !== window || event.origin !== location.origin) return;
        const m = event.data;
        if (m && typeof m === "object" && m.ns === TG_MAIN_NS && m.type === "pong" && !done) {
          done = true;
          window.removeEventListener("message", onMsg);
          resolve(true);
        }
      };
      window.addEventListener("message", onMsg);
      try { window.postMessage({ ns: TG_MAIN_NS, type: "ping" }, location.origin); } catch (e) {}
      setTimeout(() => {
        if (done) return;
        done = true;
        window.removeEventListener("message", onMsg);
        resolve(false);
      }, timeoutMs);
    });
  }

  function ensureMainWorld() {
    if (!tgMainReady) {
      tgMainReady = pingMainWorld(1500).then((ok) => {
        if (!ok) tgMainReady = null; // try again next time (page script may load late)
        return ok;
      });
    }
    return tgMainReady;
  }

  function abortError() {
    const err = new Error("Download cancelled");
    err.name = "AbortError";
    return err;
  }

  // fetch-like adapter backed by the MAIN-world bridge.
  function mainWorldFetch(url, init) {
    const o = init || {};
    const signal = o.signal;
    return new Promise((resolve, reject) => {
      if (signal && signal.aborted) { reject(abortError()); return; }
      const id = "r" + (++tgMainSeq) + "-" + Date.now().toString(36) + "-" + Math.random().toString(36).slice(2);
      const onAbort = () => {
        if (!tgMainPending.has(id)) return;
        tgMainPending.delete(id);
        try { window.postMessage({ ns: TG_MAIN_NS, type: "abort", id }, location.origin); } catch (e) {}
        reject(abortError());
      };
      if (signal) signal.addEventListener("abort", onAbort, { once: true });
      tgMainPending.set(id, {
        resolve: (m) => {
          if (signal) signal.removeEventListener("abort", onAbort);
          // Firefox wraps objects from the page world (Xray), so 'instanceof
          // ArrayBuffer' is false there; check the internal class instead.
          const buf = (m.buffer && Object.prototype.toString.call(m.buffer) === "[object ArrayBuffer]") ? m.buffer : new ArrayBuffer(0);
          const hdrs = {
            "content-range": m.contentRange || "",
            "content-type": m.contentType || "",
            "content-length": m.contentLength || "",
          };
          resolve({
            status: m.status,
            redirected: !!m.redirected,
            headers: { get: (k) => { const v = hdrs[String(k).toLowerCase()]; return v ? v : null; } },
            arrayBuffer: async () => buf,
            body: null,
          });
        },
        reject: (e) => {
          if (signal) signal.removeEventListener("abort", onAbort);
          reject(e);
        },
      });
      const range = o.headers && (o.headers.Range || o.headers.range);
      try {
        window.postMessage({ ns: TG_MAIN_NS, type: "fetch", id, url: String(url), range: range || "" }, location.origin);
      } catch (e) {
        tgMainPending.delete(id);
        reject(e);
      }
    });
  }

  async function telegramFetch(url, init) {
    if (await ensureMainWorld()) return mainWorldFetch(url, init);
    // The page-world helper is not available (for example an old extension
    // build still loaded). Do not fall back to the isolated-world fetch,
    // which bypasses Telegram's Service Worker.
    throw new Error("BDDM could not reach the Telegram Web page. Reload the Telegram Web tab and try again.");
  }

  function startTelegramStream(opts) {
    const rawUrl = resolveUrl(opts && opts.url);
    if (!rawUrl || !isTelegramStreamUrl(rawUrl)) {
      return Promise.resolve({ ok: false, error: "Not a Telegram Web video stream." });
    }
    const meta = parseTelegramStreamUrl(rawUrl);
    return new Promise((resolve) => {
      let port = null;
      try {
        port = api.runtime.connect({ name: "bddm-tg-stream" });
      } catch (e) {
        resolve({ ok: false, error: e && e.message ? e.message : "Extension connection failed." });
        return;
      }

      const ctrl = new AbortController();
      let settled = false;
      let started = false;
      let cancelled = false;
      let seq = 0;
      const pendingAcks = new Map();

      const finishResolve = (val) => {
        if (settled) return;
        settled = true;
        resolve(val);
      };

      const rejectPendingAcks = (err) => {
        for (const [, p] of pendingAcks) p.reject(err);
        pendingAcks.clear();
      };

      port.onDisconnect.addListener(() => {
        cancelled = true;
        ctrl.abort();
        const err = new Error("Download cancelled");
        err.name = "AbortError";
        rejectPendingAcks(err);
        finishResolve({ ok: false, error: "Connection to BDDM extension closed." });
      });

      port.onMessage.addListener((msg) => {
        if (!msg) return;
        if (msg.type === "error") {
          cancelled = true;
          ctrl.abort();
          const err = new Error(msg.error || "BDDM could not start the download.");
          rejectPendingAcks(err);
          finishResolve({ ok: false, error: err.message });
          try { port.disconnect(); } catch (e) {}
          return;
        }
        if (msg.type === "cancel") {
          cancelled = true;
          ctrl.abort();
          const err = new Error("Download cancelled");
          err.name = "AbortError";
          rejectPendingAcks(err);
          finishResolve({ ok: true, stream: true, cancelled: true });
          try { port.disconnect(); } catch (e) {}
          return;
        }
        if (msg.type === "ack" && pendingAcks.has(msg.seq)) {
          const p = pendingAcks.get(msg.seq);
          pendingAcks.delete(msg.seq);
          p.resolve(msg);
          return;
        }
        if (msg.type === "done") {
          try { port.disconnect(); } catch (e) {}
          return;
        }
        if (msg.type === "ready" && !started) {
          started = true;
          finishResolve({ ok: true, stream: true, id: msg.id });
          runStream().catch(() => {});
        }
      });

      async function sendChunkAndWait(bytes, offset, total) {
        if (cancelled || ctrl.signal.aborted) {
          const err = new Error("Download cancelled");
          err.name = "AbortError";
          throw err;
        }
        const mySeq = ++seq;
        const b64 = bytesToBase64(bytes);
        const ackPromise = new Promise((res, rej) => {
          pendingAcks.set(mySeq, { resolve: res, reject: rej });
        });
        port.postMessage({ type: "chunk", seq: mySeq, offset, total, data: b64 });
        await ackPromise;
      }

      async function runStream() {
        try {
          const result = await streamTelegramChunks(rawUrl, {
            fetchImpl: telegramFetch,
            chunkSize: 1024 * 1024,
            knownSize: meta ? meta.size : 0,
            maxRetries: 3,
            retryDelayMs: 600,
            signal: ctrl.signal,
            onChunk: async (bytes, offset, total) => {
              await sendChunkAndWait(bytes, offset, total);
            },
          });
          if (!cancelled) {
            port.postMessage({ type: "finish", totalBytes: result.totalBytes });
          }
        } catch (err) {
          if (cancelled || (err && err.name === "AbortError")) return;
          try {
            port.postMessage({ type: "fail", error: (err && err.message) || String(err) });
          } catch (e) {}
          try { port.disconnect(); } catch (e) {}
        }
      }

      // Ask background to start the BDDM download (and wait for confirm dialog if enabled).
      port.postMessage({
        type: "start",
        url: rawUrl,
        name: (meta && meta.fileName) || "telegram_video.mp4",
        size: (meta && meta.size) || 0,
        mimeType: (meta && meta.mimeType) || "video/mp4",
        referer: (opts && opts.pageUrl) || location.href,
        pageTitle: (opts && opts.title) || document.title || "Telegram Web",
      });
    });
  }

  window.__bddmStartTelegramStream = startTelegramStream;

  api.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (!msg || sender.id !== api.runtime.id) return false;
    if (msg.type === "tgScanVideos") {
      sendResponse({ ok: true, list: scanTelegramVideos() });
      return false;
    }
    if (msg.type === "tgStartStream") {
      startTelegramStream(msg).then(sendResponse, (e) => sendResponse({ ok: false, error: e && e.message ? e.message : String(e) }));
      return true;
    }
    return false;
  });
})();
