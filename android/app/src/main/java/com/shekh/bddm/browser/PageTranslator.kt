package com.shekh.bddm.browser

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.shekh.bddm.data.TranslateEngine
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Item 207: built-in "Translate page". The page script collects visible text (and placeholder,
 * title and aria-label) and sends batches to this bridge; the app translates them on a background
 * thread with [TranslateEngine] and hands the result back, so page CSP rules cannot block it.
 * Originals are kept on the page, so "Show original" puts them back without reloading.
 * Translation belongs to the page shown in a tab: a new page starts untranslated.
 */
object PageTranslator {
    const val BRIDGE_NAME = "BDDMTranslate"
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(3)
    /** tabId -> target language while that tab's current page is translated. */
    private val active = ConcurrentHashMap<String, String>()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    fun addListener(l: (String) -> Unit) { listeners.add(l) }
    fun removeListener(l: (String) -> Unit) { listeners.remove(l) }
    private fun notifyChanged(tabId: String) { main.post { listeners.forEach { it(tabId) } } }

    fun activeLang(tabId: String): String? = active[tabId]
    fun forget(tabId: String) { if (active.remove(tabId) != null) notifyChanged(tabId) }

    /** Bridge of one tab's WebView. */
    class Bridge(private val tabId: String, private val wv: () -> WebView?) {
        @JavascriptInterface
        fun request(id: Int, lang: String, payload: String) {
            val target = lang.takeIf { TranslateEngine.isSupported(it) } ?: "en"
            pool.execute {
                val items = TranslateEngine.parseRequest(payload)
                val out = try { TranslateEngine.translate(target, items) } catch (_: Throwable) { items }
                val js = "window.__bddmTranslate && window.__bddmTranslate.deliver(" + id + "," +
                    JSONObject.quote(TranslateEngine.toJson(out)) + ");"
                main.post { try { wv()?.evaluateJavascript(js, null) } catch (_: Throwable) {} }
            }
        }

        /** The page says it stopped being translated (navigation inside the page script, or an error). */
        @JavascriptInterface
        fun state(on: Boolean, lang: String?) {
            if (on && lang != null) active[tabId] = lang else active.remove(tabId)
            notifyChanged(tabId)
        }
    }

