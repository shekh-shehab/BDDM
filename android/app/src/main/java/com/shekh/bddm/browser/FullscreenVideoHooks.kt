package com.shekh.bddm.browser

import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.WeakHashMap

/**
 * Item 203: tells the browser whether the video going fullscreen is vertical (9:16)
 * or wide (16:9), so a vertical video can stay in portrait fullscreen.
 *
 * A small script runs at document start in every frame. It remembers the size of the
 * video that is playing or was touched last and reports it to [Bridge] as soon as a
 * fullscreen request starts, so the size is normally known before onShowCustomView runs.
 * [QUERY_JS] asks the top document again as a live check.
 */
object FullscreenVideoHooks {
    const val BRIDGE_NAME = "BDDMVideoSize"

    private class Report(@Volatile var size: String, @Volatile var at: Long, @Volatile var strong: Boolean, @Volatile var seq: Long)

    private var counter = 0L

    private val reports = WeakHashMap<WebView, Report>()

    /** Last size reported by the page in [wv], as "WxH", or null. */
    @Synchronized
    fun cachedSize(wv: WebView?): String? = wv?.let { reports[it]?.size }

    /** Number of reports received from [wv] so far (changes whenever a new report is stored). */
    @Synchronized
    fun reportSeq(wv: WebView?): Long = wv?.let { reports[it]?.seq } ?: 0L

    /** True when the last stored report of [wv] came from a fullscreen request or a touch. */
    @Synchronized
    fun cachedIsStrong(wv: WebView?): Boolean = wv?.let { reports[it]?.strong } ?: false

    @Synchronized
    fun clear(wv: WebView?) { if (wv != null) reports.remove(wv) }

    @Synchronized
    private fun record(wv: WebView, size: String, strong: Boolean) {
        val now = System.currentTimeMillis()
        val old = reports[wv]
        // A plain "playing" report does not replace a recent fullscreen/touch report from another video.
        if (old != null && !strong && old.strong && now - old.at < 4000) return
        counter += 1
        reports[wv] = Report(size, now, strong, counter)
    }

    class Bridge(
        private val onReport: ((WebView, String) -> Unit)? = null,
        private val owner: () -> WebView?,
    ) {
        @JavascriptInterface
        fun report(size: String?, reason: String?) {
            val s = size ?: return
            if (com.shekh.bddm.data.FullscreenOrientation.parseSize(s) == null) return
            val wv = owner() ?: return
            val strong = reason == "fs" || reason == "touch"
            record(wv, s.trim(), strong)
            if (strong) {
                // Item 203: a fullscreen/touch report can arrive after onShowCustomView; let the browser re-check.
                try { wv.post { onReport?.invoke(wv, s.trim()) } } catch (_: Throwable) { }
            }
        }
    }

