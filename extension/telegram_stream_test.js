// Node unit tests for extension/telegram_stream.js (item 204).
"use strict";

const assert = require("assert");
const crypto = require("crypto");
const tg = require("./telegram_stream.js");

function sha256(buf) {
  return crypto.createHash("sha256").update(buf).digest("hex");
}

function makePayload(size) {
  const out = Buffer.allocUnsafe(size);
  for (let i = 0; i < size; i++) out[i] = (i * 29 + (i >> 7) * 13) & 0xff;
  return out;
}

function mockHeaders(obj) {
  const map = new Map();
  for (const [k, v] of Object.entries(obj || {})) map.set(k.toLowerCase(), String(v));
  return { get: (k) => (map.has(k.toLowerCase()) ? map.get(k.toLowerCase()) : null) };
}

async function run() {
  // 1. Exact user error URL (raw & URL-encoded)
  const rawJson = '{"dcId":5,"location":{"_":"inputDocumentFileLocation","id":"6289457560307114078","access_hash":"1331171242454721451","file_reference":[5,0,0,0,0,221,76,115,182,0,0,2,191,107,41,225,206,227,246,11,30,118,86,233,92,121,128,133,136,138,221,53,64]},"size":151900402,"mimeType":"video/mp4","fileName":"class 5"}';
  const rawUrl = "https://web.telegram.org/k/stream/" + rawJson;
  const encUrl = "https://web.telegram.org/k/stream/" + encodeURIComponent(rawJson);

  assert.strictEqual(tg.isTelegramStreamUrl(rawUrl), true);
  assert.strictEqual(tg.isTelegramStreamUrl(encUrl), true);
  assert.strictEqual(tg.isTelegramStreamUrl("https://web.telegram.org/a/progressive/document501234567890"), true);
  assert.strictEqual(tg.isTelegramStreamUrl("https://web.telegram.org/k/#-1001234"), false);
  assert.strictEqual(tg.isTelegramStreamUrl("https://example.com/k/stream/foo"), false);

  for (const u of [rawUrl, encUrl]) {
    const meta = tg.parseTelegramStreamUrl(u);
    assert.ok(meta);
    assert.strictEqual(meta.variant, "webk");
    assert.strictEqual(meta.fileName, "class 5.mp4");
    assert.strictEqual(meta.size, 151900402);
    assert.strictEqual(meta.mimeType, "video/mp4");
    assert.strictEqual(meta.dcId, 5);
    assert.strictEqual(meta.docId, "6289457560307114078");
    const label = tg.formatTelegramLabel(meta);
    assert.ok(label.includes("Telegram Web") && label.includes("MP4") && label.includes("144.9 MB"), label);
    assert.ok(!label.includes("dcId"), "label must never show raw JSON");
  }

  // Truncated JSON fallback
  const truncUrl = 'https://web.telegram.org/k/stream/{"dcId":5,"size":151900402,"mimeType":"video/mp4","fileName":"class 5';
  const truncMeta = tg.parseTelegramStreamUrl(truncUrl);
  assert.strictEqual(truncMeta.fileName, "class 5.mp4");
  assert.strictEqual(truncMeta.size, 151900402);

  // Web A progressive URL
  const webAMeta = tg.parseTelegramStreamUrl("https://web.telegram.org/a/progressive/document998877?fileName=clip&mimeType=video/webm&size=5242880");
  assert.strictEqual(webAMeta.variant, "weba");
  assert.strictEqual(webAMeta.fileName, "clip.webm");
  assert.strictEqual(webAMeta.size, 5242880);

  // 2. Base64 round-trip on 1.5 MB buffer (verifies no stack overflow)
  const big = makePayload(1536 * 1024);
  const rt = tg.base64ToBytes(tg.bytesToBase64(big));
  assert.strictEqual(sha256(Buffer.from(rt)), sha256(big));

  // 3. streamTelegramChunks: SW-clamped 206 chunks (asks for 1 MB, SW only returns 384 KB)
  {
    const data = makePayload(2 * 1024 * 1024 + 12345);
    const swClamp = 384 * 1024;
    const received = [];
    let requests = 0;

    const res = await tg.streamTelegramChunks(encUrl, {
      chunkSize: 1024 * 1024,
      knownSize: data.length,
      retryDelayMs: 1,
      fetchImpl: async (_url, init) => {
        requests++;
        const m = /^bytes=(\d+)-(\d+)$/.exec(init.headers.Range);
        assert.ok(m, "Range header required");
        const start = parseInt(m[1], 10);
        const end = Math.min(start + swClamp - 1, data.length - 1);
        const slice = data.subarray(start, end + 1);
        return {
          status: 206,
          headers: mockHeaders({
            "Content-Range": "bytes " + start + "-" + end + "/" + data.length,
            "Content-Type": "video/mp4",
          }),
          arrayBuffer: async () => slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength),
        };
      },
      onChunk: async (bytes, offset, total) => {
        assert.strictEqual(total, data.length);
        assert.strictEqual(offset, received.reduce((s, b) => s + b.length, 0));
        received.push(Buffer.from(bytes));
      },
    });
    assert.strictEqual(res.totalBytes, data.length);
    assert.ok(requests >= 6, "expected multiple clamped requests");
    assert.strictEqual(sha256(Buffer.concat(received)), sha256(data));
  }

  // 4. streamTelegramChunks: SW returns aligned range starting earlier than requested offset
  {
    const data = makePayload(600 * 1024);
    const received = [];
    await tg.streamTelegramChunks(encUrl, {
      chunkSize: 200 * 1024,
      knownSize: data.length,
      retryDelayMs: 1,
      fetchImpl: async (_url, init) => {
        const m = /^bytes=(\d+)-(\d+)$/.exec(init.headers.Range);
        const reqStart = parseInt(m[1], 10);
        // Align start down by 32 KB to simulate aligned SW cache chunk
        const alignedStart = Math.max(0, reqStart - (reqStart > 0 ? 32 * 1024 : 0));
        const end = Math.min(reqStart + 150 * 1024 - 1, data.length - 1);
        const slice = data.subarray(alignedStart, end + 1);
        return {
          status: 206,
          headers: mockHeaders({
            "Content-Range": "bytes " + alignedStart + "-" + end + "/" + data.length,
          }),
          arrayBuffer: async () => slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength),
        };
      },
      onChunk: async (bytes, offset) => {
        assert.strictEqual(offset, received.reduce((s, b) => s + b.length, 0));
        received.push(Buffer.from(bytes));
      },
    });
    assert.strictEqual(sha256(Buffer.concat(received)), sha256(data));
  }

  // 5. streamTelegramChunks: 200 OK streamed via ReadableStream.getReader()
  {
    const data = makePayload(750 * 1024);
    const received = [];
    await tg.streamTelegramChunks(encUrl, {
      chunkSize: 256 * 1024,
      knownSize: 0,
      retryDelayMs: 1,
      fetchImpl: async () => {
        let pos = 0;
        return {
          status: 200,
          headers: mockHeaders({ "Content-Length": data.length, "Content-Type": "video/mp4" }),
          body: {
            getReader() {
              return {
                async read() {
                  if (pos >= data.length) return { done: true, value: undefined };
                  const next = Math.min(pos + 64 * 1024, data.length);
                  const chunk = new Uint8Array(data.subarray(pos, next));
                  pos = next;
                  return { done: false, value: chunk };
                },
                releaseLock() {},
              };
            },
          },
        };
      },
      onChunk: async (bytes, offset, total) => {
        assert.strictEqual(total, data.length);
        assert.strictEqual(offset, received.reduce((s, b) => s + b.length, 0));
        received.push(Buffer.from(bytes));
      },
    });
    assert.strictEqual(sha256(Buffer.concat(received)), sha256(data));
  }

  // 6. streamTelegramChunks: transient 503 retries succeed
  {
    const data = makePayload(300 * 1024);
    let failCount = 0;
    const received = [];
    await tg.streamTelegramChunks(encUrl, {
      chunkSize: 128 * 1024,
      knownSize: data.length,
      maxRetries: 3,
      retryDelayMs: 1,
      fetchImpl: async (_url, init) => {
        const m = /^bytes=(\d+)-(\d+)$/.exec(init.headers.Range);
        const start = parseInt(m[1], 10);
        if (start > 0 && failCount < 2) {
          failCount++;
          return { status: 503, headers: mockHeaders({}) };
        }
        const end = Math.min(parseInt(m[2], 10), data.length - 1);
        const slice = data.subarray(start, end + 1);
        return {
          status: 206,
          headers: mockHeaders({ "Content-Range": "bytes " + start + "-" + end + "/" + data.length }),
          arrayBuffer: async () => slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength),
        };
      },
      onChunk: async (bytes) => { received.push(Buffer.from(bytes)); },
    });
    assert.strictEqual(failCount, 2);
    assert.strictEqual(sha256(Buffer.concat(received)), sha256(data));
  }

  // 7. streamTelegramChunks: AbortController cancels immediately
  {
    const data = makePayload(512 * 1024);
    const ctrl = new AbortController();
    let chunks = 0;
    let aborted = false;
    try {
      await tg.streamTelegramChunks(encUrl, {
        chunkSize: 128 * 1024,
        knownSize: data.length,
        signal: ctrl.signal,
        fetchImpl: async (_url, init) => {
          const m = /^bytes=(\d+)-(\d+)$/.exec(init.headers.Range);
          const start = parseInt(m[1], 10);
          const end = Math.min(parseInt(m[2], 10), data.length - 1);
          const slice = data.subarray(start, end + 1);
          return {
            status: 206,
            headers: mockHeaders({ "Content-Range": "bytes " + start + "-" + end + "/" + data.length }),
            arrayBuffer: async () => slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength),
          };
        },
        onChunk: async () => {
          chunks++;
          if (chunks === 2) ctrl.abort();
        },
      });
    } catch (e) {
      aborted = e && e.name === "AbortError";
    }
    assert.strictEqual(aborted, true, "expected AbortError");
    assert.strictEqual(chunks, 2);
  }

  // 8. streamTelegramChunks: unknown total size ends cleanly on 416
  {
    const data = makePayload(250 * 1024);
    const received = [];
    const res = await tg.streamTelegramChunks(encUrl, {
      chunkSize: 100 * 1024,
      knownSize: 0,
      fetchImpl: async (_url, init) => {
        const m = /^bytes=(\d+)-(\d+)$/.exec(init.headers.Range);
        const start = parseInt(m[1], 10);
        if (start >= data.length) {
          return { status: 416, headers: mockHeaders({ "Content-Range": "bytes */" + data.length }) };
        }
        const end = Math.min(parseInt(m[2], 10), data.length - 1);
        const slice = data.subarray(start, end + 1);
        return {
          status: 206,
          headers: mockHeaders({ "Content-Range": "bytes " + start + "-" + end + "/*" }),
          arrayBuffer: async () => slice.buffer.slice(slice.byteOffset, slice.byteOffset + slice.byteLength),
        };
      },
      onChunk: async (bytes) => { received.push(Buffer.from(bytes)); },
    });
    assert.strictEqual(res.totalBytes, data.length);
    assert.strictEqual(sha256(Buffer.concat(received)), sha256(data));
  }


  // 9. Item 209: Telegram Web K HLS URL detection, conversion & resolution
  {
    const hlsUrl = "https://web.telegram.org/k/hls/" + encodeURIComponent(rawJson);
    const hlsQualUrl = "https://web.telegram.org/k/hls_quality_file/" + encodeURIComponent('{"docId":"9988"}');
    const hlsStreamUrl = "https://web.telegram.org/k/hls_stream/" + encodeURIComponent(rawJson);

    assert.strictEqual(tg.isTelegramStreamUrl(hlsUrl), true);
    assert.strictEqual(tg.isTelegramHlsUrl(hlsUrl), true);
    assert.strictEqual(tg.isTelegramHlsPlaylistUrl(hlsUrl), true);
    assert.strictEqual(tg.isTelegramHlsUrl(hlsQualUrl), true);
    assert.strictEqual(tg.isTelegramHlsPlaylistUrl(hlsQualUrl), true);
    assert.strictEqual(tg.isTelegramHlsUrl(hlsStreamUrl), true);
    assert.strictEqual(tg.isTelegramHlsPlaylistUrl(hlsStreamUrl), false);
    assert.strictEqual(tg.isTelegramDirectStreamUrl(encUrl), true);
    assert.strictEqual(tg.isTelegramDirectStreamUrl(hlsUrl), false);

    const hlsMeta = tg.parseTelegramStreamUrl(hlsUrl);
    assert.strictEqual(hlsMeta.fileName, "class 5.mp4");
    assert.strictEqual(hlsMeta.size, 151900402);
    assert.strictEqual(hlsMeta.isHls, true);

    const converted = tg.telegramHlsToStreamUrl(hlsUrl);
    assert.strictEqual(converted, encUrl);
    assert.strictEqual(tg.telegramHlsToStreamUrl(hlsQualUrl), "");

    // Master playlist picks highest bandwidth variant
    const master = [
      "#EXTM3U",
      "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360",
      "/k/hls_quality_file/low",
      "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080",
      "/k/hls_quality_file/high",
    ].join("\n");
    assert.strictEqual(
      tg.parseHlsMasterBestVariant(master, "https://web.telegram.org/k/hls/master"),
      "https://web.telegram.org/k/hls_quality_file/high"
    );

    // Media playlist with single fMP4 file + byte ranges
    const mediaSingle = [
      "#EXTM3U",
      '#EXT-X-MAP:URI="/k/hls_stream/doc1"',
      "#EXTINF:4.0,",
      "#EXT-X-BYTERANGE:1000@0",
      "/k/hls_stream/doc1",
      "#EXTINF:4.0,",
      "#EXT-X-BYTERANGE:1000@1000",
      "/k/hls_stream/doc1",
      "#EXT-X-ENDLIST",
    ].join("\n");
    const parsedSingle = tg.parseHlsMediaPlaylist(mediaSingle, "https://web.telegram.org/k/hls_quality_file/high");
    assert.strictEqual(parsedSingle.singleFileUri, "https://web.telegram.org/k/hls_stream/doc1");

    // resolveTelegramDownloadSource: prefers direct /k/stream/ when probe succeeds
    const resolvedDirect = await tg.resolveTelegramDownloadSource(hlsUrl, async (u, init) => {
      if (u === encUrl && init && init.headers && init.headers.Range === "bytes=0-0") {
        return { status: 206, redirected: false, headers: mockHeaders({ "Content-Type": "video/mp4", "Content-Range": "bytes 0-0/100" }), arrayBuffer: async () => new ArrayBuffer(1) };
      }
      return { status: 404, redirected: false, headers: mockHeaders({}), arrayBuffer: async () => new ArrayBuffer(0) };
    });
    assert.strictEqual(resolvedDirect.kind, "range");
    assert.strictEqual(resolvedDirect.url, encUrl);

    // resolveTelegramDownloadSource: falls back to master -> variant -> singleFileUri
    const resolvedPlaylist = await tg.resolveTelegramDownloadSource(hlsQualUrl, async (u) => {
      if (u === hlsQualUrl) {
        return { status: 200, redirected: false, headers: mockHeaders({ "Content-Type": "application/vnd.apple.mpegurl" }), arrayBuffer: async () => Buffer.from(master) };
      }
      if (u === "https://web.telegram.org/k/hls_quality_file/high") {
        return { status: 200, redirected: false, headers: mockHeaders({ "Content-Type": "application/vnd.apple.mpegurl" }), arrayBuffer: async () => Buffer.from(mediaSingle) };
      }
      if (u === "https://web.telegram.org/k/hls_stream/doc1") {
        return { status: 206, redirected: false, headers: mockHeaders({ "Content-Type": "video/mp4" }), arrayBuffer: async () => new ArrayBuffer(1) };
      }
      return { status: 404, redirected: false, headers: mockHeaders({}), arrayBuffer: async () => new ArrayBuffer(0) };
    });
    assert.strictEqual(resolvedPlaylist.kind, "range");
    assert.strictEqual(resolvedPlaylist.url, "https://web.telegram.org/k/hls_stream/doc1");

    // streamTelegramSegments: streams init map + segments in order
    const segChunks = [];
    const segRes = await tg.streamTelegramSegments({
      mapUri: "https://web.telegram.org/k/hls_stream/init",
      segments: ["https://web.telegram.org/k/hls_stream/s1", "https://web.telegram.org/k/hls_stream/s2"],
      meta: { mimeType: "video/mp4" },
    }, {
      retryDelayMs: 1,
      fetchImpl: async (u) => {
        const map = {
          "https://web.telegram.org/k/hls_stream/init": Buffer.from("INIT"),
          "https://web.telegram.org/k/hls_stream/s1": Buffer.from("-SEG1"),
          "https://web.telegram.org/k/hls_stream/s2": Buffer.from("-SEG2"),
        };
        const b = map[u];
        return { status: 200, redirected: false, headers: mockHeaders({ "Content-Type": "video/mp4" }), arrayBuffer: async () => b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength) };
      },
      onChunk: async (bytes) => { segChunks.push(Buffer.from(bytes)); },
    });
    assert.strictEqual(Buffer.concat(segChunks).toString("utf8"), "INIT-SEG1-SEG2");
    assert.strictEqual(segRes.totalBytes, 14);
  }

  console.log("telegram_stream_test.js: all 9 test groups passed");
}

run().catch((err) => {
  console.error(err);
  process.exit(1);
});
