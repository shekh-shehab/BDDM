// BDDM item 190: Instagram story pages (story archive, a user's stories,
// highlights). yt-dlp cannot read the archive, so the extension finds the
// story's own media file and BDDM downloads that file directly.
// Pure functions only, so Node tests can require this file. The content
// script (overlay.js) and the background (ig_story_bg.js) both use it.
(function (root) {
  "use strict";

  const IG_APP_ID = "936619743392459"; // Instagram web's public app id
  const CDN_HOST_RE = /(^|\.)(cdninstagram\.com|fbcdn\.net)$/i;

  function storyOf(href) {
    const f = typeof instagramStoryPage === "function" ? instagramStoryPage
      : (typeof module !== "undefined" ? require("./overlay_rules.js").instagramStoryPage : null);
    return f ? f(href) : null;
  }

  function isInstagramCdnUrl(u) {
    try {
      const x = new URL(u);
      return /^https?:$/.test(x.protocol) && CDN_HOST_RE.test(x.hostname);
    } catch (e) { return false; }
  }

  // Instagram's CDN links carry the encoding in "efg" (base64 JSON with
  // vencode_tag). Audio tracks have "audio" in that tag.
  function efgInfo(u) {
    let efg = "";
    try { efg = new URL(u).searchParams.get("efg") || ""; } catch (e) { return {}; }
    if (!efg) return {};
    try {
      const b64 = efg.replace(/-/g, "+").replace(/_/g, "/");
      const json = typeof atob === "function" ? atob(b64) : Buffer.from(b64, "base64").toString("utf8");
      const o = JSON.parse(json);
      return o && typeof o === "object" ? o : {};
    } catch (e) { return {}; }
  }

  function efgTag(u) {
    return String(efgInfo(u).vencode_tag || "");
  }

  // The video and the audio track of one story share the same asset id in
  // their "efg" (so they can be paired), and it has the story's length.
  function igAssetId(u) {
    const o = efgInfo(u);
    const id = o.xpv_asset_id != null ? o.xpv_asset_id : o.video_id;
    return id != null && id !== "" ? String(id) : "";
  }

  function igDuration(u) {
    const n = Number(efgInfo(u).duration_s);
    return Number.isFinite(n) && n > 0 ? n : 0;
  }

  // The browser's player asks for a media file in pieces, with the byte
  // range in the address (...mp4?...&bytestart=1004&byteend=80696). Such an
  // address returns only that piece, which is not a playable file. Without
  // the two parameters the same address returns the whole track.
  // Returns { url, start, end } (start/end -1 when there was no range).
  function stripByteRange(u) {
    let x;
    try { x = new URL(u); } catch (e) { return { url: String(u || ""), start: -1, end: -1 }; }
    const b = x.searchParams.get("bytestart");
    const e = x.searchParams.get("byteend");
    if (b === null && e === null) return { url: x.href, start: -1, end: -1 };
    x.searchParams.delete("bytestart");
    x.searchParams.delete("byteend");
    const start = /^\d+$/.test(b || "") ? parseInt(b, 10) : -1;
    const end = /^\d+$/.test(e || "") ? parseInt(e, 10) : -1;
    return { url: x.href, start, end };
  }

  // Remembers one CDN media response in a tab's list. Pieces of the same
  // file are one entry (address without the byte range); its size is the
  // furthest byte seen or the file size the server reported.
  //   info: { url, kind, contentType, status, contentLength, contentRangeTotal, now }
  function noteSeen(list, info, max) {
    const r = stripByteRange(info.url);
    let size = -1;
    if (info.contentRangeTotal > 0) size = info.contentRangeTotal;
    else if (r.end >= 0) size = r.end + 1;
    else if (info.status === 200 && info.contentLength >= 0) size = info.contentLength;
    const kind = info.kind || igTrackKind(r.url, info.contentType) || "video";
    let e = list.find((x) => x.url === r.url);
    if (e) {
      e.time = info.now;
      if (size > e.size) e.size = size;
    } else {
      e = { url: r.url, kind, size, time: info.now, asset: igAssetId(r.url), dur: igDuration(r.url) };
      list.push(e);
      if (max && list.length > max) list.shift();
    }
    return e;
  }

  // "audio", "video" or "" (unknown) for a CDN media link.
  function igTrackKind(u, contentType) {
    const ct = String(contentType || "").toLowerCase();
    if (ct.startsWith("audio/")) return "audio";
    const tag = efgTag(u).toLowerCase();
    if (/audio|heaac/.test(tag)) return "audio";
    if (ct.startsWith("video/")) return "video";
    if (tag) return "video";
    return "";
  }

  function decodeXml(s) {
    return String(s || "").replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">")
      .replace(/&quot;/g, '"').replace(/&#39;/g, "'");
  }

  function attr(attrs, name) {
    const m = new RegExp("\\s" + name + '="([^"]*)"').exec(attrs);
    return m ? m[1] : "";
  }

  // Representations of an Instagram DASH manifest: the best video and the
  // best audio (BaseURL is the whole track as one fragmented MP4).
  function parseDashManifest(xml) {
    const text = String(xml || "");
    const reps = [];
    const re = /<Representation\b([^>]*)>([\s\S]*?)<\/Representation>/g;
    let m;
    while ((m = re.exec(text))) {
      const base = /<BaseURL>([^<]+)<\/BaseURL>/.exec(m[2]);
      if (!base) continue;
      const url = decodeXml(base[1]).trim();
      if (!/^https?:\/\//i.test(url)) continue;
      reps.push({
        mime: attr(m[1], "mimeType").toLowerCase(),
        height: parseInt(attr(m[1], "height") || "0", 10) || 0,
        bandwidth: parseInt(attr(m[1], "bandwidth") || "0", 10) || 0,
        url,
      });
    }
    const byBest = (a, b) => (b.height - a.height) || (b.bandwidth - a.bandwidth);
    const video = reps.filter((r) => r.mime.startsWith("video/")).sort(byBest)[0] || null;
    const audio = reps.filter((r) => r.mime.startsWith("audio/")).sort((a, b) => b.bandwidth - a.bandwidth)[0] || null;
    return { video, audio };
  }

  // One media item from Instagram's JSON (media info, story tray):
  // { id, video, videoHeight, videoHasAudio, dashVideo, dashVideoHeight, dashAudio, photo }
  function mediaFromItem(item) {
    if (!item || typeof item !== "object") return null;
    const out = {
      id: String(item.pk || item.id || "").split("_")[0],
      video: "", videoHeight: 0, videoHasAudio: item.has_audio !== false,
      dashVideo: "", dashVideoHeight: 0, dashAudio: "", photo: false,
    };
    const vers = Array.isArray(item.video_versions) ? item.video_versions.filter((v) => v && /^https?:\/\//i.test(v.url || "")) : [];
    vers.sort((a, b) => (b.height || 0) - (a.height || 0) || (b.width || 0) - (a.width || 0));
    if (vers.length) {
      out.video = vers[0].url;
      out.videoHeight = vers[0].height || 0;
    }
    if (typeof item.video_dash_manifest === "string" && item.video_dash_manifest) {
      const d = parseDashManifest(item.video_dash_manifest);
      if (d.video) { out.dashVideo = d.video.url; out.dashVideoHeight = d.video.height; }
      if (d.audio) out.dashAudio = d.audio.url;
    }
    if (!out.video && !out.dashVideo) {
      // media_type 1 = photo.
      out.photo = item.media_type === 1 || !!(item.image_versions2 && !item.video_versions);
    }
    return out;
  }

  // Finds the media item with this id anywhere in a JSON answer
  // (items[], reels{}.items[], nested objects).
  function findMediaItem(data, id) {
    const want = String(id || "");
    const seen = new Set();
    const stack = [data];
    let steps = 0;
    while (stack.length && steps < 20000) {
      const n = stack.pop();
      steps++;
      if (!n || typeof n !== "object" || seen.has(n)) continue;
      seen.add(n);
      if (!Array.isArray(n)) {
        const pk = String(n.pk || "").split("_")[0];
        const nid = String(n.id || "").split("_")[0];
        const hasMedia = Array.isArray(n.video_versions) || typeof n.video_dash_manifest === "string" || n.media_type != null;
        if (hasMedia && want && (pk === want || nid === want)) return n;
      }
      for (const k of Object.keys(n)) {
        const v = n[k];
        if (v && typeof v === "object") stack.push(v);
      }
    }
    return null;
  }

  // Chooses what BDDM downloads.
  //   api: mediaFromItem() of the story, or null
  //   seen: CDN media the browser loaded [{url, kind, size, time, asset, dur}]
  //   hintDuration: the length (seconds) of the video the page is playing
  // Returns { video, audio, source } or { photo: true } or null.
  function chooseStoryMedia(api, seen, hintDuration) {
    // A progressive MP4 with sound is one file: the simplest download.
    if (api && api.video && api.videoHasAudio) return { video: api.video, audio: "", source: "api" };
    // Otherwise the DASH video track, joined with the DASH audio by BDDM.
    if (api && api.dashVideo) return { video: api.dashVideo, audio: api.dashAudio || "", source: "api-dash" };
    if (api && api.video) return { video: api.video, audio: "", source: "api" };
    const list = (seen || []).filter((s) => s && isInstagramCdnUrl(s.url));
    // One group per story: its video and audio tracks share the asset id.
    const groups = new Map();
    for (const e of list) {
      const key = e.asset || "";
      let g = groups.get(key);
      if (!g) { g = { video: null, audio: null, last: 0, dur: 0 }; groups.set(key, g); }
      const slot = e.kind === "audio" ? "audio" : "video";
      if (!g[slot] || (e.size || 0) > (g[slot].size || 0)) g[slot] = e;
      if (e.time > g.last) g.last = e.time;
      if (e.dur) g.dur = e.dur;
    }
    let cands = [...groups.values()].filter((g) => g.video);
    if (hintDuration > 0) {
      const near = cands.filter((g) => g.dur && Math.abs(g.dur - hintDuration) <= 1.5);
      if (near.length) cands = near;
    }
    cands.sort((a, b) => b.last - a.last);
    if (cands.length) {
      const g = cands[0];
      return { video: g.video.url, audio: g.audio ? g.audio.url : "", source: "network" };
    }
    if (api && api.photo) return { photo: true };
    return null;
  }

  function storyFileName(story, id) {
    const n = String(id || (story && story.id) || "").replace(/\D/g, "");
    const what = story && story.kind === "highlights" ? "highlight" : "story";
    return "Instagram " + what + (n ? " " + n : "") + ".mp4";
  }

  const api = {
    IG_APP_ID,
    storyOf,
    isInstagramCdnUrl,
    efgTag,
    efgInfo,
    igAssetId,
    igDuration,
    stripByteRange,
    noteSeen,
    igTrackKind,
    parseDashManifest,
    mediaFromItem,
    findMediaItem,
    chooseStoryMedia,
    storyFileName,
  };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else for (const k of Object.keys(api)) root[k] = api[k];
})(typeof self !== "undefined" ? self : this);
