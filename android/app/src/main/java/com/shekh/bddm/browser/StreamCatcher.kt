package com.shekh.bddm.browser

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.data.BrowserAuth
import com.shekh.bddm.data.MediaClassifier
import com.shekh.bddm.data.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Item 129 / 131: use a WebView (the same cookie jar and TLS as the browser)
 * when yt-dlp is blocked, and to capture the real m3u8/mp4 behind an embed page.
 */
object StreamCatcher {
    private val main = Handler(Looper.getMainLooper())

    suspend fun fetchText(url: String, referer: String, userAgent: String, timeoutMs: Long = 10_000): String? =
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) { fetchTextOnMain(url, referer, userAgent) }
        }

    suspend fun capture(embedUrl: String, referer: String, userAgent: String, timeoutMs: Long = 12_000): String? =
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) { captureOnMain(embedUrl, referer, userAgent, timeoutMs) }
        }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun fetchTextOnMain(url: String, referer: String, userAgent: String): String? =
        suspendCancellableCoroutine { cont ->
            val app = BDDMApp.instance
            val wv = WebView(app)
            fun done(value: String?) {
                if (cont.isActive) cont.resume(value)
                try { wv.stopLoading(); wv.destroy() } catch (_: Exception) {}
            }
            wv.settings.javaScriptEnabled = true
            if (userAgent.isNotBlank()) wv.settings.userAgentString = userAgent
            wv.settings.domStorageEnabled = true
            wv.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, u: String?) {
                    view?.evaluateJavascript("(function(){return document.body ? document.body.innerText : '';})()") { raw ->
                        val text = unquote(raw)
                        done(text)
                    }
                }
                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    if (failingUrl == url) done(null)
                }
            }
            val headers = HashMap<String, String>()
            if (referer.startsWith("http")) headers["Referer"] = referer
            val origin = BrowserAuth.originOf(referer.ifBlank { url })
            if (origin.isNotBlank()) headers["Origin"] = origin
            try { wv.loadUrl(url, headers) } catch (_: Exception) { done(null) }
            cont.invokeOnCancellation { main.post { try { wv.destroy() } catch (_: Exception) {} } }
        }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun captureOnMain(embedUrl: String, referer: String, userAgent: String, timeoutMs: Long): String? =
        suspendCancellableCoroutine { cont ->
            val app = BDDMApp.instance
            val wv = WebView(app)
            val found = ArrayList<String>()
            fun finish() {
                if (!cont.isActive) return
                val url = found.firstOrNull()
                cont.resume(url)
                try { wv.stopLoading(); wv.destroy() } catch (_: Exception) {}
            }
            wv.settings.javaScriptEnabled = true
            wv.settings.mediaPlaybackRequiresUserGesture = false
            if (userAgent.isNotBlank()) wv.settings.userAgentString = userAgent
            wv.settings.domStorageEnabled = true
            wv.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            wv.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val u = request?.url?.toString() ?: return null
                    val kind = MediaClassifier.classify(u)
                    if (kind == MediaKind.HLS || kind == MediaKind.DASH || kind == MediaKind.DIRECT) {
                        synchronized(found) { if (u !in found) found.add(u) }
                        main.post { if (found.isNotEmpty()) finish() }
                    }
                    return null
                }
            }
            val headers = HashMap<String, String>()
            val ref = referer.takeIf { it.startsWith("http") } ?: embedUrl
            headers["Referer"] = ref
            BrowserAuth.originOf(ref).takeIf { it.isNotBlank() }?.let { headers["Origin"] = it }
            try { wv.loadUrl(embedUrl, headers) } catch (_: Exception) { finish(); return@suspendCancellableCoroutine }
            main.postDelayed({ finish() }, timeoutMs)
            cont.invokeOnCancellation { main.post { try { wv.destroy() } catch (_: Exception) {} } }
        }

    private fun unquote(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try { org.json.JSONObject("{\"v\":$raw}").getString("v") } catch (_: Exception) { raw.trim().trim('"') }
    }
}
