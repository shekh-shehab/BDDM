package com.shekh.bddm.browser

import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.shekh.bddm.data.DesktopSite
import java.util.WeakHashMap

/** Item 206: applies a tab's "Desktop site" choice to its WebView. */
object DesktopMode {
    private val mobileUas = WeakHashMap<WebView, String>()

    fun rememberMobileUa(wv: WebView, ua: String) { synchronized(mobileUas) { mobileUas[wv] = ua } }

    fun mobileUa(wv: WebView): String =
        synchronized(mobileUas) { mobileUas[wv] } ?: com.shekh.bddm.data.FilterEngine.chromeLikeUa(wv.settings.userAgentString ?: "")

    class Bridge(private val desktop: () -> Boolean) {
        @JavascriptInterface
        fun on(): Boolean = try { desktop() } catch (_: Throwable) { false }
    }

    fun installDocumentStart(wv: WebView): Boolean = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, DesktopSite.JS, setOf("*")); true
        } else false
    } catch (_: Throwable) { false }

    fun inject(wv: WebView?) { wv?.evaluateJavascript(DesktopSite.JS, null) }

    /** Switches [wv] to desktop or mobile and reloads so the change takes effect at once. Main thread. */
    fun apply(wv: WebView?, desktop: Boolean, reload: Boolean = true) {
        if (wv == null) return
        try {
            wv.settings.userAgentString = DesktopSite.uaFor(mobileUa(wv), desktop)
            wv.settings.useWideViewPort = true
            wv.settings.loadWithOverviewMode = true
            if (reload) wv.reload() else inject(wv)
        } catch (_: Throwable) {}
    }
}
