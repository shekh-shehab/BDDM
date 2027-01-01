// Node tests for the on-video Download button (item 71). Run: node overlay_rules_test.js
"use strict";
const t = require("./overlay_rules");
const sites = require("./hls_capture");
let failed = 0;
function eq(name, got, want) {
  if (got !== want) {
    console.error("FAIL " + name + ": got " + JSON.stringify(got) + " want " + JSON.stringify(want));
    failed++;
  }
}
function ok(name, cond) {
  if (!cond) { console.error("FAIL " + name); failed++; }
}

function vis(over) {
  return Object.assign({
    id: "v1", width: 640, height: 360, duration: 120, visibleRatio: 1,
    playing: true, visible: true, hovered: false, hidden: false, isAd: false, ancestors: [],
  }, over);
}

// --- skip tiny players, short clips, ads
eq("tiny width skipped", t.isTinyPlayer(160, 200), true);
eq("tiny height skipped", t.isTinyPlayer(400, 90), true);
eq("normal player is not tiny", t.isTinyPlayer(640, 360), false);
eq("15s is short", t.isShortVideo(15), true);
eq("29.9s is short", t.isShortVideo(29.9), true);
eq("30s is kept", t.isShortVideo(30), false);
eq("movie length is kept", t.isShortVideo(7200), false);
eq("unknown duration is not short", t.isShortVideo(NaN), false);
eq("live Infinity is not short", t.isShortVideo(Infinity), false);
eq("zero is not short", t.isShortVideo(0), false);

eq("show playing movie", t.shouldShowButton(vis()), true);
eq("hide short clip", t.shouldShowButton(vis({ duration: 12 })), false);
eq("16s YouTube Short is shown (bug 88)", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.youtube.com/shorts/TGmbyMF8geU",
})), true);
eq("40s YouTube Short is shown", t.shouldShowButton(vis({
  duration: 40, pageUrl: "https://www.youtube.com/shorts/x83KdajJXmA",
})), true);
eq("16s regular watch page stays hidden", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.youtube.com/watch?v=TGmbyMF8geU",
})), false);
eq("16s Short detected from reel renderer tag", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.youtube.com/",
  ancestors: [{ tagName: "ytd-reel-video-renderer", className: "", id: "" }],
})), true);
eq("16s Instagram reel is shown", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.instagram.com/reel/abc/",
})), true);
eq("16s TikTok is shown", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.tiktok.com/@user/video/123",
})), true);

// --- item 188: Instagram reels that open on /p/<code>/ pages
eq("16s Instagram reel on /p/ page is shown", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.instagram.com/p/ABC/",
})), true);
eq("16s Instagram reel on /<user>/p/ page is shown", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.instagram.com/someone/p/ABC/",
})), true);
eq("16s Instagram reel on /p/ page with query is shown", t.shouldShowButton(vis({
  duration: 16, pageUrl: "https://www.instagram.com/p/ABC/?img_index=1",
})), true);
eq("isShortForm Instagram /p/", t.isShortFormVideo({ pageUrl: "https://instagram.com/p/Cxyz_1-2/" }), true);
// --- item 190: Instagram story pages keep the button for short stories
eq("short-form: Instagram story archive", t.isShortFormVideo({ pageUrl: "https://www.instagram.com/stories/archive/18062334638675455/" }), true);
eq("14s Instagram story archive is shown", t.shouldShowButton(vis({
  duration: 14, pageUrl: "https://www.instagram.com/stories/archive/18062334638675455/",
})), true);
eq("14s Instagram user story is shown", t.shouldShowButton(vis({
  duration: 14, pageUrl: "https://www.instagram.com/stories/someone/3570766765028588805/",
})), true);
eq("story page: archive with id", JSON.stringify(t.instagramStoryPage("https://www.instagram.com/stories/archive/18062334638675455/")), JSON.stringify({ kind: "archive", id: "18062334638675455" }));
eq("story page: user story", JSON.stringify(t.instagramStoryPage("https://www.instagram.com/stories/someone/3570766765028588805/")), JSON.stringify({ kind: "user", user: "someone", id: "3570766765028588805" }));
eq("story page: highlight", JSON.stringify(t.instagramStoryPage("https://www.instagram.com/stories/highlights/18090946048123978/")), JSON.stringify({ kind: "highlights", id: "18090946048123978" }));
eq("not a story page: stories tray", t.instagramStoryPage("https://www.instagram.com/stories/me/"), null);
eq("not a story page: reel", t.instagramStoryPage("https://www.instagram.com/reel/abc/"), null);
eq("not a story page: other site", t.instagramStoryPage("https://example.com/stories/archive/1/"), null);
eq("not short-form: other site /p/ page", t.isShortFormVideo({ pageUrl: "https://example.com/p/abc/" }), false);
eq("not short-form: Instagram profile", t.isShortFormVideo({ pageUrl: "https://www.instagram.com/someone/" }), false);
eq("isShortForm YouTube Shorts URL", t.isShortFormVideo({ pageUrl: "https://www.youtube.com/shorts/TGmbyMF8geU" }), true);
eq("isShortForm not a watch page", t.isShortFormVideo({ pageUrl: "https://www.youtube.com/watch?v=TGmbyMF8geU" }), false);
eq("hide tiny player", t.shouldShowButton(vis({ width: 120, height: 80 })), false);
eq("hide known ad flag", t.shouldShowButton(vis({ isAd: true })), false);
eq("hide YouTube ad-showing", t.shouldShowButton(vis({
  ancestors: [{ className: "html5-video-player ad-showing", id: "movie_player" }],
})), false);
eq("hide ytp-ad-module", t.shouldShowButton(vis({
  ancestors: [{ className: "ytp-ad-module", id: "" }],
})), false);
eq("hide ima ad container", t.shouldShowButton(vis({
  ancestors: [{ className: "ima-ad-container", id: "" }],
})), false);
eq("hide sponsored aria", t.shouldShowButton(vis({
  ancestors: [{ className: "", id: "", ariaLabel: "Sponsored" }],
})), false);
eq("do not treat 'header' as an ad", t.shouldShowButton(vis({
  ancestors: [{ className: "header-container load-badge", id: "player" }],
})), true);
eq("hide hidden video", t.shouldShowButton(vis({ hidden: true })), false);
eq("hide mostly off-screen", t.shouldShowButton(vis({ visibleRatio: 0.1, visible: true, hovered: false })), false);
eq("hovered mostly off-screen can still show (feed)", t.shouldShowButton(vis({ visibleRatio: 0.1, visible: true, hovered: true })), true);

