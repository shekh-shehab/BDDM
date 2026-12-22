package com.shekh.bddm.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.shekh.bddm.data.PullRefreshPolicy

/** Item 126: pull down at the top of a page to reload it. */
@SuppressLint("ViewConstructor")
class BrowserSwipeRefresh(context: Context, private val act: BrowserActivity) : SwipeRefreshLayout(context) {
    @Volatile private var downAt = 0L
    @Volatile private var atDown = false
    /** Item 205: true from the moment a second finger touches until the next single touch starts. */
    private var pinching = false

    init {
        setOnChildScrollUpCallback { _, _ ->
            val wv = act.webView
            PullRefreshPolicy.childCanScrollUp(
                webScrollY = wv?.scrollY ?: 1,
                pageBlocked = PullHooks.blocked,
                msSinceTouchDown = SystemClock.uptimeMillis() - downAt,
                editingAddress = act.addressEditing,
                fullscreen = act.customView != null,
                atTouchDown = atDown,
            ) || (wv?.canScrollVertically(-1) ?: true)
        }
        setOnRefreshListener {
            val wv = act.webView
            if (wv == null) isRefreshing = false else wv.reload()
            // Never leave the spinner up if the page does not report finishing.
            postDelayed({ isRefreshing = false }, 15_000)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // Item 205: a pinch (two fingers) zooms the page and must never start pull-to-refresh.
        if (ev.pointerCount > 1 || ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            pinching = true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) pinching = false
        if (pinching && !isRefreshing) return false
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downAt = SystemClock.uptimeMillis()
            PullHooks.blocked = null
            atDown = true
            try { return super.onInterceptTouchEvent(ev) } finally { atDown = false }
        }
        return super.onInterceptTouchEvent(ev)
    }
}

/** Tells the app, on every touch, whether the touched part of the page scrolls by itself. */
object PullHooks {
    const val BRIDGE_NAME = "BDDMPull"
    @Volatile var blocked: Boolean? = null

    class Bridge {
        @JavascriptInterface fun touch(b: Int) { if (b == 1) blocked = true else if (blocked == null) blocked = false }
    }

    fun install(wv: WebView): Boolean = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, JS, setOf("*")); true
        } else false
    } catch (_: Throwable) { false }

    fun inject(wv: WebView?) { wv?.evaluateJavascript(JS, null) }

    const val JS = """
(function(){
  if (window.__bddmPull) return; window.__bddmPull = 1;
  function say(b){ try { BDDMPull.touch(b ? 1 : 0); } catch(e){} }
  function scrolls(el){
    while (el && el.nodeType === 1 && el !== document.documentElement && el !== document.body) {
      if (el.scrollTop > 0) {
        var s = getComputedStyle(el).overflowY;
        if (s === 'auto' || s === 'scroll' || s === 'overlay') return true;
      }
      el = el.parentElement;
    }
    return false;
  }
  function ownPull(){
    try {
      var r = getComputedStyle(document.documentElement).overscrollBehaviorY;
      var b = document.body ? getComputedStyle(document.body).overscrollBehaviorY : '';
      return r === 'none' || r === 'contain' || b === 'none' || b === 'contain';
    } catch(e){ return false; }
  }
  document.addEventListener('touchstart', function(e){
    var se = document.scrollingElement || document.documentElement;
    say(scrolls(e.target) || (se && se.scrollTop > 0) || ownPull());
  }, {capture: true, passive: true});
  window.addEventListener('touchmove', function(e){ if (e.defaultPrevented) say(true); }, {passive: true});
})();
"""
}
