package com.shekh.bddm.browser

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.shekh.bddm.data.WebPrintPolicy

/**
 * Item 200: Android WebView ignores window.print(), so a page's "Print" or "View/Print Report" button
 * did nothing in BDDM, while Chrome opens its print preview with "Save as PDF". Every page now gets
 * window.print() replaced by a call to the app, which opens Android's print dialog (it offers
 * "Save as PDF") for that page, the same as the browser menu's "Save as PDF".
 */
object PrintHooks {
    const val BRIDGE_NAME = "BDDMPrint"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastPrintAt = 0L

    /** The bridge of one tab's WebView. */
    class Bridge(private val act: BrowserActivity, private val tabId: String, private val wv: () -> WebView?) {
        @JavascriptInterface
        fun print(title: String?) {
            main.post { requestPrint(act, tabId, wv(), title) }
        }
    }

    /** Installs the hook so it runs at document start in every frame. Returns false if unsupported. */
    fun installDocumentStart(wv: WebView): Boolean = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, HOOK_JS, setOf("*"))
            true
        } else false
    } catch (_: Throwable) { false }

    fun inject(wv: WebView?) { wv?.evaluateJavascript(HOOK_JS, null) }

    /** Opens Android's print dialog for [wv]'s page if [WebPrintPolicy] allows it. Main thread. */
    fun requestPrint(act: BrowserActivity, tabId: String, wv: WebView?, title: String?) {
        if (wv == null || act.isFinishing || act.isDestroyed) return
        val store = act.store
        val currentId = store.tabs.getOrNull(store.currentIndex())?.id
        val t = store.tabs.find { it.id == tabId }
        val openerIsCurrent = t?.openerId != null && t.openerId == currentId
        val now = SystemClock.elapsedRealtime()
        if (!WebPrintPolicy.allow(act.browserVisible, currentId == tabId, openerIsCurrent, now, lastPrintAt)) return
        val pm = act.getSystemService(PrintManager::class.java) ?: return
        val name = WebPrintPolicy.jobName(title?.takeIf { it.isNotBlank() } ?: wv.title)
        try {
            pm.print(name, wv.createPrintDocumentAdapter(name), PrintAttributes.Builder().build())
            lastPrintAt = now
        } catch (_: Throwable) {
            act.ui.snack("This page couldn't be printed.")
        }
    }

    /**
     * Runs in every page and frame at document start. window.print() asks the app to print this page.
     * In a frame (an iframe calling print), the top page is asked instead, because Android prints a whole tab.
     */
    const val HOOK_JS = """
(function(){
  if (window.__bddmPrintHook) return; window.__bddmPrintHook = 1;
  function ask(){
    try {
      if (window !== window.top) {
        try { window.top.postMessage('__bddmPrint', '*'); return; } catch(e){}
      }
      var t = '';
      try { t = document.title || ''; } catch(e){}
      BDDMPrint.print(String(t));
    } catch(e){}
  }
  try {
    Object.defineProperty(window, 'print', {configurable: true, writable: true, value: ask});
  } catch(e){ try { window.print = ask; } catch(e2){} }
  // A page that writes a report into a popup and calls popup.print(): make sure that popup's
  // print() asks its own app bridge (never this page's, which would print the wrong page).
  try {
    var wo = window.open;
    if (typeof wo === 'function') {
      window.open = function(){
        var w = wo.apply(this, arguments);
        try {
          if (w && w !== window && !w.closed && !w.__bddmPrintHook) {
            w.__bddmPrintHook = 1;
            w.print = function(){
              try { w.BDDMPrint.print(String((w.document && w.document.title) || '')); } catch(e){}
            };
          }
        } catch(e){}
        return w;
      };
    }
  } catch(e){}
  try {
    window.addEventListener('message', function(ev){
      try { if (ev && ev.data === '__bddmPrint' && ev.source && ev.source !== window) ask(); } catch(e){}
    });
  } catch(e){}
})();
"""
}