// --- feed: follow hovered / playing, no flicker (sticky)
const feed = [
  vis({ id: "a", playing: false, visibleRatio: 0.9, hovered: false }),
  vis({ id: "b", playing: true, visibleRatio: 0.6, hovered: false }),
  vis({ id: "c", playing: false, visibleRatio: 0.3, hovered: false }),
];
feed.forEach((v) => { v.eligible = t.shouldShowButton(v); });
eq("feed picks playing video", t.pickActiveVideo(feed, null), "b");
const hovered = feed.map((v) => Object.assign({}, v, { hovered: v.id === "c", eligible: true, visible: true }));
eq("feed hover wins over playing", t.pickActiveVideo(hovered, { stickyId: "b" }), "c");
// sticky: current still playing stays even if another is slightly more visible
const still = [
  vis({ id: "a", playing: true, visibleRatio: 0.5, eligible: true }),
  vis({ id: "b", playing: true, visibleRatio: 0.55, eligible: true }),
];
eq("sticky keeps current playing to avoid flicker", t.pickActiveVideo(still, { stickyId: "a" }), "a");
eq("ineligible videos are ignored", t.pickActiveVideo([vis({ id: "x", eligible: false, playing: true })], null), null);
eq("short ad in feed is not picked", t.pickActiveVideo([
  Object.assign(vis({ id: "ad", duration: 8, playing: true }), { eligible: false }),
  Object.assign(vis({ id: "main", playing: false, visibleRatio: 0.8 }), { eligible: true }),
], null), "main");
// Scrolling Shorts: a paused 16s Short (YouTube's paused overlay) is still picked.
const pausedShort = vis({
  id: "lokey", duration: 16, playing: false, visibleRatio: 0.95,
  pageUrl: "https://www.youtube.com/shorts/TGmbyMF8geU",
});
pausedShort.eligible = t.shouldShowButton(pausedShort);
eq("paused 16s Short is eligible", pausedShort.eligible, true);
eq("paused 16s Short is picked after scroll", t.pickActiveVideo([pausedShort], { stickyId: "prev" }), "lokey");
const leaving = vis({ id: "prev", duration: 40, playing: false, visibleRatio: 0.05, visible: false, eligible: true });
eq("after scrolling, the new visible Short wins over the old one", t.pickActiveVideo([leaving, pausedShort], { stickyId: "prev" }), "lokey");

// --- click target: YouTube/Facebook/Instagram use the page URL (no media fragment)
function hit(input) { return t.overlayClickTarget(input, sites.videoPageInfo); }

