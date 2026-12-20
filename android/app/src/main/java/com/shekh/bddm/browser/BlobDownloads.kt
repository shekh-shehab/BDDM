package com.shekh.bddm.browser

import android.content.ContentValues
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.data.BlobDownload
import com.shekh.bddm.data.BlobSink
import com.shekh.bddm.data.EngineHolder
import com.shekh.bddm.data.UniqueFileNames
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Item 185: a page can build a file in memory ("Download as ZIP": a blob: link, or a data: link).
 * There is no web address for BDDM's downloader to fetch, so the page itself reads the file
 * and hands it to the app in chunks. The app writes it into the download folder and lists it
 * as a finished download.
 */
object BlobDownloads {
    const val BRIDGE_NAME = "BDDMBlob"
    private const val IDLE_MS = 25_000L
    private val main = Handler(Looper.getMainLooper())

    private class Session(
        val token: String,
        val url: String,
        val pageUrl: String,
        val disposition: String?,
        val reportedMime: String?,
        val sink: BlobSink,
        val act: BrowserActivity,
        /** Item 200: runs on the main thread when this save ends (saved or failed). */
        val onEnd: (() -> Unit)? = null,
    ) {
        @Volatile var last = System.currentTimeMillis()
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    fun isPageFile(url: String?) = url != null && (url.startsWith("blob:", true) || url.startsWith("data:", true))

    /** Installs the hook so it runs at document start in every frame. Returns false if unsupported. */
    fun installDocumentStart(wv: WebView): Boolean = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, HOOK_JS, setOf("*"))
            true
        } else false
    } catch (_: Throwable) { false }

    fun inject(wv: WebView?) { wv?.evaluateJavascript(HOOK_JS, null) }

    /**
     * Starts saving a blob:/data: file of [wv]'s page. Called from the download listener (the user
     * tapped a download button) and from the long-press menu. Runs on the main thread.
     */
    fun fromPage(
        act: BrowserActivity,
        wv: WebView?,
        url: String,
        disposition: String?,
        mime: String?,
        onEnd: (() -> Unit)? = null,
    ) {
        if (wv == null) { act.ui.snack("This file couldn't be saved."); onEnd?.invoke(); return }
        cleanupOldTemp(act)
        val token = UUID.randomUUID().toString().replace("-", "")
        val tmp = File(act.cacheDir, "blob-$token.tmp")
        val s = Session(token, url, wv.url ?: "", disposition, mime, BlobSink(tmp), act, onEnd)
        sessions[token] = s
        act.ui.snack("Saving file…")
        val call = "$HOOK_JS;window.__bddmBlobGet(${JSONObject.quote(url)}, ${JSONObject.quote(token)});"
        wv.evaluateJavascript(call) { r ->
            // "true" = the page took the job; anything else means the page could not even start.
            if (r != "true") failSession(token, "no page script")
        }
        watch(token)
    }

    private fun watch(token: String) {
        main.postDelayed({
            val s = sessions[token] ?: return@postDelayed
            if (System.currentTimeMillis() - s.last >= IDLE_MS) failSession(token, "timed out") else watch(token)
        }, 5_000L)
    }

    private fun toast(act: BrowserActivity, msg: String) { main.post { act.ui.snack(msg) } }

    private fun failSession(token: String, why: String) {
        val s = sessions.remove(token) ?: return
        s.sink.discard()
        s.onEnd?.let { cb -> main.post { cb() } }
        // A data: link can still be decoded here when the page could not read it.
        if (LongPressMenu.isData(s.url)) {
            val parsed = LongPressMenu.parseDataUrl(s.url)
            if (parsed != null && parsed.bytes.isNotEmpty()) {
                Thread {
                    val name = BlobDownload.dataFileName(null, parsed.mime)
                    val ok = try { saveBytes(s.act, name, parsed.bytes, parsed.mime, s.pageUrl.ifBlank { "data:" }) } catch (_: Throwable) { null }
                    toast(s.act, if (ok != null) "Saved $ok" else "This file couldn't be saved.")
                }.start()
                return
            }
        }
        toast(s.act, "This file couldn't be saved.")
    }

    /**
     * What the page calls. Every call needs the one-time token the app made for this download.
     * Item 200: [onOpen] receives a blob:/data: file that the page opened with window.open() or a
     * target=_blank link (a report PDF, for example), so the page that owns the file saves it.
     */
    class Bridge(private val onOpen: ((url: String, name: String?) -> Unit)? = null) {
        @JavascriptInterface
        fun opened(url: String?, name: String?) {
            val u = url ?: return
            if (!isPageFile(u)) return
            val cb = onOpen ?: return
            main.post { cb(u, name?.takeIf { it.isNotBlank() }) }
        }

        @JavascriptInterface
        fun chunk(token: String, seq: Int, base64: String): Boolean {
            val s = sessions[token] ?: return false
            return try {
                s.sink.write(seq, base64)
                s.last = System.currentTimeMillis()
                true
            } catch (_: Throwable) {
                failSession(token, "write failed")
                false
            }
        }

        @JavascriptInterface
        fun done(token: String, hintName: String?, blobMime: String?) {
            val s = sessions.remove(token) ?: return
            s.sink.close()
            s.onEnd?.let { cb -> main.post { cb() } }
            Thread {
                val saved = try {
                    val name = BlobDownload.fileName(hintName, s.disposition, blobMime, s.reportedMime)
                    if (s.sink.bytes <= 0L) null
                    else saveFile(s.act, name, s.sink.file, blobMime ?: s.reportedMime ?: "application/octet-stream", s.pageUrl.ifBlank { s.url })
                } catch (_: Throwable) { null }
                s.sink.discard()
                toast(s.act, if (saved != null) "Saved $saved" else "This file couldn't be saved.")
            }.start()
        }

        @JavascriptInterface
        fun fail(token: String, message: String?) { failSession(token, message ?: "") }
    }

    // ---------------------------------------------------------------- saving

    /** Moves a finished temp file into the BDDM download folder and lists it. Returns the saved name. */
    private fun saveFile(act: BrowserActivity, wanted: String, src: File, mime: String, source: String): String? {
        val dir = BDDMApp.instance.prefs.downloadDirFile()
        var name: String? = null
        try {
            dir.mkdirs()
            val unique = UniqueFileNames.allocate(dir, wanted)
            try {
                val target = File(dir, unique)
                if (!src.renameTo(target)) {
                    src.inputStream().use { i -> target.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
                }
                name = unique
            } finally {
                UniqueFileNames.release(dir, unique)
            }
        } catch (_: Exception) {
            name = null
        }
        if (name != null) {
            finish(act, dir, name, source)
            return name
        }
        // No direct access to the public Download folder (Android 11+): use MediaStore, streaming.
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = act.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, wanted)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/BDDM")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o, 256 * 1024) } } ?: return null
            } catch (_: Exception) {
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                return null
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            val finalName = try {
                resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null } ?: wanted
            finish(act, File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "BDDM"), finalName, source)
            return finalName
        }
        return null
    }

    /** Small file already in memory (a data: link). Returns the saved name or null. */
    fun saveBytes(act: BrowserActivity, wanted: String, bytes: ByteArray, mime: String, source: String): String? {
        val tmp = File(act.cacheDir, "blob-${UUID.randomUUID()}.tmp")
        return try {
            tmp.writeBytes(bytes)
            saveFile(act, wanted, tmp, mime, source)
        } finally {
            try { tmp.delete() } catch (_: Exception) {}
        }
    }

    /** Shows the saved file in the Downloads list as Completed, and lets the gallery see it. */
    private fun finish(act: BrowserActivity, dir: File, name: String, source: String) {
        try { MediaScannerConnection.scanFile(act.applicationContext, arrayOf(File(dir, name).absolutePath), null, null) } catch (_: Exception) {}
        try { EngineHolder.engine?.addFinished(source, dir.absolutePath, name) } catch (_: Throwable) {}
        EngineHolder.refresh()
    }

    private fun cleanupOldTemp(act: BrowserActivity) {
        try {
            val cutoff = System.currentTimeMillis() - 24L * 3600_000L
            act.cacheDir.listFiles { f -> f.name.startsWith("blob-") && f.name.endsWith(".tmp") && f.lastModified() < cutoff }
                ?.forEach { it.delete() }
        } catch (_: Exception) {}
    }

    /**
     * Runs in every page, at document start. Keeps each Blob the page turns into a blob: link (pages often
     * revoke the link right after clicking), remembers the download="name" of links that are clicked,
     * and defines window.__bddmBlobGet(url, token), which reads the file in 768 KB pieces and sends them
     * to the app (BDDMBlob.chunk / done / fail).
     */
    const val HOOK_JS = """
(function(){
  if (window.__bddmBlobHook) return; window.__bddmBlobHook = 1;
  var blobs = {}, order = [], names = {}, nameOrder = [];
  function remember(u, b){
    try {
      if (!blobs[u]) order.push(u);
      blobs[u] = b;
      while (order.length > 300) delete blobs[order.shift()];
    } catch(e){}
  }
  try { var co = URL.createObjectURL;
    URL.createObjectURL = function(o){
      var u = co.apply(this, arguments);
      try { if (typeof Blob !== 'undefined' && o instanceof Blob) remember(u, o); } catch(e){}
      return u;
    }; } catch(e){}
  try { var ro = URL.revokeObjectURL;
    URL.revokeObjectURL = function(u){
      try { var k = String(u); setTimeout(function(){ delete blobs[k]; }, 60000); } catch(e){}
      return ro.apply(this, arguments);
    }; } catch(e){}
  function note(a){
    try {
      if (!a || a.tagName !== 'A' || !a.hasAttribute('download')) return;
      var h = a.href;
      if (!h || (h.indexOf('blob:') !== 0 && h.indexOf('data:') !== 0)) return;
      if (nameOrder.length > 100) delete names[nameOrder.shift()];
      names[h] = a.getAttribute('download') || '';
      nameOrder.push(h);
    } catch(e){}
  }
  try { var ac = HTMLAnchorElement.prototype.click;
    HTMLAnchorElement.prototype.click = function(){ note(this); return ac.apply(this, arguments); }; } catch(e){}
  try { var de = EventTarget.prototype.dispatchEvent;
    EventTarget.prototype.dispatchEvent = function(ev){ try { if (ev && ev.type === 'click') note(this); } catch(e){} return de.apply(this, arguments); }; } catch(e){}
  try { document.addEventListener('click', function(ev){
    var n = ev.target; while (n && n.tagName !== 'A') n = n.parentNode; note(n);
  }, true); } catch(e){}
  // Item 200: report pages often build a PDF and show it with window.open(blobUrl) or a
  // <a target="_blank" href="blob:..."> link. A new tab cannot read the opener's blob: link and
  // WebView cannot show a PDF, so the tab stayed blank or nothing happened. Such files are saved
  // from this page instead, which owns the blob.
  function mimeOf(u){
    try {
      if (u.indexOf('data:') === 0) {
        var m = /^data:([^;,]*)/i.exec(u);
        return m ? String(m[1] || '').toLowerCase() : '';
      }
      var b = blobs[u];
      return b ? String(b.type || '').toLowerCase().split(';')[0].trim() : '';
    } catch(e){ return ''; }
  }
  function isFile(u){
    if (!u || (u.indexOf('blob:') !== 0 && u.indexOf('data:') !== 0)) return false;
    var t = mimeOf(u);
    if (t === 'text/html' || t === 'application/xhtml+xml') return false;
    // A blob: link this page did not create (unknown type) is left alone.
    if (u.indexOf('blob:') === 0 && !blobs[u]) return false;
    return true;
  }
  function handOver(u, name){
    try {
      if (name && !names[u]) { names[u] = String(name); nameOrder.push(u); }
      if (window.BDDMBlob) { BDDMBlob.opened(u, name ? String(name) : ''); return true; }
    } catch(e){}
    return false;
  }
  try {
    var wo = window.open;
    window.open = function(url){
      try {
        var u = (url === undefined || url === null) ? '' : String(url);
        if (isFile(u) && handOver(u, '')) {
          // Behave like a popup that showed the file and was closed.
          var d = {write: function(){}, writeln: function(){}, close: function(){}, open: function(){ return d; }};
          return {closed: true, document: d, close: function(){}, focus: function(){}, blur: function(){}, print: function(){},
                  postMessage: function(){}, location: {href: u}};
        }
      } catch(e){}
      return wo.apply(this, arguments);
    };
  } catch(e){}
  try { document.addEventListener('click', function(ev){
    try {
      if (ev.defaultPrevented || ev.button > 0) return;
      var n = ev.target; while (n && n.tagName !== 'A') n = n.parentNode;
      if (!n || n.hasAttribute('download')) return;
      var tg = String(n.getAttribute('target') || '').toLowerCase();
      if (tg !== '_blank') return;
      var h = n.href;
      if (isFile(h) && handOver(h, n.getAttribute('download') || '')) { ev.preventDefault(); }
    } catch(e){}
  }, true); } catch(e){}
  window.__bddmBlobGet = function(url, token){
    var B = window.BDDMBlob;
    if (!B) return false;
    var started = false;
    function fail(m){ try { B.fail(token, String(m || 'read failed')); } catch(e){} }
    function send(blob){
      if (started) return; started = true;
      var name = names[url] || '', type = blob.type || '', total = blob.size, pos = 0, seq = 0, CH = 786432;
      if (!total) { fail('empty'); return; }
      (function next(){
        if (pos >= total) { try { B.done(token, name, type); } catch(e){ fail(e); } return; }
        var r = new FileReader();
        r.onerror = function(){ fail('read error'); };
        r.onload = function(){
          try {
            var s = String(r.result), i = s.indexOf(',');
            var ok = B.chunk(token, seq++, i < 0 ? '' : s.substring(i + 1));
            if (ok === false) return;
            pos += CH;
            setTimeout(next, 0);
          } catch(e){ fail(e); }
        };
        r.readAsDataURL(blob.slice(pos, Math.min(total, pos + CH)));
      })();
    }
    function viaXhr(){
      if (started) return;
      try {
        var x = new XMLHttpRequest();
        x.open('GET', url, true);
        x.responseType = 'blob';
        x.onload = function(){ if (x.response) send(x.response); else fail('no data'); };
        x.onerror = function(){ fail('request failed'); };
        x.send();
      } catch(e){ fail(e); }
    }
    var b = blobs[url];
    if (b) { send(b); return true; }
    try {
      fetch(url).then(function(r){ if (!r.ok) throw new Error('http ' + r.status); return r.blob(); })
        .then(send, viaXhr);
    } catch(e){ viaXhr(); }
    return true;
  };
})();
"""
}
