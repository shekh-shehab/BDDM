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
            fetchImpl: window.fetch.bind(window),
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