    fun installDocumentStart(wv: WebView): Boolean {
        return try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(wv, HOOK_JS, setOf("*"))
                true
            } else false
        } catch (_: Throwable) { false }
    }

    fun inject(wv: WebView?) { wv?.evaluateJavascript(HOOK_JS, null) }

    /** Live check run in the active WebView when fullscreen starts. Returns "WxH" or "". */
    const val QUERY_JS = "(function(){try{return window.__bddmFsSize ? (window.__bddmFsSize() || '') : '';}catch(e){return '';}})()"

    const val HOOK_JS = """
(function(){
  if (window.__bddmFsHook) return; window.__bddmFsHook = 1;
  var last = null;        // last video that played / got metadata in this frame
  var touched = null;     // video nearest the last touch in this frame
  var touchedAt = 0;
  var lastSent = '';
  function isVideo(n){ return n && n.tagName === 'VIDEO'; }
  function send(v, reason){
    try {
      if (!isVideo(v)) return;
      var w = v.videoWidth | 0, h = v.videoHeight | 0;
      if (w <= 0 || h <= 0) return;
      var b = window.BDDMVideoSize;
      if (b && b.report) b.report(w + 'x' + h, reason || '');
      lastSent = w + 'x' + h;
    } catch(e){}
  }
  function deepVideos(root, out, depth){
    if (!root || depth > 6) return out;
    try {
      var list = root.querySelectorAll ? root.querySelectorAll('video') : [];
      for (var i = 0; i < list.length; i++) out.push(list[i]);
      var all = root.querySelectorAll ? root.querySelectorAll('*') : [];
      for (var j = 0; j < all.length; j++) {
        var el = all[j];
        if (el.shadowRoot) deepVideos(el.shadowRoot, out, depth + 1);
        if (el.tagName === 'IFRAME') {
          try { if (el.contentDocument) deepVideos(el.contentDocument, out, depth + 1); } catch(x){}
        }
      }
    } catch(e){}
    return out;
  }
  function fsElement(doc){
    try { return doc.fullscreenElement || doc.webkitFullscreenElement || doc.mozFullScreenElement || null; } catch(e){ return null; }
  }
  function videoIn(el){
    if (!el) return null;
    if (isVideo(el)) return el;
    var out = [];
    deepVideos(el, out, 0);
    if (el.shadowRoot) deepVideos(el.shadowRoot, out, 0);
    for (var i = 0; i < out.length; i++) if (out[i].videoWidth > 0) return out[i];
    return out.length ? out[0] : null;
  }
  function area(v){ try { var r = v.getBoundingClientRect(); return Math.max(0, r.width) * Math.max(0, r.height); } catch(e){ return 0; } }
  /** Best guess of the video that is (or is about to be) fullscreen in this frame. */
  function pick(){
    var fs = fsElement(document);
    if (fs) {
      var fv = videoIn(fs);
      if (fv && fv.videoWidth > 0) return fv;
      // Fullscreen element lives in a frame we cannot read: trust what that frame reported.
      if (fs.tagName === 'IFRAME') return null;
    }
    if (touched && Date.now() - touchedAt < 4000 && touched.videoWidth > 0 && document.contains(touched)) return touched;
    var vids = deepVideos(document, [], 0);
    var playing = [], withSize = [];
    for (var i = 0; i < vids.length; i++) {
      var v = vids[i];
      if (!(v.videoWidth > 0)) continue;
      withSize.push(v);
      if (!v.paused && !v.ended) playing.push(v);
    }
    var pool = playing.length ? playing : withSize;
    if (pool.length) {
      var best = pool[0];
      for (var k = 1; k < pool.length; k++) if (area(pool[k]) > area(best)) best = pool[k];
      return best;
    }
    if (last && last.videoWidth > 0) return last;
    return null;
  }
  function current(){
    var v = pick();
    if (v && v.videoWidth > 0 && v.videoHeight > 0) return (v.videoWidth | 0) + 'x' + (v.videoHeight | 0);
    return '';
  }
  window.__bddmFsSize = current;
  function onMedia(ev){
    var t = ev.target;
    if (!isVideo(t)) return;
    if (t.videoWidth > 0) last = t;
    var type = ev.type;
    if (type === 'webkitbeginfullscreen' || type === 'webkitpresentationmodechanged') { send(t, 'fs'); return; }
    // Only a video that is really playing reports by itself; metadata of idle videos must not overwrite it.
    if (!t.paused && !t.ended) send(t, 'play');
  }
  ['play','playing','loadedmetadata','resize','webkitbeginfullscreen','webkitpresentationmodechanged'].forEach(function(n){
    document.addEventListener(n, onMedia, true);
  });
  function onFs(){
    var fs = fsElement(document);
    if (!fs) return;
    var v = videoIn(fs) || pick();
    if (v) send(v, 'fs');
  }
  ['fullscreenchange','webkitfullscreenchange','mozfullscreenchange'].forEach(function(n){
    document.addEventListener(n, onFs, true);
  });
  function videoNear(ev){
    try {
      var path = ev.composedPath ? ev.composedPath() : [ev.target];
      for (var i = 0; i < path.length && i < 12; i++) {
        var n = path[i];
        if (isVideo(n)) return n;
        if (n && n.querySelector) {
          var inner = videoIn(n);
          if (inner) return inner;
        }
      }
      // Controls are often siblings of the video inside a player box: look a few levels up.
      var p = ev.target, up = 0;
      while (p && up < 5) {
        if (p.querySelector) { var v = videoIn(p); if (v) return v; }
        p = p.parentNode || p.host; up++;
      }
    } catch(e){}
    return null;
  }
  function onTouch(ev){
    var v = videoNear(ev);
    if (v && v.videoWidth > 0) { touched = v; touchedAt = Date.now(); send(v, 'touch'); }
  }
  ['pointerdown','touchstart','mousedown','click'].forEach(function(n){
    document.addEventListener(n, onTouch, true);
  });
  // Players call requestFullscreen() themselves; report the size in the same call, before the WebView reacts.
  function hookRequest(proto, name){
    try {
      if (!proto || !proto[name]) return;
      var orig = proto[name];
      proto[name] = function(){
        try {
          var v = isVideo(this) ? this : (videoIn(this) || pick());
          if (v) send(v, 'fs');
        } catch(e){}
        return orig.apply(this, arguments);
      };
    } catch(e){}
  }
  hookRequest(window.Element && Element.prototype, 'requestFullscreen');
  hookRequest(window.Element && Element.prototype, 'webkitRequestFullscreen');
  hookRequest(window.Element && Element.prototype, 'webkitRequestFullScreen');
  hookRequest(window.HTMLVideoElement && HTMLVideoElement.prototype, 'webkitEnterFullscreen');
  hookRequest(window.HTMLVideoElement && HTMLVideoElement.prototype, 'webkitEnterFullScreen');
})();
"""
}
