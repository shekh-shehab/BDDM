package com.shekh.bddm.data

/**
 * Item 206: per-tab "Desktop site". Builds a desktop Chrome User-Agent from the tab's normal
 * mobile one (same Chromium version, no "Android" / "Mobile"), and the page script that swaps a
 * mobile "width=device-width" viewport for a wide desktop viewport while desktop mode is on.
 * Pure Kotlin so it can be unit tested.
 */
object DesktopSite {
    /** Layout width used for the desktop viewport, like Chrome's "Desktop site". */
    const val DESKTOP_WIDTH = 1280
    const val BRIDGE_NAME = "BDDMDesktop"

    private val chromeVersion = Regex("Chrome/([\\d.]+)")

    /** Desktop Chrome on Linux, keeping the Chromium version of [mobileUa]. */
    fun desktopUa(mobileUa: String): String {
        val ver = chromeVersion.find(mobileUa)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "120.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$ver Safari/537.36"
    }

    /** The User-Agent a tab should use. */
    fun uaFor(mobileUa: String, desktop: Boolean): String =
        if (desktop) desktopUa(mobileUa) else mobileUa

    /** True when [ua] looks like a desktop browser UA (no Android / Mobile token). */
    fun isDesktopUa(ua: String): Boolean =
        !ua.contains("Android", ignoreCase = true) && !ua.contains("Mobile", ignoreCase = true)

    /**
     * Download hand-offs keep using the normal mobile UA even when the tab shows the desktop site,
     * so media downloads behave exactly as before item 206.
     */
    fun downloadUa(requestUa: String?, mobileUa: String): String {
        val ua = requestUa?.trim().orEmpty()
        if (ua.isBlank()) return mobileUa
        return if (isDesktopUa(ua) && !isDesktopUa(mobileUa)) mobileUa else ua
    }

    /**
     * Runs at document start in every frame. The bridge tells it whether this tab is in desktop mode.
     * While on, every viewport meta becomes "width=1280" (the original is remembered on the element),
     * and a viewport meta is added when the page has none. While off, remembered originals are put back.
     */
    const val JS = """
(function(){
  if (window.__bddmDesktop) { try { window.__bddmDesktop.refresh(); } catch(e){} return; }
  var W = ${DESKTOP_WIDTH};
  var ATTR = 'data-bddm-viewport';
  var applying = false;
  function on(){ try { return !!(window.BDDMDesktop && BDDMDesktop.on()); } catch(e){ return false; } }
  function metas(){
    var out = [], all = document.querySelectorAll('meta[name]');
    for (var i = 0; i < all.length; i++) if ((all[i].getAttribute('name') || '').toLowerCase() === 'viewport') out.push(all[i]);
    return out;
  }
  function apply(){
    if (applying) return;
    applying = true;
    try {
      var list = metas();
      if (on()) {
        if (!list.length) {
          var root = document.head || document.documentElement;
          if (!root) return;
          var m = document.createElement('meta');
          m.setAttribute('name', 'viewport');
          m.setAttribute(ATTR, '');
          m.setAttribute('content', 'width=' + W);
          root.appendChild(m);
          return;
        }
        var want = 'width=' + W;
        for (var i = 0; i < list.length; i++) {
          var el = list[i], cur = el.getAttribute('content') || '';
          if (cur === want) continue;
          if (!el.hasAttribute(ATTR)) el.setAttribute(ATTR, cur);
          el.setAttribute('content', want);
        }
      } else {
        for (var j = 0; j < list.length; j++) {
          var e2 = list[j];
          if (!e2.hasAttribute(ATTR)) continue;
          var orig = e2.getAttribute(ATTR);
          e2.removeAttribute(ATTR);
          if (orig === '') { if (e2.parentNode) e2.parentNode.removeChild(e2); }
          else e2.setAttribute('content', orig);
        }
      }
    } catch (e) {
    } finally { applying = false; }
  }
  window.__bddmDesktop = { refresh: apply };
  apply();
  document.addEventListener('DOMContentLoaded', apply, true);
  window.addEventListener('load', apply, true);
  try {
    var watch = function(){
      var root = document.documentElement;
      if (!root) { setTimeout(watch, 5); return; }
      new MutationObserver(function(){ if (!applying) apply(); })
        .observe(root, {childList: true, subtree: true, attributes: true, attributeFilter: ['content', 'name']});
      apply();
    };
    watch();
  } catch (e) {}
})();
"""
}
