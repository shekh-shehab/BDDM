// BDDM item 204 (background): receives chunked Telegram Web video streams from
// the web.telegram.org content script over a runtime.Port and uploads raw
// binary chunks straight to BDDM PC (http://127.0.0.1:9614/ext/stream/...).

async function bddmStreamJson(path, body, timeoutMs) {
  let r;
  try {
    r = await fetchTimeout(BDDM + path, {
      method: body === null ? "GET" : "POST",
      headers: body === null ? undefined : { "Content-Type": "application/json" },
      body: body === null ? undefined : JSON.stringify(body),
    }, timeoutMs || 15000);
  } catch (e) {
    const err = new Error("BDDM is not running. Start it first, then try again.");
    err.offline = true;
    throw err;
  }
  const data = await r.json().catch(() => ({}));
  if (!r.ok || data.ok === false) {
    const err = new Error(data.error || ("BDDM returned HTTP " + r.status));
    err.status = r.status;
    err.cancelled = !!data.cancelled || r.status === 410;
    throw err;
  }
  return data;
}

async function bddmStreamUploadChunk(id, offset, total, bytes) {
  const qs = "?offset=" + encodeURIComponent(String(offset)) + "&total=" + encodeURIComponent(String(total || 0));
  let r;
  try {
    r = await fetchTimeout(BDDM + "/ext/stream/" + encodeURIComponent(id) + "/chunk" + qs, {
      method: "POST",
      headers: { "Content-Type": "application/octet-stream" },
      body: bytes,
    }, 30000);
  } catch (e) {
    const err = new Error("Lost connection to BDDM while uploading chunk.");
    err.offline = true;
    throw err;
  }
  const data = await r.json().catch(() => ({}));
  if (r.status === 410 || data.cancelled) {
    return { cancelled: true, written: data.written || 0 };
  }
  if (!r.ok || data.ok === false) {
    throw new Error(data.error || ("BDDM returned HTTP " + r.status));
  }
  return { cancelled: false, written: data.written || 0 };
}

function handleTelegramStreamPort(port) {
  let streamId = "";
  let finished = false;
  let cancelled = false;
  let disconnected = false;
  // Serialize incoming messages on this port so chunks are uploaded in order.
  let queue = Promise.resolve();

  const safePost = (msg) => {
    if (disconnected) return;
    try { port.postMessage(msg); } catch (e) {}
  };

  port.onDisconnect.addListener(() => {
    disconnected = true;
    if (streamId && !finished && !cancelled) {
      cancelled = true;
      bddmStreamJson("/ext/stream/" + encodeURIComponent(streamId) + "/cancel", {
        error: "The Telegram Web tab was closed before the download finished.",
      }, 5000).catch(() => {});
    }
  });

  async function waitUntilActive(id) {
    const deadline = Date.now() + 30 * 60 * 1000;
    while (!disconnected && !cancelled && Date.now() < deadline) {
      const res = await bddmStreamJson("/ext/stream/" + encodeURIComponent(id) + "/state", null, 10000);
      const st = res && res.state;
      if (!st || st.cancelled || st.status === "cancelled") return "cancelled";
      if (st.status === "downloading") return "downloading";
      if (st.status === "done") return "done";
      if (st.status === "error") return "cancelled";
      await new Promise((r) => setTimeout(r, 400));
    }
    return "cancelled";
  }

  port.onMessage.addListener((msg) => {
    if (!msg) return;
    queue = queue.then(async () => {
      if (disconnected || cancelled) return;

      if (msg.type === "start") {
        try {
          const res = await bddmStreamJson("/ext/stream/start", {
            url: msg.url,
            name: msg.name,
            size: msg.size || 0,
            mimeType: msg.mimeType || "video/mp4",
            referer: msg.referer || "",
            pageTitle: msg.pageTitle || "",
          }, 15000);
          streamId = res.id;
          if (res.pending) {
            const state = await waitUntilActive(streamId);
            if (state !== "downloading") {
              cancelled = true;
              safePost({ type: "cancel" });
              return;
            }
          }
          safePost({ type: "ready", id: streamId });
        } catch (err) {
          cancelled = true;
          if (err && err.offline) {
            notify("BDDM is not running", "Start BDDM first, then try again.");
          } else {
            notify("BDDM could not start Telegram download", (err && err.message) || "");
          }
          safePost({ type: "error", error: (err && err.message) || "BDDM could not start the download." });
        }
        return;
      }

      if (msg.type === "chunk" && streamId) {
        try {
          const bytes = base64ToBytes(msg.data);
          const up = await bddmStreamUploadChunk(streamId, msg.offset, msg.total || 0, bytes);
          if (up.cancelled) {
            cancelled = true;
            safePost({ type: "cancel" });
            return;
          }
          safePost({ type: "ack", seq: msg.seq, written: up.written });
        } catch (err) {
          cancelled = true;
          await bddmStreamJson("/ext/stream/" + encodeURIComponent(streamId) + "/cancel", {
            error: (err && err.message) || "Stream upload failed.",
          }, 5000).catch(() => {});
          safePost({ type: "error", error: (err && err.message) || "Stream upload failed." });
        }
        return;
      }

      if (msg.type === "finish" && streamId) {
        try {
          await bddmStreamJson("/ext/stream/" + encodeURIComponent(streamId) + "/finish", {
            size: msg.totalBytes || 0,
          }, 30000);
          finished = true;
          safePost({ type: "done", ok: true });
        } catch (err) {
          cancelled = true;
          safePost({ type: "error", error: (err && err.message) || "Could not finish download." });
        }
        return;
      }

      if (msg.type === "fail" && streamId) {
        cancelled = true;
        await bddmStreamJson("/ext/stream/" + encodeURIComponent(streamId) + "/cancel", {
          error: msg.error || "Telegram Web stream failed.",
        }, 5000).catch(() => {});
        safePost({ type: "done", ok: false });
      }
    }).catch(() => {});
  });
}

if (api.runtime && api.runtime.onConnect) {
  api.runtime.onConnect.addListener((port) => {
    if (port && port.name === "bddm-tg-stream") {
      handleTelegramStreamPort(port);
    }
  });
}

async function scanTelegramTabVideos(tabId) {
  try {
    const r = await api.tabs.sendMessage(tabId, { type: "tgScanVideos" });
    return (r && r.ok && Array.isArray(r.list)) ? r.list : [];
  } catch (e) {
    return [];
  }
}

async function startTelegramTabStream(tabId, url, title, pageUrl) {
  try {
    const r = await api.tabs.sendMessage(tabId, { type: "tgStartStream", url, title, pageUrl });
    if (r && r.ok) return { ok: true, stream: true };
    return { ok: false, error: (r && r.error) || "Could not start Telegram Web download." };
  } catch (e) {
    return { ok: false, error: "Reload the Telegram Web tab and try again." };
  }
}