    fun installDocumentStart(wv: WebView): Boolean = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, JS, setOf("*")); true
        } else false
    } catch (_: Throwable) { false }

    fun inject(wv: WebView?) { wv?.evaluateJavascript(JS, null) }

    /** Starts translating the page in [wv] into [lang]. */
    fun start(tabId: String, wv: WebView?, lang: String) {
        if (wv == null) return
        val l = lang.takeIf { TranslateEngine.isSupported(it) } ?: "en"
        active[tabId] = l
        notifyChanged(tabId)
        wv.evaluateJavascript(JS, null)
        wv.evaluateJavascript("window.__bddmTranslate && window.__bddmTranslate.start(" + JSONObject.quote(l) + ");", null)
    }

    /** "Show original": puts the original text back and stops translating this page. */
    fun stop(tabId: String, wv: WebView?) {
        active.remove(tabId)
        notifyChanged(tabId)
        wv?.evaluateJavascript("window.__bddmTranslate && window.__bddmTranslate.stop();", null)
    }

    const val JS = """
(function(){
  if (window.__bddmTranslate) return;
  var SKIP = {SCRIPT:1, STYLE:1, NOSCRIPT:1, CODE:1, PRE:1, SVG:1, TEXTAREA:1, INPUT:1, SELECT:1, OPTION:1, TEMPLATE:1, CANVAS:1, IFRAME:1, OBJECT:1, KBD:1, SAMP:1, MATH:1, HEAD:1, TITLE:1};
  var ATTRS = ['placeholder', 'title', 'aria-label'];
  var LETTER = /\p{L}/u;
  var st = { on: false, lang: 'en', seq: 0, pending: {}, textOrig: new WeakMap(), textDone: new WeakMap(),
             attrOrig: new WeakMap(), attrDone: new WeakMap(), obs: null, timer: 0, busy: false, reportedFail: false };

  // [attrs]: checking an element whose placeholder/title/aria-label may be translated, so a
  // form field itself is not skipped (only its parents are).
  function skipEl(el, attrs){
    if (attrs && el && el.nodeType === 1) {
      var t0 = el.tagName ? el.tagName.toUpperCase() : '';
      if (t0 === 'INPUT' || t0 === 'TEXTAREA') {
        if (el.isContentEditable) return true;
        el = el.parentElement;
      }
    }
    while (el && el.nodeType === 1) {
      var tag = el.tagName ? el.tagName.toUpperCase() : '';
      if (SKIP[tag]) return true;
      if (el.isContentEditable) return true;
      var ce = el.getAttribute && el.getAttribute('contenteditable');
      if (ce != null && ce.toLowerCase() !== 'false') return true;
      var tr = el.getAttribute && el.getAttribute('translate');
      if (tr && tr.toLowerCase() === 'no') return true;
      if (el.classList && el.classList.contains('notranslate')) return true;
      el = el.parentNode && el.parentNode.nodeType === 11 ? el.parentNode.host : el.parentElement;
    }
    return false;
  }
  function hidden(el){
    try {
      if (!el) return true;
      if (el.closest && el.closest('[hidden],[aria-hidden="true"]')) return true;
      var cs = window.getComputedStyle(el);
      if (cs && (cs.display === 'none' || cs.visibility === 'hidden')) return true;
    } catch (e) {}
    return false;
  }
  function worth(s){ return !!s && LETTER.test(s) && s.replace(/\s+/g, '').length > 0; }
  function split(v){
    var m = /^(\s*)([\s\S]*?)(\s*)$/.exec(v);
    return [m[1], m[2], m[3]];
  }

  function collect(root, texts, attrs){
    if (!root) return;
    if (root.nodeType === 3) { addText(root, texts); return; }
    if (root.nodeType !== 1 && root.nodeType !== 9 && root.nodeType !== 11) return;
    if (root.nodeType === 1) {
      if (skipEl(root)) return;
      addAttrs(root, attrs);
      if (root.shadowRoot) collect(root.shadowRoot, texts, attrs);
    }
    try {
      var w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT, null);
      var n;
      while ((n = w.nextNode())) {
        if (n.nodeType === 3) addText(n, texts);
        else {
          if (skipEl(n)) { /* still walk children; addText checks parents */ }
          addAttrs(n, attrs);
          if (n.shadowRoot) collect(n.shadowRoot, texts, attrs);
        }
      }
    } catch (e) {}
  }
  function addText(node, texts){
    var p = node.parentNode;
    if (p && p.nodeType === 11) p = p.host;
    if (!p || skipEl(p)) return;
    var v = node.nodeValue || '';
    if (st.textDone.has(node) && st.textDone.get(node) === v) return;
    if (!worth(split(v)[1])) return;
    if (hidden(p)) return;
    texts.push(node);
  }
  function addAttrs(el, attrs){
    if (!el.getAttribute || skipEl(el, true)) return;
    for (var i = 0; i < ATTRS.length; i++) {
      var a = ATTRS[i];
      if (!el.hasAttribute(a)) continue;
      var v = el.getAttribute(a) || '';
      var done = st.attrDone.get(el);
      if (done && done[a] === v) continue;
      if (!worth(v.trim())) continue;
      if (hidden(el)) continue;
      attrs.push([el, a]);
    }
  }

  function batches(keys){
    var out = [], cur = [], chars = 0;
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      if (cur.length && (chars + k.length > 2000 || cur.length >= 40)) { out.push(cur); cur = []; chars = 0; }
      cur.push(k); chars += k.length + 1;
    }
    if (cur.length) out.push(cur);
    return out;
  }

  function send(lang, list){
    return new Promise(function(resolve){
      var id = ++st.seq;
      st.pending[id] = { resolve: resolve, lang: lang };
      try { BDDMTranslate.request(id, lang, JSON.stringify(list)); }
      catch (e) { delete st.pending[id]; resolve(null); }
      setTimeout(function(){ if (st.pending[id]) { delete st.pending[id]; resolve(null); } }, 45000);
    });
  }

  function deliver(id, json){
    var p = st.pending[id];
    if (!p) return;
    delete st.pending[id];
    var arr = null;
    try { arr = JSON.parse(json); } catch (e) {}
    p.resolve(arr);
  }

  function run(){
    if (!st.on || st.busy) return;
    var lang = st.lang;
    var texts = [], attrs = [];
    collect(document.documentElement, texts, attrs);
    if (!texts.length && !attrs.length) return;
    // Remember originals (a node whose text changed since we translated it has a new original).
    var jobs = [];
    texts.forEach(function(n){ st.textOrig.set(n, n.nodeValue); jobs.push({ kind: 't', node: n, src: split(n.nodeValue)[1] }); });
    attrs.forEach(function(pair){
      var el = pair[0], a = pair[1];
      var o = st.attrOrig.get(el) || {}; o[a] = el.getAttribute(a); st.attrOrig.set(el, o);
      jobs.push({ kind: 'a', el: el, attr: a, src: (el.getAttribute(a) || '').trim() });
    });
    var uniq = [], seen = {};
    jobs.forEach(function(j){ if (!seen.hasOwnProperty(j.src)) { seen[j.src] = 1; uniq.push(j.src); } });
    st.busy = true;
    var parts = batches(uniq);
    var map = {};
    var chain = Promise.resolve();
    var failed = 0;
    parts.forEach(function(part){
      chain = chain.then(function(){
        if (!st.on || st.lang !== lang) return null;
        return send(lang, part).then(function(res){
          if (!res || res.length !== part.length) { failed++; return; }
          for (var i = 0; i < part.length; i++) map[part[i]] = res[i];
        });
      });
    });
    chain.then(function(){
      st.busy = false;
      if (!st.on || st.lang !== lang) { schedule(50); return; }
      jobs.forEach(function(j){
        if (!map.hasOwnProperty(j.src)) return;
        var t = map[j.src];
        if (typeof t !== 'string' || !t) return;
        if (j.kind === 't') {
          var n = j.node;
          // Only replace if the page did not change this text meanwhile.
          if (st.textOrig.get(n) !== n.nodeValue) return;
          var s = split(n.nodeValue);
          var nv = s[0] + t.trim() + s[2];
          if (nv !== n.nodeValue) n.nodeValue = nv;
          st.textDone.set(n, n.nodeValue);
        } else {
          var el = j.el;
          var o = st.attrOrig.get(el);
          if (!o || o[j.attr] !== el.getAttribute(j.attr)) return;
          el.setAttribute(j.attr, t.trim());
          var d = st.attrDone.get(el) || {}; d[j.attr] = el.getAttribute(j.attr); st.attrDone.set(el, d);
        }
      });
      if (failed && Object.keys(map).length === 0 && !st.reportedFail) {
        st.reportedFail = true;
        try { BDDMTranslate.state(false, null); } catch (e) {}
      }
    });
  }

  function schedule(ms){
    if (!st.on) return;
    clearTimeout(st.timer);
    st.timer = setTimeout(run, ms || 400);
  }

  function observe(){
    if (st.obs) return;
    try {
      st.obs = new MutationObserver(function(){ schedule(400); });
      st.obs.observe(document.documentElement || document, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ATTRS.concat(['style', 'class', 'hidden']) });
    } catch (e) {}
  }

  function restore(){
    var texts = [], attrs = [];
    // Walk everything, including hidden parts, to restore all originals.
    var all = [document.documentElement];
    for (var r = 0; r < all.length; r++) {
      var root = all[r];
      if (!root) continue;
      try {
        var w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT, null);
        var n;
        while ((n = w.nextNode())) {
          if (n.nodeType === 3) {
            if (st.textOrig.has(n) && st.textDone.has(n) && st.textDone.get(n) === n.nodeValue) n.nodeValue = st.textOrig.get(n);
            st.textDone.delete(n);
          } else {
            var o = st.attrOrig.get(n), d = st.attrDone.get(n);
            if (o && d) for (var a in d) if (d.hasOwnProperty(a) && n.getAttribute(a) === d[a] && o[a] != null) n.setAttribute(a, o[a]);
            st.attrDone.delete(n);
            if (n.shadowRoot) all.push(n.shadowRoot);
          }
        }
      } catch (e) {}
    }
  }

  window.__bddmTranslate = {
    start: function(lang){
      lang = lang || 'en';
      if (st.on && st.lang !== lang) restore();
      st.on = true; st.lang = lang; st.reportedFail = false;
      observe();
      schedule(10);
      try { BDDMTranslate.state(true, lang); } catch (e) {}
    },
    stop: function(){
      st.on = false;
      clearTimeout(st.timer);
      if (st.obs) { try { st.obs.disconnect(); } catch (e) {} st.obs = null; }
      restore();
      try { BDDMTranslate.state(false, null); } catch (e) {}
    },
    deliver: deliver,
    isOn: function(){ return st.on; },
    lang: function(){ return st.lang; }
  };
})();
"""
}
