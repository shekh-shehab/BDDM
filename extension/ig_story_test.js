// Item 190: Instagram story media choice.
const assert = require("assert");
const s = require("./ig_story.js");
const rules = require("./overlay_rules.js");

const b64 = (o) => Buffer.from(JSON.stringify(o)).toString("base64");
const cdn = (name, tag) => "https://scontent-ams2-1.cdninstagram.com/o1/v/t2/f2/m69/" + name + ".mp4?efg=" + encodeURIComponent(b64({ vencode_tag: tag })) + "&oe=1";
const vUrl = cdn("V", "dash_h264-basic-gen2_720p");
const aUrl = cdn("A", "dash-audio_h264-basic-gen2_720p");
const pUrl = cdn("P", "vts_vod_urlgen.feed.c2.720.baseline");

assert.strictEqual(s.igTrackKind(aUrl, ""), "audio");
assert.strictEqual(s.igTrackKind(vUrl, ""), "video");
assert.strictEqual(s.igTrackKind(pUrl, "audio/mp4"), "audio");
assert.strictEqual(s.igTrackKind("https://example.com/x", ""), "");

const mpd = `<MPD><Period>
<AdaptationSet contentType="video"><Representation bandwidth="100" mimeType="video/mp4" height="640"><BaseURL>${vUrl.replace(/&/g, "&amp;")}&amp;low=1</BaseURL></Representation>
<Representation bandwidth="300" mimeType="video/mp4" height="1280"><BaseURL>${vUrl.replace(/&/g, "&amp;")}</BaseURL></Representation></AdaptationSet>
<AdaptationSet contentType="audio"><Representation bandwidth="70" mimeType="audio/mp4"><BaseURL>${aUrl.replace(/&/g, "&amp;")}</BaseURL></Representation></AdaptationSet>
</Period></MPD>`;
const d = s.parseDashManifest(mpd);
assert.strictEqual(d.video.height, 1280);
assert.strictEqual(d.video.url, vUrl);
assert.strictEqual(d.audio.url, aUrl);

// media info answer
const info = { items: [{ pk: "18062334638675455", media_type: 2, video_versions: [{ url: pUrl, width: 720, height: 1280 }], video_dash_manifest: mpd }] };
const item = s.findMediaItem(info, "18062334638675455");
assert.ok(item);
assert.strictEqual(s.findMediaItem(info, "1"), null);
let m = s.mediaFromItem(item);
assert.deepStrictEqual(s.chooseStoryMedia(m, []), { video: pUrl, audio: "", source: "api" });

// progressive without sound: DASH video + audio
m = s.mediaFromItem({ pk: "5", media_type: 2, has_audio: false, video_versions: [{ url: pUrl, height: 720 }], video_dash_manifest: mpd });
assert.deepStrictEqual(s.chooseStoryMedia(m, []), { video: vUrl, audio: aUrl, source: "api-dash" });

// no API answer: CDN requests the browser made
const seen = [
  { url: aUrl, kind: "audio", size: 90000 },
  { url: vUrl, kind: "video", size: 900000 },
  { url: "https://example.com/other.mp4", kind: "video", size: 9000000 },
];
assert.deepStrictEqual(s.chooseStoryMedia(null, seen), { video: vUrl, audio: aUrl, source: "network" });
assert.strictEqual(s.chooseStoryMedia(null, []), null);
assert.deepStrictEqual(s.chooseStoryMedia(s.mediaFromItem({ pk: "7", media_type: 1, image_versions2: { candidates: [] } }), []), { photo: true });

assert.strictEqual(s.storyFileName(rules.instagramStoryPage("https://www.instagram.com/stories/archive/18062334638675455/")), "Instagram story 18062334638675455.mp4");
assert.strictEqual(s.storyFileName(rules.instagramStoryPage("https://www.instagram.com/stories/highlights/18090946048123978/")), "Instagram highlight 18090946048123978.mp4");

