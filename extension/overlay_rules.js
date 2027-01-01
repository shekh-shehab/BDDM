// BDDM: helpers for the on-video "Download with BDDM" button (item 71).
// Pure functions only — no listeners at load — so Node tests can require this
// file. The content script uses the show/skip/pick rules; the background
// script uses overlayClickTarget to choose the job URL.
(function (root) {
  "use strict";

  const MIN_DURATION = 30; // hide on videos shorter than this (ads, bumps)
  const MIN_WIDTH = 200;
  const MIN_HEIGHT = 120;

  // Specific player/ad markers. Avoid generic "ad" so "header", "load",
  // "pad" or "badge" in a class name do not hide a real video.
  const AD_CLASS_RE = /(^|[\s_-])(ad-showing|ytp-ad-player-overlay|ytp-ad-module|ytp-ad-text|ytp-ad-overlay|video-ads|ima-ad-container|ima-ads-container|advertisement|ad-container|adcontainer|sponsored-video|sponsoredvideo)([\s_-]|$)/i;
  const AD_ID_RE = /^(player-ads|google_ads|ad_container|adContainer|ima-ad-container)$/i;
  const AD_LABEL_RE = /\b(sponsored|advertisement|promo ad|commercial)\b/i;

  function isTinyPlayer(width, height) {
    const w = +width || 0, h = +height || 0;
    return w < MIN_WIDTH || h < MIN_HEIGHT;
  }

  // Live or not-yet-known duration is not treated as short.
  function isShortVideo(duration) {
    return Number.isFinite(duration) && duration > 0 && duration < MIN_DURATION;
  }

  function looksLikeAd(nodes) {
    for (const n of nodes || []) {
      if (AD_CLASS_RE.test(n.className || "")) return true;
      if (AD_ID_RE.test(n.id || "")) return true;
      const label = [n.ariaLabel, n.title, n.role].filter(Boolean).join(" ");
      if (AD_LABEL_RE.test(label)) return true;
    }
    return false;
  }

  function isVisibleEnough(visibleRatio, width, height) {
    if (isTinyPlayer(width, height)) return false;
    return (visibleRatio || 0) >= 0.25;
  }

  // YouTube Shorts, Instagram Reels, TikTok and Facebook Reels are often
  // under 30 seconds on purpose. The short-clip skip is for ads and bumps
  // on regular pages, not for these players.
  const SHORT_FORM_TAG_RE = /^(ytd-reel-video-renderer|ytd-shorts|ytd-reel-player-overlay-renderer)$/i;
  function isShortFormVideo(v) {
    const url = String((v && v.pageUrl) || "");
    if (/\/shorts\//i.test(url)) return true;
    if (/tiktok\.com\//i.test(url)) return true;
    if (/\/(reel|reels)\//i.test(url)) return true;
    // Item 188: Instagram also opens reels on /p/<code>/ pages, with or
    // without the username (/<user>/p/<code>/).
    if (/^https?:\/\/(?:[\w-]+\.)*instagram\.com\/(?:[\w.-]+\/)?p\/[\w-]+/i.test(url)) return true;
    if (instagramStoryPage(url)) return true;
    for (const n of (v && v.ancestors) || []) {
      if (SHORT_FORM_TAG_RE.test(n.tagName || n.tag || "")) return true;
    }
    return false;
  }

  // Item 190: Instagram story pages: the story archive
  // (/stories/archive/<id>/), a user's stories (/stories/<user>/ and
  // /stories/<user>/<id>/) and highlights (/stories/highlights/<id>/).
  // yt-dlp cannot read the archive, so the extension sends the story's own
  // media file (ig_story.js) instead of the page address.
  function instagramStoryPage(href) {
    let u;
    try { u = new URL(String(href || "")); } catch (e) { return null; }
    if (!/^https?:$/.test(u.protocol)) return null;
    const host = u.hostname.toLowerCase().replace(/^(www|m)\./, "");
    if (host !== "instagram.com") return null;
    const m = /^\/stories\/(?:(archive|highlights)(?:\/(\d+))?|([A-Za-z0-9._]+)(?:\/(\d+))?)\/?$/.exec(u.pathname);
    if (!m) return null;
    if (m[1]) return { kind: m[1], id: m[2] || "" };
    if (/^(me|create)$/i.test(m[3])) return null;
    return { kind: "user", user: m[3], id: m[4] || "" };
  }

  // A button is offered on a visible, reasonably large video that is not
  // an ad and not a very short clip (unless it is a Short / Reel).
  function shouldShowButton(v) {
    if (!v) return false;
    if (v.isAd || looksLikeAd(v.ancestors)) return false;
    if (isTinyPlayer(v.width, v.height)) return false;
    if (isShortVideo(v.duration) && !isShortFormVideo(v)) return false;
    if (!isVisibleEnough(v.visibleRatio, v.width, v.height) && !v.hovered) return false;
    if (v.hidden) return false;
    return true;
  }

  // In a scrolling feed, follow the hovered video, then the playing one,
  // and stick to the current choice so the button does not flicker.
  function pickActiveVideo(videos, state) {
    const list = (videos || []).filter((v) => v && v.eligible && (v.visible || v.hovered));
    if (!list.length) return null;
    const hovered = list.find((v) => v.hovered);
    if (hovered) return hovered.id;
    const stickyId = state && state.stickyId;
    if (stickyId) {
      const cur = list.find((v) => v.id === stickyId);
      if (cur && (cur.playing || (cur.visibleRatio || 0) >= 0.4)) return cur.id;
    }
    const playing = list.filter((v) => v.playing).sort((a, b) => (b.visibleRatio || 0) - (a.visibleRatio || 0));
    if (playing[0]) return playing[0].id;
    return list.slice().sort((a, b) => (b.visibleRatio || 0) - (a.visibleRatio || 0))[0].id;
  }

  function isHttpUrl(u) {
    return /^https?:\/\//i.test(u || "");
  }

  function isBlobOrMediaSrc(u) {
    return /^(blob:|mediasource:|data:)/i.test(u || "");
  }

  // Choose the URL sent to BDDM when the on-video button is clicked.
  // Page-flow sites (YouTube, Facebook, Instagram, ...) always get the
  // page (or embed/permalink) URL, not the media fragment. Other sites
  // get a detected HLS/DASH/file stream, or the video's own http(s) src.
  function overlayClickTarget(input, isVideoPage) {
    const info = typeof isVideoPage === "function" ? isVideoPage
      : (typeof videoPageInfo === "function" ? videoPageInfo : function () { return false; });
    const tab = (input && input.tabUrl) || "";
    const frame = (input && input.frameUrl) || "";
    const candidates = [frame, tab, (input && input.canonicalUrl) || "", (input && input.nearbyUrl) || ""];
    for (const u of candidates) {
      if (u && info(u)) return { url: u, reason: "page", page: true };
    }
    const list = (input && input.list) || [];
    const src = (input && input.videoSrc) || "";
    if (src && !isBlobOrMediaSrc(src)) {
      const hit = list.find((x) => x && x.url === src);
      if (hit) return { url: hit.url, kind: hit.kind || "", reason: "detected" };
    }
    const stream = list.find((x) => x && (x.kind === "hls" || x.kind === "dash" || x.kind === "telegram"))
      || list.find((x) => x && x.kind === "file");
    if (stream) return { url: stream.url, kind: stream.kind, reason: "detected" };
    if (src && isHttpUrl(src) && !isBlobOrMediaSrc(src)) {
      return { url: src, kind: "file", reason: "src", dialog: true };
    }
    return { url: "", reason: "none" };
  }


  function formatBytes(bytes) {
    const n = Number(bytes) || 0;
    if (n <= 0 || !Number.isFinite(n)) return "";
    const units = ["B", "KB", "MB", "GB", "TB"];
    let i = 0, v = n;
    while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
    return (v >= 100 || i === 0 ? v.toFixed(0) : v.toFixed(1)) + " " + units[i];
  }

  function formatBitrate(bps) {
    const n = Number(bps) || 0;
    if (n <= 0 || !Number.isFinite(n)) return "";
    if (n >= 1000000) return (n / 1000000).toFixed(1) + " Mbps";
    if (n >= 1000) return Math.round(n / 1000) + " Kbps";
    return Math.round(n) + " bps";
  }

  function estimateStreamBytes(bandwidth, durationSec) {
    const bw = Number(bandwidth) || 0;
    const dur = Number(durationSec) || 0;
    if (bw <= 0 || !Number.isFinite(dur) || dur <= 0 || dur > 86400 * 7) return 0;
    return Math.round((bw * dur) / 8);
  }

  function guessQualityBadge(url, kind) {
    if (kind === "hls") return "HLS";
    if (kind === "dash") return "DASH";
    if (kind === "telegram") return "Telegram";
    if (kind === "embed") return "Embed";
    if (kind === "page") return "Video";
    try {
      const p = new URL(url).pathname.toLowerCase();
      const m = /\.(mp4|webm|mkv|mov|m4v|ts|flv|avi|mp3|m4a|ogg)$/.exec(p);
      if (m) return m[1].toUpperCase();
    } catch (e) {}
    return "Video";
  }

  function shortUrlTitle(u) {
    try {
      const x = new URL(u);
      const seg = decodeURIComponent(x.pathname.split("/").filter(Boolean).pop() || "");
      if (seg && seg.length > 2) return seg.length > 64 ? seg.slice(0, 61) + "..." : seg;
      return x.hostname.replace(/^www\./, "");
    } catch (e) {
      return String(u || "Video").slice(0, 64);
    }
  }

  // Item 222 & 223: build the IDM-style menu list for the overlay button.
  // Lists every video/stream found for the tab, expanding HLS master variants
  // with resolution and approximate size/bitrate where available.
  function buildOverlayMenuItems(input, isVideoPage) {
    const info = typeof isVideoPage === "function" ? isVideoPage
      : (typeof videoPageInfo === "function" ? videoPageInfo : function () { return false; });
    const tabUrl = (input && input.tabUrl) || "";
    const frameUrl = (input && input.frameUrl) || "";
    const canonicalUrl = (input && input.canonicalUrl) || "";
    const nearbyUrl = (input && input.nearbyUrl) || "";
    const videoSrc = (input && input.videoSrc) || "";
    const baseTitle = String((input && input.title) || "").trim();
    const fallbackThumb = safeThumbnail(input && input.thumbnail);
    const duration = Number(input && input.duration);
    const list = Array.isArray(input && input.list) ? input.list : [];

    const items = [];
    const seen = new Set();
    function pushItem(it) {
      const key = (it.sendUrl || it.url) + "|" + (it.quality || "") + "|" + (it.kind || "");
      if (seen.has(key)) return;
      seen.add(key);
      it.id = "m" + items.length;
      it.thumbnail = safeThumbnail(it.thumbnail) || fallbackThumb;
      items.push(it);
    }

    // 1. Page-flow sites (YouTube, Vimeo, TikTok, Instagram, Facebook, ...)
    const pageCandidates = [frameUrl, tabUrl, canonicalUrl, nearbyUrl];
    let matchedPageUrl = "";
    for (const u of pageCandidates) {
      if (u && info(u)) {
        matchedPageUrl = u;
        let siteLabel = "Video";
        try {
          const h = new URL(u).hostname.replace(/^(www|m|mobile)\./i, "");
          siteLabel = h.split(".")[0];
          siteLabel = siteLabel.charAt(0).toUpperCase() + siteLabel.slice(1);
        } catch (e) {}
        pushItem({
          url: u,
          sendUrl: u,
          kind: "page",
          title: baseTitle || shortUrlTitle(u),
          quality: siteLabel,
          meta: "Choose quality in BDDM",
          sizeBytes: 0,
          bandwidth: 0,
          height: 0,
          encrypted: false,
          separateAudio: false,
          frame: frameUrl,
          masterUrl: "",
          thumbnail: fallbackThumb,
        });
        break;
      }
    }

    // Page-flow sites (YouTube, Vimeo, TikTok, Instagram, Facebook, ...) use
    // BDDM's quality window for the page URL rather than raw media fragments.
    if (matchedPageUrl) return items;

    // 2. Streams and files detected on this tab
    for (const v of list) {
      if (!v || !v.url) continue;
      if (v.kind === "page") {
        if (v.url === matchedPageUrl) continue;
        pushItem({
          url: v.url,
          sendUrl: v.url,
          kind: "page",
          title: v.title || baseTitle || shortUrlTitle(v.url),
          quality: "Video",
          meta: "Choose quality in BDDM",
          sizeBytes: 0,
          bandwidth: 0,
          height: 0,
          encrypted: false,
          separateAudio: false,
          frame: v.frame || frameUrl,
          masterUrl: "",
          thumbnail: v.thumbnail || fallbackThumb,
        });
        continue;
      }
      if (v.kind === "hls" && Array.isArray(v.variants) && v.variants.length > 0) {
        const vTitle = v.title || baseTitle || shortUrlTitle(v.url);
        for (const vr of v.variants) {
          if (!vr || !vr.url) continue;
          const estBytes = estimateStreamBytes(vr.bandwidth, duration);
          const parts = [];
          if (estBytes > 0) parts.push("~" + formatBytes(estBytes));
          if (vr.bandwidth > 0) parts.push(formatBitrate(vr.bandwidth));
          if (vr.separateAudio) parts.push("HLS · Audio merged in BDDM");
          else if (!parts.length) parts.push("HLS stream");
          if (v.encrypted) parts.push("Encrypted");
          pushItem({
            url: vr.url,
            // Separate audio track: send master URL so BDDM merges audio + video cleanly.
            sendUrl: vr.separateAudio ? v.url : vr.url,
            kind: "hls",
            title: vTitle,
            quality: vr.label || (vr.height ? vr.height + "p" : "HLS"),
            meta: parts.join(" · "),
            sizeBytes: estBytes,
            bandwidth: vr.bandwidth || 0,
            height: vr.height || 0,
            encrypted: !!v.encrypted,
            separateAudio: !!vr.separateAudio,
            frame: v.frame || frameUrl,
            masterUrl: v.url,
            thumbnail: v.thumbnail || fallbackThumb,
          });
        }
        continue;
      }
      const sizeBytes = Number(v.size) || 0;
      const parts = [];
      if (sizeBytes > 0) parts.push(formatBytes(sizeBytes));
      if (v.label) parts.push(v.label);
      else parts.push(v.kind === "hls" ? "HLS stream" : v.kind === "dash" ? "DASH stream" : "Video file");
      pushItem({
        url: v.url,
        sendUrl: v.url,
        kind: v.kind || "file",
        title: v.title || baseTitle || shortUrlTitle(v.url),
        quality: guessQualityBadge(v.url, v.kind),
        meta: parts.join(" · "),
        sizeBytes,
        bandwidth: 0,
        height: 0,
        encrypted: !!v.encrypted,
        separateAudio: false,
        frame: v.frame || frameUrl,
        masterUrl: "",
        thumbnail: v.thumbnail || fallbackThumb,
      });
    }

    // 3. Direct http(s) <video> src if not already listed
    if (videoSrc && isHttpUrl(videoSrc) && !isBlobOrMediaSrc(videoSrc)) {
      if (!items.some((x) => x.url === videoSrc || x.sendUrl === videoSrc)) {
        pushItem({
          url: videoSrc,
          sendUrl: videoSrc,
          kind: "file",
          title: baseTitle || shortUrlTitle(videoSrc),
          quality: guessQualityBadge(videoSrc, "file"),
          meta: "Direct video",
          sizeBytes: 0,
          bandwidth: 0,
          height: 0,
          encrypted: false,
          separateAudio: false,
          frame: frameUrl,
          masterUrl: "",
          thumbnail: fallbackThumb,
        });
      }
    }

    return items;
  }

  function safeThumbnail(raw, maxLen) {
    const s = String(raw || "").trim();
    const cap = maxLen || 512 * 1024;
    if (!s || s.length > cap) return "";
    if (/^data:image\/(png|jpe?g|webp|gif);/i.test(s)) return s;
    if (/^https?:\/\//i.test(s) && !/\s/.test(s)) return s;
    return "";
  }

  // Item 140: hide the overlay for one video until the page address changes.
  // A hash-only change is still the same page. A new video id on the same
  // page can show the button again.
  function dismissPageKey(href) {
    return String(href || "").split("#")[0];
  }

  function newDismissedSet() {
    return { ids: Object.create(null), page: "" };
  }

  function syncDismissedPage(store, href) {
    if (!store) return "";
    const page = dismissPageKey(href);
    if (store.page !== page) {
      store.ids = Object.create(null);
      store.page = page;
    }
    return page;
  }

  function markOverlayDismissed(store, id, href) {
    syncDismissedPage(store, href);
    if (id) store.ids[id] = true;
  }

  function isOverlayDismissed(store, id, href) {
    syncDismissedPage(store, href);
    return !!(id && store.ids && store.ids[id]);
  }

  const api = {
    MIN_DURATION,
    MIN_WIDTH,
    MIN_HEIGHT,
    AD_CLASS_RE,
    isTinyPlayer,
    isShortVideo,
    isShortFormVideo,
    looksLikeAd,
    isVisibleEnough,
    shouldShowButton,
    pickActiveVideo,
    isHttpUrl,
    isBlobOrMediaSrc,
    overlayClickTarget,
    formatBytes,
    formatBitrate,
    estimateStreamBytes,
    buildOverlayMenuItems,
    safeThumbnail,
    instagramStoryPage,
    dismissPageKey,
    newDismissedSet,
    markOverlayDismissed,
    isOverlayDismissed,
  };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else {
    for (const k of Object.keys(api)) root[k] = api[k];
  }
})(typeof self !== "undefined" ? self : this);
