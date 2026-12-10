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
console.log("ok");
