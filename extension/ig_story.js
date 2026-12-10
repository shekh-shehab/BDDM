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
  function efgTag(u) {
    let efg = "";
    try { efg = new URL(u).searchParams.get("efg") || ""; } catch (e) { return ""; }
    if (!efg) return "";
    try {
      const b64 = efg.replace(/-/g, "+").replace(/_/g, "/");
      const json = typeof atob === "function" ? atob(b64) : Buffer.from(b64, "base64").toString("utf8");
      const o = JSON.parse(json);
      return String((o && o.vencode_tag) || "");
    } catch (e) { return ""; }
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
  //   seen: CDN media requests the browser made [{url, kind, size, time}]
  // Returns { video, audio, source } or { photo: true } or null.
  function chooseStoryMedia(api, seen) {
    // A progressive MP4 with sound is one file: the simplest download.
    if (api && api.video && api.videoHasAudio) return { video: api.video, audio: "", source: "api" };
    // Otherwise the DASH video track, joined with the DASH audio by BDDM.
    if (api && api.dashVideo) return { video: api.dashVideo, audio: api.dashAudio || "", source: "api-dash" };
    if (api && api.video) return { video: api.video, audio: "", source: "api" };
    const list = (seen || []).filter((s) => s && isInstagramCdnUrl(s.url));
    const videos = list.filter((s) => s.kind === "video").sort((a, b) => (b.size || 0) - (a.size || 0));
    const audios = list.filter((s) => s.kind === "audio").sort((a, b) => (b.size || 0) - (a.size || 0));
    if (videos.length) return { video: videos[0].url, audio: audios.length ? audios[0].url : "", source: "network" };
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
