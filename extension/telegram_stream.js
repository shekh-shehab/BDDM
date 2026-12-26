// BDDM item 204: Telegram Web virtual stream helpers & chunked Range fetcher.
// Pure functions only (no browser listeners at load) so Node unit tests can
// require this file directly, while content scripts and background scripts
// share the exact same detection, metadata parsing and Range streaming logic.
(function (root) {
  "use strict";

  const TELEGRAM_HOSTS = new Set([
    "web.telegram.org",
    "webk.telegram.org",
    "weba.telegram.org",
    "webz.telegram.org",
  ]);

  const MIME_EXT = {
    "video/mp4": ".mp4",
    "video/webm": ".webm",
    "video/quicktime": ".mov",
    "video/x-matroska": ".mkv",
    "video/x-msvideo": ".avi",
    "video/3gpp": ".3gp",
    "video/ogg": ".ogv",
    "audio/mpeg": ".mp3",
    "audio/mp4": ".m4a",
    "audio/x-m4a": ".m4a",
    "audio/ogg": ".ogg",
    "audio/wav": ".wav",
    "audio/flac": ".flac",
  };

  const KNOWN_MEDIA_EXTS = new Set([
    ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".3gp", ".ogv",
    ".mp3", ".m4a", ".ogg", ".wav", ".flac", ".ts",
  ]);

  function isTelegramWebHost(hostname) {
    const h = String(hostname || "").toLowerCase().trim().replace(/:\d+$/, "");
    return TELEGRAM_HOSTS.has(h);
  }

  function splitHttpUrl(rawUrl) {
    const s = String(rawUrl || "").trim();
    let rest = "";
    if (/^https:\/\//i.test(s)) rest = s.slice(8);
    else if (/^http:\/\//i.test(s)) rest = s.slice(7);
    else return null;
    const slash = rest.indexOf("/");
    if (slash <= 0) return null;
    const host = rest.slice(0, slash);
    const afterHost = rest.slice(slash);
    const qIdx = afterHost.indexOf("?");
    const hIdx = afterHost.indexOf("#");
    let pathEnd = afterHost.length;
    if (qIdx >= 0 && qIdx < pathEnd) pathEnd = qIdx;
    if (hIdx >= 0 && hIdx < pathEnd) pathEnd = hIdx;
    const pathname = afterHost.slice(0, pathEnd);
    let query = "";
    if (qIdx >= 0 && (hIdx < 0 || qIdx < hIdx)) {
      query = afterHost.slice(qIdx + 1, hIdx >= 0 ? hIdx : afterHost.length);
    }
    return { host, pathname, query };
  }

  function isTelegramDirectStreamUrl(rawUrl) {
    const parts = splitHttpUrl(rawUrl);
    if (!parts || !isTelegramWebHost(parts.host)) return false;
    const p = parts.pathname.toLowerCase();
    return (
      p.startsWith("/k/stream/") ||
      p.startsWith("/stream/") ||
      p.startsWith("/a/progressive/") ||
      p.startsWith("/z/progressive/") ||
      p.startsWith("/progressive/")
    );
  }

  function isTelegramHlsPlaylistUrl(rawUrl) {
    const parts = splitHttpUrl(rawUrl);
    if (!parts || !isTelegramWebHost(parts.host)) return false;
    const p = parts.pathname.toLowerCase();
    return (
      p.startsWith("/k/hls/") ||
      p.startsWith("/hls/") ||
      p.startsWith("/k/hls_quality_file/") ||
      p.startsWith("/hls_quality_file/")
    );
  }

  function isTelegramHlsUrl(rawUrl) {
    if (isTelegramHlsPlaylistUrl(rawUrl)) return true;
    const parts = splitHttpUrl(rawUrl);
    if (!parts || !isTelegramWebHost(parts.host)) return false;
    const p = parts.pathname.toLowerCase();
    return p.startsWith("/k/hls_stream/") || p.startsWith("/hls_stream/");
  }

  function isTelegramStreamUrl(rawUrl) {
    return isTelegramDirectStreamUrl(rawUrl) || isTelegramHlsUrl(rawUrl);
  }

  function extractWebKPayload(pathname) {
    const low = pathname.toLowerCase();
    const markers = ["/stream/", "/hls_quality_file/", "/hls_stream/", "/hls/"];
    for (const marker of markers) {
      const idx = low.indexOf(marker);
      if (idx >= 0) {
        return {
          marker,
          prefix: pathname.slice(0, idx),
          payload: pathname.slice(idx + marker.length),
        };
      }
    }
    return null;
  }

  function parseWebKPayloadJson(payload) {
    const candidates = [payload];
    try {
      const dec = decodeURIComponent(payload);
      if (dec !== payload) candidates.push(dec);
    } catch (e) { /* keep raw */ }
    for (const c of candidates) {
      try {
        const obj = JSON.parse(c);
        if (obj && typeof obj === "object") return obj;
      } catch (e) { /* try next */ }
    }
    return null;
  }

  function telegramHlsToStreamUrl(rawUrl) {
    if (!isTelegramHlsUrl(rawUrl)) return "";
    const parts = splitHttpUrl(rawUrl);
    if (!parts) return "";
    const ex = extractWebKPayload(parts.pathname);
    if (!ex || !ex.payload) return "";
    const parsed = parseWebKPayloadJson(ex.payload);
    if (!parsed || (!parsed.location && !(parsed.dcId && parsed.size))) return "";
    const scheme = String(rawUrl || "").trim().toLowerCase().startsWith("http://") ? "http://" : "https://";
    return scheme + parts.host + ex.prefix + "/stream/" + ex.payload;
  }

  function mimeToExt(mimeType) {
    const ct = String(mimeType || "").toLowerCase().split(";")[0].trim();
    if (MIME_EXT[ct]) return MIME_EXT[ct];
    if (ct.startsWith("audio/")) return ".m4a";
    return ".mp4";
  }

  function sanitizeTelegramFileName(rawName, mimeType) {
    const ext = mimeToExt(mimeType);
    let name = String(rawName || "")
      .replace(/[\x00-\x1f\x7f]/g, " ")
      .replace(/[<>:"/\\|?*]+/g, "_")
      .replace(/\s+/g, " ")
      .trim()
      .replace(/^[.\s]+|[.\s]+$/g, "");
    if (!name) return "telegram_video" + ext;
    const dot = name.lastIndexOf(".");
    if (dot > 0) {
      const cur = name.slice(dot).toLowerCase();
      if (KNOWN_MEDIA_EXTS.has(cur)) return name;
    }
    return name + ext;
  }

  function parseTelegramStreamUrl(rawUrl) {
    if (!isTelegramStreamUrl(rawUrl)) return null;
    const parts = splitHttpUrl(rawUrl);
    const pathname = parts.pathname;
    const low = pathname.toLowerCase();

    let variant = "webk";
    let rawFileName = "";
    let size = 0;
    let mimeType = "";
    let dcId = 0;
    let docId = "";

    const webk = extractWebKPayload(pathname);
    const progIdx = low.indexOf("/progressive/");

    if (webk) {
      variant = "webk";
      const payload = webk.payload;
      const candidates = [payload];
      try {
        const dec = decodeURIComponent(payload);
        if (dec !== payload) candidates.push(dec);
      } catch (e) { /* keep raw */ }

      let parsed = null;
      for (const c of candidates) {
        try {
          const obj = JSON.parse(c);
          if (obj && typeof obj === "object") {
            parsed = obj;
            break;
          }
        } catch (e) { /* try next */ }
      }
      if (parsed) {
        rawFileName = typeof parsed.fileName === "string" ? parsed.fileName : "";
        size = Number.isFinite(Number(parsed.size)) && Number(parsed.size) > 0 ? Math.floor(Number(parsed.size)) : 0;
        mimeType = typeof parsed.mimeType === "string" ? parsed.mimeType : "";
        dcId = Number.isFinite(Number(parsed.dcId)) ? Math.floor(Number(parsed.dcId)) : 0;
        if (parsed.location && parsed.location.id != null) docId = String(parsed.location.id);
      } else {
        // Fallback regex extraction for truncated or unencoded JSON payloads.
        const src = candidates[candidates.length - 1];
        const fnM = /"fileName"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"/.exec(src);
        if (fnM) rawFileName = fnM[1];
        else {
          const fnTrunc = /"fileName"\s*:\s*"([^"]*)$/.exec(src);
          if (fnTrunc) rawFileName = fnTrunc[1];
        }
        const szM = /"size"\s*:\s*(\d+)/.exec(src);
        if (szM) size = parseInt(szM[1], 10) || 0;
        const mtM = /"mimeType"\s*:\s*"([^"]+)"/.exec(src);
        if (mtM) mimeType = mtM[1];
        const dcM = /"dcId"\s*:\s*(\d+)/.exec(src);
        if (dcM) dcId = parseInt(dcM[1], 10) || 0;
        const idM = /"id"\s*:\s*"?(\d+)"?/.exec(src);
        if (idM) docId = idM[1];
      }
    } else if (progIdx >= 0) {
      variant = "weba";
      let seg = pathname.slice(progIdx + "/progressive/".length).replace(/^\/+|\/+$/g, "");
      try { seg = decodeURIComponent(seg); } catch (e) { /* keep */ }
      docId = seg;
      if (parts.query) {
        try {
          const sp = new URLSearchParams(parts.query);
          if (sp.get("fileName")) rawFileName = sp.get("fileName");
          if (sp.get("mimeType")) mimeType = sp.get("mimeType");
          if (sp.get("size")) size = parseInt(sp.get("size"), 10) || 0;
        } catch (e) { /* ignore */ }
      }
    }

    if (!mimeType) mimeType = "video/mp4";
    const baseName = rawFileName.trim() || (docId ? "telegram_" + docId : "telegram_video");
    const fileName = sanitizeTelegramFileName(baseName, mimeType);
    return {
      url: String(rawUrl).trim(),
      variant,
      fileName,
      rawFileName: rawFileName.trim(),
      size,
      mimeType,
      dcId,
      docId,
      isHls: isTelegramHlsUrl(rawUrl),
      isHlsPlaylist: isTelegramHlsPlaylistUrl(rawUrl),
    };
  }

  function formatBytesShort(bytes) {
    const n = Number(bytes) || 0;
    if (n <= 0) return "";
    if (n >= 1024 * 1024 * 1024) return (n / (1024 * 1024 * 1024)).toFixed(2) + " GB";
    if (n >= 1024 * 1024) return (n / (1024 * 1024)).toFixed(1) + " MB";
    if (n >= 1024) return (n / 1024).toFixed(0) + " KB";
    return n + " B";
  }

  function formatTelegramLabel(meta) {
    if (!meta) return "Telegram Web";
    const ext = mimeToExt(meta.mimeType).replace(/^\./, "").toUpperCase();
    const sizeStr = formatBytesShort(meta.size);
    const parts = ["Telegram Web", ext];
    if (sizeStr) parts.push(sizeStr);
    return parts.join(" \u00b7 ");
  }

  // Parses "bytes 0-524287/151900402" or "bytes */151900402" or "bytes 0-1023/*".
  function parseContentRange(header) {
    const s = String(header || "").trim();
    const m = /^bytes\s+(?:(\d+)-(\d+)|\*)\/(\d+|\*)$/i.exec(s);
    if (!m) return null;
    return {
      start: m[1] != null ? parseInt(m[1], 10) : -1,
      end: m[2] != null ? parseInt(m[2], 10) : -1,
      total: m[3] !== "*" ? parseInt(m[3], 10) : 0,
    };
  }

  function bytesToBase64(bytes) {
    const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    if (typeof Buffer !== "undefined" && typeof btoa !== "function") {
      return Buffer.from(u8.buffer, u8.byteOffset, u8.byteLength).toString("base64");
    }
    const STEP = 0x8000;
    const parts = [];
    for (let i = 0; i < u8.length; i += STEP) {
      const slice = u8.subarray(i, Math.min(i + STEP, u8.length));
      parts.push(String.fromCharCode.apply(null, slice));
    }
    return btoa(parts.join(""));
  }

  function base64ToBytes(b64) {
    if (typeof Buffer !== "undefined" && typeof atob !== "function") {
      const buf = Buffer.from(String(b64 || ""), "base64");
      return new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength);
    }
    const bin = atob(String(b64 || ""));
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function sleep(ms, signal) {
    return new Promise((resolve, reject) => {
      if (signal && signal.aborted) {
        const err = new Error("Download cancelled");
        err.name = "AbortError";
        reject(err);
        return;
      }
      const onAbort = () => {
        clearTimeout(t);
        const err = new Error("Download cancelled");
        err.name = "AbortError";
        reject(err);
      };
      const t = setTimeout(() => {
        if (signal) signal.removeEventListener("abort", onAbort);
        resolve();
      }, ms);
      if (signal) signal.addEventListener("abort", onAbort, { once: true });
    });
  }

  async function streamTelegramChunks(url, opts) {
    const o = opts || {};
    const fetchImpl = o.fetchImpl || (typeof fetch === "function" ? fetch : null);
    if (!fetchImpl) throw new Error("fetch is not available");
    const chunkSize = Math.max(64 * 1024, Math.floor(Number(o.chunkSize) || 1024 * 1024));
    const maxRetries = Math.max(0, o.maxRetries != null ? Math.floor(Number(o.maxRetries)) : 3);
    const retryDelayMs = Math.max(0, o.retryDelayMs != null ? Number(o.retryDelayMs) : 500);
    const signal = o.signal || undefined;
    const onChunk = o.onChunk;
    if (typeof onChunk !== "function") throw new Error("onChunk callback is required");

    let offset = 0;
    let total = Number(o.knownSize) > 0 ? Math.floor(Number(o.knownSize)) : 0;
    let zeroReads = 0;

    const checkAbort = () => {
      if (signal && signal.aborted) {
        const err = new Error("Download cancelled");
        err.name = "AbortError";
        throw err;
      }
    };

    while (true) {
      checkAbort();
      if (total > 0 && offset >= total) break;

      const end = total > 0 ? Math.min(offset + chunkSize - 1, total - 1) : (offset + chunkSize - 1);
      let resp = null;
      let lastErr = null;

      for (let attempt = 0; attempt <= maxRetries; attempt++) {
        checkAbort();
        try {
          resp = await fetchImpl(url, {
            method: "GET",
            credentials: "include",
            headers: { Range: "bytes=" + offset + "-" + end },
            signal,
          });
          if (resp.status === 206 || resp.status === 200 || resp.status === 416) {
            lastErr = null;
            break;
          }
          if (resp.status >= 500 || resp.status === 429) {
            lastErr = new Error("Telegram stream returned HTTP " + resp.status);
          } else {
            throw new Error("Telegram stream returned HTTP " + resp.status);
          }
        } catch (err) {
          if (err && err.name === "AbortError") throw err;
          if (signal && signal.aborted) checkAbort();
          lastErr = err;
          if (err && /^Telegram stream returned HTTP [34]/.test(err.message) && !/HTTP 429/.test(err.message)) {
            throw err;
          }
        }
        if (attempt < maxRetries) {
          await sleep(retryDelayMs * (attempt + 1), signal);
        }
      }
      if (lastErr) throw lastErr;

      const cr = parseContentRange(resp.headers && resp.headers.get ? resp.headers.get("content-range") : "");
      const ct = (resp.headers && resp.headers.get ? resp.headers.get("content-type") : "") || "";

      if (resp.status === 416) {
        if (cr && cr.total > 0) total = cr.total;
        if (offset > 0 && (!total || offset >= total)) break;
        throw new Error("Telegram stream returned HTTP 416 Range Not Satisfiable");
      }

      if (resp.status === 206) {
        if (cr && cr.total > 0) total = cr.total;
        const ab = await resp.arrayBuffer();
        checkAbort();
        let bytes = new Uint8Array(ab);
        if (cr && cr.start >= 0 && cr.start < offset) {
          const skip = offset - cr.start;
          bytes = skip >= bytes.byteLength ? new Uint8Array(0) : bytes.subarray(skip);
        }
        if (bytes.byteLength === 0) {
          if (total > 0 && offset < total) {
            zeroReads++;
            if (zeroReads > maxRetries) {
              throw new Error("Telegram stream stopped early at byte " + offset + " of " + total);
            }
            await sleep(retryDelayMs * zeroReads, signal);
            continue;
          }
          break;
        }
        zeroReads = 0;
        if (total > 0 && offset + bytes.byteLength > total) {
          bytes = bytes.subarray(0, total - offset);
        }
        await onChunk(bytes, offset, total, ct);
        offset += bytes.byteLength;
        if (total > 0 && offset >= total) break;
        continue;
      }

      if (resp.status === 200) {
        const clHeader = resp.headers && resp.headers.get ? resp.headers.get("content-length") : "";
        const cl = parseInt(clHeader || "0", 10);
        if (cl > 0 && (!total || cl > total)) total = cl;

        if (resp.body && typeof resp.body.getReader === "function") {
          const reader = resp.body.getReader();
          let acc = [];
          let accLen = 0;
          const flush = async () => {
            if (accLen === 0) return;
            const merged = new Uint8Array(accLen);
            let pos = 0;
            for (const part of acc) {
              merged.set(part, pos);
              pos += part.byteLength;
            }
            acc = [];
            accLen = 0;
            await onChunk(merged, offset, total, ct);
            offset += merged.byteLength;
          };
          const skipTarget = offset;
          let skipped = 0;
          try {
            while (true) {
              checkAbort();
              const { done, value } = await reader.read();
              if (done) break;
              if (!value || value.byteLength === 0) continue;
              let piece = value instanceof Uint8Array ? value : new Uint8Array(value);
              if (skipped < skipTarget) {
                const needSkip = skipTarget - skipped;
                if (needSkip >= piece.byteLength) {
                  skipped += piece.byteLength;
                  continue;
                }
                piece = piece.subarray(needSkip);
                skipped = skipTarget;
              }
              acc.push(piece);
              accLen += piece.byteLength;
              if (accLen >= chunkSize) await flush();
            }
            await flush();
          } finally {
            try { reader.releaseLock(); } catch (e) { /* ignore */ }
          }
        } else {
          const ab = await resp.arrayBuffer();
          checkAbort();
          const full = new Uint8Array(ab);
          let pos = offset;
          while (pos < full.byteLength) {
            checkAbort();
            const slice = full.subarray(pos, Math.min(pos + chunkSize, full.byteLength));
            await onChunk(slice, offset, total || full.byteLength, ct);
            offset += slice.byteLength;
            pos += slice.byteLength;
          }
        }
        break;
      }

      throw new Error("Unexpected Telegram stream status: HTTP " + resp.status);
    }

    return { totalBytes: offset, totalSize: total || offset };
  }

  function resolveRelativeUrl(uri, baseUrl) {
    try { return new URL(String(uri || "").trim(), baseUrl).href; } catch (e) { return String(uri || "").trim(); }
  }

  function parseHlsMasterBestVariant(playlistText, baseUrl) {
    const lines = String(playlistText || "").split(/\r?\n/);
    let bestUrl = "";
    let bestScore = -1;
    let pendingScore = -1;
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (!line) continue;
      if (line.startsWith("#EXT-X-STREAM-INF:")) {
        const bwM = /BANDWIDTH=(\d+)/i.exec(line);
        const resM = /RESOLUTION=(\d+)x(\d+)/i.exec(line);
        const bw = bwM ? parseInt(bwM[1], 10) : 0;
        const height = resM ? parseInt(resM[2], 10) : 0;
        pendingScore = bw > 0 ? bw : height * 1000;
        continue;
      }
      if (line.startsWith("#")) continue;
      if (pendingScore >= 0) {
        const url = resolveRelativeUrl(line, baseUrl);
        if (pendingScore > bestScore || !bestUrl) {
          bestScore = pendingScore;
          bestUrl = url;
        }
        pendingScore = -1;
      }
    }
    return bestUrl;
  }

  function parseHlsMediaPlaylist(playlistText, baseUrl) {
    const lines = String(playlistText || "").split(/\r?\n/);
    let mapUri = "";
    const segments = [];
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (!line) continue;
      if (line.startsWith("#EXT-X-MAP:")) {
        const m = /URI="([^"]+)"/i.exec(line);
        if (m && m[1]) mapUri = resolveRelativeUrl(m[1], baseUrl);
        continue;
      }
      if (line.startsWith("#")) continue;
      segments.push(resolveRelativeUrl(line, baseUrl));
    }
    const unique = new Set(segments);
    if (mapUri) unique.add(mapUri);
    const singleFileUri = (unique.size === 1 && segments.length > 0) ? Array.from(unique)[0] : "";
    return { mapUri, segments, singleFileUri };
  }

  function decodeUtf8(buf) {
    if (typeof TextDecoder === "function") return new TextDecoder("utf-8").decode(buf);
    const u8 = new Uint8Array(buf);
    let out = "";
    for (let i = 0; i < u8.length; i++) out += String.fromCharCode(u8[i]);
    return out;
  }

  async function probeTelegramRangeUrl(url, fetchImpl, signal) {
    try {
      const resp = await fetchImpl(url, {
        method: "GET",
        credentials: "include",
        headers: { Range: "bytes=0-0" },
        signal,
      });
      if (!resp || resp.redirected || (resp.status !== 200 && resp.status !== 206)) return false;
      const ct = String((resp.headers && resp.headers.get("content-type")) || "").toLowerCase();
      if (ct.includes("text/html") || ct.includes("mpegurl")) return false;
      return true;
    } catch (e) {
      if (e && e.name === "AbortError") throw e;
      return false;
    }
  }

  async function resolveTelegramDownloadSource(rawUrl, fetchImpl, signal) {
    const baseMeta = parseTelegramStreamUrl(rawUrl);
    if (!isTelegramHlsPlaylistUrl(rawUrl)) {
      return { kind: "range", url: rawUrl, meta: baseMeta };
    }
    if (typeof fetchImpl !== "function") {
      throw new Error("Missing fetch implementation for Telegram HLS.");
    }
    // 1. If the HLS URL carries full Web K document metadata, try the direct
    // /k/stream/<json> virtual endpoint first (fast single-file Range stream).
    const directStream = telegramHlsToStreamUrl(rawUrl);
    if (directStream && await probeTelegramRangeUrl(directStream, fetchImpl, signal)) {
      return {
        kind: "range",
        url: directStream,
        meta: parseTelegramStreamUrl(directStream) || baseMeta,
      };
    }

    // 2. Otherwise fetch the M3U8 playlist through the page's Service Worker.
    let playlistUrl = rawUrl;
    let resp = await fetchImpl(playlistUrl, { method: "GET", credentials: "include", signal });
    if (!resp || resp.redirected || resp.status < 200 || resp.status >= 300) {
      throw new Error("Telegram Web HLS playlist returned HTTP " + (resp ? resp.status : "error") + ".");
    }
    let text = decodeUtf8(await resp.arrayBuffer());
    if (/#EXT-X-STREAM-INF/i.test(text)) {
      const best = parseHlsMasterBestVariant(text, playlistUrl);
      if (!best) throw new Error("Telegram Web HLS master playlist had no playable quality.");
      const bestDirect = telegramHlsToStreamUrl(best);
      if (bestDirect && await probeTelegramRangeUrl(bestDirect, fetchImpl, signal)) {
        return {
          kind: "range",
          url: bestDirect,
          meta: parseTelegramStreamUrl(bestDirect) || baseMeta,
        };
      }
      playlistUrl = best;
      resp = await fetchImpl(playlistUrl, { method: "GET", credentials: "include", signal });
      if (!resp || resp.redirected || resp.status < 200 || resp.status >= 300) {
        throw new Error("Telegram Web HLS quality playlist returned HTTP " + (resp ? resp.status : "error") + ".");
      }
      text = decodeUtf8(await resp.arrayBuffer());
    }

    const media = parseHlsMediaPlaylist(text, playlistUrl);
    if (media.singleFileUri && isTelegramStreamUrl(media.singleFileUri)) {
      if (await probeTelegramRangeUrl(media.singleFileUri, fetchImpl, signal)) {
        return {
          kind: "range",
          url: media.singleFileUri,
          meta: parseTelegramStreamUrl(media.singleFileUri) || baseMeta,
        };
      }
      const fallbackStream = telegramHlsToStreamUrl(media.singleFileUri);
      if (fallbackStream && await probeTelegramRangeUrl(fallbackStream, fetchImpl, signal)) {
        return {
          kind: "range",
          url: fallbackStream,
          meta: parseTelegramStreamUrl(fallbackStream) || baseMeta,
        };
      }
    }
    if (media.segments.length > 0) {
      return {
        kind: "segments",
        mapUri: media.mapUri,
        segments: media.segments,
        meta: baseMeta,
      };
    }
    throw new Error("Could not find video segments in Telegram Web HLS playlist.");
  }

  async function streamTelegramSegments(source, opts) {
    const o = opts || {};
    const fetchImpl = o.fetchImpl || (typeof fetch === "function" ? fetch.bind(globalThis) : null);
    if (typeof fetchImpl !== "function") throw new Error("Missing fetch implementation");
    const onChunk = o.onChunk;
    if (typeof onChunk !== "function") throw new Error("Missing onChunk callback");
    const signal = o.signal || null;
    const maxRetries = Math.max(0, o.maxRetries == null ? 3 : o.maxRetries);
    const retryDelayMs = Math.max(0, o.retryDelayMs == null ? 500 : o.retryDelayMs);

    const checkAbort = () => {
      if (signal && signal.aborted) {
        const err = new Error("Download cancelled");
        err.name = "AbortError";
        throw err;
      }
    };

    const uris = [];
    if (source.mapUri) uris.push(source.mapUri);
    for (const s of source.segments || []) uris.push(s);

    let offset = 0;
    const knownSize = Number(o.knownSize) > 0 ? Math.floor(Number(o.knownSize)) : 0;
    const mimeType = (source.meta && source.meta.mimeType) || "video/mp4";

    for (let i = 0; i < uris.length; i++) {
      checkAbort();
      let resp = null;
      let lastErr = null;
      for (let attempt = 0; attempt <= maxRetries; attempt++) {
        checkAbort();
        try {
          resp = await fetchImpl(uris[i], { method: "GET", credentials: "include", signal });
          if (resp && resp.status >= 200 && resp.status < 300 && !resp.redirected) {
            lastErr = null;
            break;
          }
          lastErr = new Error("Telegram HLS segment returned HTTP " + (resp ? resp.status : "error"));
        } catch (err) {
          if (err && err.name === "AbortError") throw err;
          lastErr = err;
        }
        if (attempt < maxRetries) await sleep(retryDelayMs * (attempt + 1), signal);
      }
      if (lastErr || !resp) throw lastErr || new Error("Telegram HLS segment failed");
      const bytes = new Uint8Array(await resp.arrayBuffer());
      checkAbort();
      if (bytes.byteLength > 0) {
        await onChunk(bytes, offset, knownSize, mimeType);
        offset += bytes.byteLength;
      }
    }
    return { totalBytes: offset, totalSize: offset };
  }

  const exported = {
    isTelegramWebHost,
    isTelegramDirectStreamUrl,
    isTelegramHlsPlaylistUrl,
    isTelegramHlsUrl,
    isTelegramStreamUrl,
    telegramHlsToStreamUrl,
    parseTelegramStreamUrl,
    parseHlsMasterBestVariant,
    parseHlsMediaPlaylist,
    resolveTelegramDownloadSource,
    streamTelegramSegments,
    sanitizeTelegramFileName,
    mimeToExt,
    formatBytesShort,
    formatTelegramLabel,
    parseContentRange,
    bytesToBase64,
    base64ToBytes,
    streamTelegramChunks,
  };
  if (typeof module !== "undefined" && module.exports) module.exports = exported;
  else {
    for (const k of Object.keys(exported)) root[k] = exported[k];
  }
})(typeof self !== "undefined" ? self : this);