const ytWatch = "https://www.youtube.com/watch?v=dQw4w9wgWcQ";
const ytBlob = "blob:https://www.youtube.com/abc";
const ytCdn = "https://rr1.googlevideo.com/videoplayback?id=1";
let r = hit({ tabUrl: ytWatch, frameUrl: ytWatch, videoSrc: ytBlob });
eq("YouTube watch uses page URL", r.url, ytWatch);
eq("YouTube reason is page", r.reason, "page");
r = hit({ tabUrl: ytWatch, videoSrc: ytCdn });
eq("YouTube ignores googlevideo src", r.url, ytWatch);
r = hit({ tabUrl: "https://example.com/blog", frameUrl: "https://www.youtube.com/embed/dQw4w9wgWcQ", videoSrc: ytBlob });
eq("YouTube embed uses frame URL", r.url, "https://www.youtube.com/embed/dQw4w9wgWcQ");
r = hit({ tabUrl: "https://www.youtube.com/", nearbyUrl: ytWatch, videoSrc: ytBlob });
eq("YouTube feed uses nearby watch link", r.url, ytWatch);

const fb = "https://www.facebook.com/someone/videos/123";
r = hit({ tabUrl: "https://www.facebook.com/", nearbyUrl: fb, videoSrc: "blob:https://www.facebook.com/x" });
eq("Facebook feed uses permalink", r.url, fb);
eq("Facebook is page flow", r.reason, "page");
r = hit({ tabUrl: "https://www.facebook.com/watch?v=1", videoSrc: ytBlob });
eq("Facebook watch uses tab URL", r.url, "https://www.facebook.com/watch?v=1");

const ig = "https://www.instagram.com/reel/abc/";
r = hit({ tabUrl: ig, videoSrc: "blob:https://www.instagram.com/x" });
eq("Instagram reel uses page URL", r.url, ig);

// movielink / disguised HLS: detected stream, not a blob
const master = "https://watch.movielink.tv/m/token123";
r = hit({
  tabUrl: "https://qmr7cm.movielinkbd.at/download18plus/x",
  frameUrl: "https://qmr7cm.movielinkbd.at/p/player",
  videoSrc: "blob:https://qmr7cm.movielinkbd.at/mse",
  list: [{ url: master, kind: "hls" }],
});
eq("movielink uses detected HLS", r.url, master);
eq("movielink kind hls", r.kind, "hls");
eq("movielink is not page flow", r.reason, "detected");

r = hit({
  tabUrl: "https://example.com/watch",
  videoSrc: "https://cdn.example.com/movie.mp4",
});
eq("direct mp4 uses src", r.url, "https://cdn.example.com/movie.mp4");
eq("direct mp4 opens the video dialog", r.dialog, true);

r = hit({ tabUrl: "https://example.com/article", videoSrc: "blob:https://example.com/x", list: [] });
eq("no useful url -> none", r.reason, "none");
eq("no useful url empty", r.url, "");

// Item 77: the item-70 auto-popup is removed; the button is the only offer.
eq("no auto-offer helper", typeof sites.shouldAutoOfferStream, "undefined");

eq("safe http thumb", t.safeThumbnail("https://i.ytimg.com/vi/x/hqdefault.jpg"), "https://i.ytimg.com/vi/x/hqdefault.jpg");
eq("safe jpeg data", t.safeThumbnail("data:image/jpeg;base64,AAAA").startsWith("data:image/jpeg"), true);
eq("reject javascript thumb", t.safeThumbnail("javascript:alert(1)"), "");
eq("reject oversized thumb", t.safeThumbnail("data:image/jpeg;base64," + "A".repeat(600000)), "");


// Item 140: dismissing the overlay for one video
const st = t.newDismissedSet();
eq("fresh store is empty", t.isOverlayDismissed(st, "v1", "https://yt.example/watch?v=a"), false);
t.markOverlayDismissed(st, "v1", "https://yt.example/watch?v=a");
eq("dismissed video stays hidden on rescan", t.isOverlayDismissed(st, "v1", "https://yt.example/watch?v=a"), true);
eq("hash change is still the same page", t.isOverlayDismissed(st, "v1", "https://yt.example/watch?v=a#t=10"), true);
eq("another video on the same page can still show the button", t.isOverlayDismissed(st, "v2", "https://yt.example/watch?v=a"), false);
eq("new page shows the button again", t.isOverlayDismissed(st, "v1", "https://yt.example/watch?v=b"), false);
t.markOverlayDismissed(st, "v1", "https://yt.example/watch?v=b");
eq("dismissed on the new page", t.isOverlayDismissed(st, "v1", "https://yt.example/watch?v=b"), true);
eq("previous page no longer carries the old hide", t.isOverlayDismissed(st, "v1", "https://yt.example/watch?v=a"), false);
eq("empty id is not dismissed", t.isOverlayDismissed(st, "", "https://yt.example/watch?v=b"), false);
eq("dismissPageKey drops the hash", t.dismissPageKey("https://yt.example/watch?v=a#foo"), "https://yt.example/watch?v=a");

