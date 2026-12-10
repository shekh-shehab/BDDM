// BDDM item 190 (background): Instagram story pages.
//  - remembers the Instagram CDN media requests each tab made (the story
//    player loads the story's video and audio tracks from the CDN), and
//  - on "Download with BDDM" on a story page, sends the story's own media
//    file to BDDM as a direct download (with the browser's cookies), not
//    the page address (yt-dlp cannot read the story archive).
const igStorySeen = new Map(); // tabId -> { page, list: [{url, kind, size, time}] }
const IG_STORY_MAX = 40;

function igStoryHeader(details, name) {
  const h = (details.responseHeaders || []).find((x) => x.name.toLowerCase() === name);
  return h ? String(h.value || "") : "";
}

function igStoryRecord(details) {
  if (!details || details.tabId < 0 || details.statusCode >= 400) return;
  if (!isInstagramCdnUrl(details.url)) return;
  const ct = igStoryHeader(details, "content-type").toLowerCase().split(";")[0].trim();
  let path = "";
  try { path = new URL(details.url).pathname.toLowerCase(); } catch (e) { return; }
  const isMedia = ct.startsWith("video/") || ct.startsWith("audio/") || /\.mp4$/.test(path);
  if (!isMedia || /\.(m4s|ts)$/.test(path)) return;
  let size = -1;
  const cr = igStoryHeader(details, "content-range").match(/\/(\d+)\s*$/);
  if (cr) size = parseInt(cr[1], 10);
  else if (details.statusCode === 200) size = parseInt(igStoryHeader(details, "content-length") || "-1", 10);
  // Small pieces (init segments, previews) are not the story.
  if (size >= 0 && size < 50 * 1024) return;
  const e = igStorySeen.get(details.tabId) || { page: "", list: [] };
  const kind = igTrackKind(details.url, ct) || "video";
  const old = e.list.find((x) => x.url === details.url);
  if (old) {
    old.time = Date.now();
    if (size > old.size) old.size = size;
  } else {
    e.list.push({ url: details.url, kind, size, time: Date.now() });
    if (e.list.length > IG_STORY_MAX) e.list.shift();
  }
  igStorySeen.set(details.tabId, e);
}

if (api.webRequest && api.webRequest.onHeadersReceived) {
  api.webRequest.onHeadersReceived.addListener(
    (d) => { try { igStoryRecord(d); } catch (e) { /* leave the page alone */ } },
    { urls: ["https://*.cdninstagram.com/*", "https://*.fbcdn.net/*"] },
    ["responseHeaders"]
  );
}
if (api.tabs && api.tabs.onRemoved) {
  api.tabs.onRemoved.addListener((tabId) => { igStorySeen.delete(tabId); });
}

// Instagram's own JSON for one media id, asked from the browser with the
// user's Instagram sign-in (the extension has <all_urls> host permission).
async function igStoryApiItem(id) {
  if (!/^\d{5,25}$/.test(String(id || ""))) return null;
  const ctl = typeof AbortController === "function" ? new AbortController() : null;
  const timer = setTimeout(() => { if (ctl) ctl.abort(); }, 8000);
  try {
    const r = await fetch("https://www.instagram.com/api/v1/media/" + id + "/info/", {
      credentials: "include",
      headers: { "x-ig-app-id": IG_APP_ID, "x-requested-with": "XMLHttpRequest", Accept: "application/json" },
      signal: ctl ? ctl.signal : undefined,
    });
    if (!r.ok) return null;
    const text = (await r.text()).replace(/^for \(;;\);/, "");
    const data = JSON.parse(text);
    return findMediaItem(data, id);
  } catch (e) {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

async function handleIgStoryDownload(msg, sender) {
  const tab = sender && sender.tab ? sender.tab : null;
  const pageUrl = (msg && msg.pageUrl) || (tab && tab.url) || "";
  const story = storyOf(pageUrl);
  if (!story) return { ok: false, error: "This is not an Instagram story page." };

  // 1. Instagram's JSON for the story in the address (or found in the page).
  let item = null;
  const ids = [story.id, (msg && msg.mediaId) || ""].filter((x, i, a) => x && a.indexOf(x) === i);
  for (const id of ids) {
    item = await igStoryApiItem(id);
    if (item) break;
  }
  const apiMedia = item ? mediaFromItem(item) : null;

  // 2. CDN media the browser loaded for this story.
  const e = tab ? igStorySeen.get(tab.id) : null;
  const seen = e ? e.list : [];
  const pick = chooseStoryMedia(apiMedia, seen);
  if (pick && pick.photo) {
    return { ok: false, error: "This story is a photo, not a video." };
  }
  if (!pick) {
    return { ok: false, error: "BDDM could not find this story's video. Play the story once, then press Download with BDDM again." };
  }
  const filename = storyFileName(story, (apiMedia && apiMedia.id) || story.id || (msg && msg.mediaId));
  const req = {
    url: pick.video,
    referer: "https://www.instagram.com/",
    kind: "media",
    filename,
    cookie: await cookieHeader(pick.video, { referer: pageUrl, storeId: tab && tab.cookieStoreId }),
  };
  if (pick.audio && pick.audio !== pick.video) req.audioUrl = pick.audio;
  await withBrowserDetails(req, [pick.video, pick.audio].filter(Boolean), { referer: pageUrl, storeId: tab && tab.cookieStoreId });
  const res = await sendToBDDM(req);
  if (res.kind === "ok" || res.kind === "window" || res.kind === "duplicate") {
    return { ok: true, source: pick.source };
  }
  if (res.kind === "offline") {
    notify("BDDM is not running", "Start BDDM first, then try again.");
    return { ok: false, error: "BDDM is not running. Start it first, then try again." };
  }
  notify("BDDM could not add this video", res.error || "");
  return { ok: false, error: res.error || "BDDM could not add this video." };
}

api.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg || sender.id !== api.runtime.id || msg.type !== "igStoryDownload") return false;
  handleIgStoryDownload(msg, sender).then(sendResponse, (e) => sendResponse({ ok: false, error: e.message }));
  return true;
});