// --- item 191: the player loads a track in pieces, with the byte range in
// the address. The download must use the whole-file address.
const efg = (o) => encodeURIComponent(Buffer.from(JSON.stringify(o)).toString("base64"));
const piece = (name, o, start, end) => "https://scontent-ams2-1.cdninstagram.com/o1/v/t2/f2/m69/" + name + ".mp4?strext=1&efg=" + efg(o) + "&oh=00_x&oe=1" + (start == null ? "" : "&bytestart=" + start + "&byteend=" + end);
const r1 = s.stripByteRange(piece("V", { vencode_tag: "dash_h264-basic-gen2_720p" }, 1004, 1500000));
assert.ok(!/bytestart|byteend/.test(r1.url));
assert.strictEqual(r1.start, 1004);
assert.strictEqual(r1.end, 1500000);
assert.ok(r1.url.includes("oh=00_x") && r1.url.includes("oe=1") && r1.url.includes("strext=1"), "other parameters are kept");
const r2 = s.stripByteRange("https://scontent.cdninstagram.com/a.mp4?x=1");
assert.deepStrictEqual([r2.start, r2.end], [-1, -1]);

const A1 = { xpv_asset_id: 111, vencode_tag: "dash_h264-basic-gen2_720p", duration_s: 14 };
const A1a = { xpv_asset_id: 111, vencode_tag: "dash-audio_h264-basic-gen2_720p", duration_s: 14 };
const B1 = { xpv_asset_id: 222, vencode_tag: "dash_h264-basic-gen2_720p", duration_s: 30 };
const B1a = { xpv_asset_id: 222, vencode_tag: "dash-audio_h264-basic-gen2_720p", duration_s: 30 };
const list = [];
const note = (u, now, status, cl, total) => s.noteSeen(list, { url: u, contentType: "video/mp4", status, contentLength: cl, contentRangeTotal: total || -1, now });
// story 1: init + two video pieces, small audio pieces (below 50 KB)
note(piece("V1", A1, 0, 1003), 1, 200, 1004);
note(piece("V1", A1, 1004, 900000), 2, 200, 899000);
note(piece("V1", A1, 900001, 1500000), 3, 200, 600000);
note(piece("A1", A1a, 0, 823), 2, 200, 824);
note(piece("A1", A1a, 824, 40000), 3, 200, 39000);
// story 2 (the next one, prefetched later)
note(piece("V2", B1, 0, 2000000), 9, 200, 2000001);
note(piece("A2", B1a, 0, 90000), 9, 200, 90001);
assert.strictEqual(list.length, 4, "pieces of one file are one entry");
assert.ok(list.every((e) => !/bytestart|byteend/.test(e.url)));
const v1 = list.find((e) => /V1/.test(e.url));
assert.strictEqual(v1.size, 1500001);
assert.strictEqual(v1.kind, "video");
assert.strictEqual(list.find((e) => /A1/.test(e.url)).kind, "audio");
// the page plays a 14 s story: its own video + its own sound, no byte range
let pick = s.chooseStoryMedia(null, list, 14);
assert.ok(/V1/.test(pick.video) && /A1/.test(pick.audio), JSON.stringify(pick));
assert.ok(!/bytestart|byteend/.test(pick.video + pick.audio));
// a 30 s story: the other pair
pick = s.chooseStoryMedia(null, list, 30);
assert.ok(/V2/.test(pick.video) && /A2/.test(pick.audio));
// no length hint: the one the player fetched last
pick = s.chooseStoryMedia(null, list, 0);
assert.ok(/V2/.test(pick.video) && /A2/.test(pick.audio));
// a full-file response (no byte range) with Content-Range total
const l2 = [];
s.noteSeen(l2, { url: piece("W", A1, null), contentType: "video/mp4", status: 206, contentLength: 1024, contentRangeTotal: 777777, now: 1 });
assert.strictEqual(l2[0].size, 777777);

console.log("ok");