// Item 209: Telegram Web HLS video (blob: src, telegram entry in list)
r = hit({
  tabUrl: "https://web.telegram.org/k/",
  videoSrc: "",
  list: [{ url: "https://web.telegram.org/k/hls/%7B%22size%22%3A100%7D", kind: "telegram" }],
});
eq("telegram kind picked from list", r.kind, "telegram");
eq("telegram kind url", r.url, "https://web.telegram.org/k/hls/%7B%22size%22%3A100%7D");


// --- items 221-223: overlay menu builder, HLS variants, thumbnails, formatting
eq("formatBytes MB", t.formatBytes(45 * 1024 * 1024), "45.0 MB");
eq("formatBytes GB", t.formatBytes(1.5 * 1024 * 1024 * 1024), "1.5 GB");
eq("formatBitrate Mbps", t.formatBitrate(4800000), "4.8 Mbps");
eq("formatBitrate Kbps", t.formatBitrate(850000), "850 Kbps");
eq("estimateStreamBytes", t.estimateStreamBytes(4000000, 60), 30000000);

{
  // Empty list + blob: src -> 0 items (triggers item 221 10s wait)
  const items = t.buildOverlayMenuItems({
    tabUrl: "https://watch.example.com/movie",
    frameUrl: "https://watch.example.com/movie",
    videoSrc: "blob:https://watch.example.com/abc",
    title: "Test Movie",
    list: [],
  }, sites.videoPageInfo);
  eq("blob src with empty list yields 0 items", items.length, 0);
}
{
  // HLS master with 2 muxed variants + duration + poster thumbnail
  const items = t.buildOverlayMenuItems({
    tabUrl: "https://watch.example.com/movie",
    frameUrl: "https://watch.example.com/movie",
    videoSrc: "blob:https://watch.example.com/abc",
    title: "Sample Film",
    thumbnail: "https://cdn.example.com/poster.jpg",
    duration: 120,
    list: [{
      url: "https://cdn.example.com/hls/master.m3u8",
      kind: "hls",
      title: "Sample Film",
      frame: "https://watch.example.com/movie",
      variants: [
        { url: "https://cdn.example.com/hls/1080.m3u8", width: 1920, height: 1080, bandwidth: 4800000, label: "1080p", separateAudio: false },
        { url: "https://cdn.example.com/hls/720.m3u8", width: 1280, height: 720, bandwidth: 2400000, label: "720p", separateAudio: false },
      ],
    }],
  }, sites.videoPageInfo);
  eq("HLS master expands to 2 menu items", items.length, 2);
  eq("first variant 1080p", items[0].quality, "1080p");
  eq("first variant sendUrl is variant url", items[0].sendUrl, "https://cdn.example.com/hls/1080.m3u8");
  eq("first variant masterUrl preserved", items[0].masterUrl, "https://cdn.example.com/hls/master.m3u8");
  ok("first variant meta has approx size and bitrate", items[0].meta.includes("~") && items[0].meta.includes("Mbps"));
  eq("thumbnail carried through", items[0].thumbnail, "https://cdn.example.com/poster.jpg");
  eq("second variant 720p", items[1].quality, "720p");
}
{
  // Separate-audio HLS variant sends masterUrl so audio is preserved
  const items = t.buildOverlayMenuItems({
    tabUrl: "https://watch.example.com/movie",
    frameUrl: "https://watch.example.com/movie",
    title: "Audio Track Film",
    list: [{
      url: "https://cdn.example.com/hls/master.m3u8",
      kind: "hls",
      variants: [
        { url: "https://cdn.example.com/hls/1080v.m3u8", width: 1920, height: 1080, bandwidth: 4000000, label: "1080p", separateAudio: true },
      ],
    }],
  }, sites.videoPageInfo);
  eq("separateAudio sends masterUrl", items[0].sendUrl, "https://cdn.example.com/hls/master.m3u8");
}
{
  // Page-flow site (YouTube) returns page entry only
  const items = t.buildOverlayMenuItems({
    tabUrl: "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
    frameUrl: "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
    title: "Rick Astley",
    thumbnail: "javascript:alert(1)",
    list: [{ url: "https://rr1.googlevideo.com/videoplayback", kind: "file" }],
  }, sites.videoPageInfo);
  eq("YouTube returns single page item", items.length, 1);
  eq("YouTube kind is page", items[0].kind, "page");
  eq("YouTube meta says Choose quality in BDDM", items[0].meta, "Choose quality in BDDM");
  eq("unsafe thumbnail stripped", items[0].thumbnail, "");
}

if (failed) { console.error(failed + " failed"); process.exit(1); }
console.log("ok");
