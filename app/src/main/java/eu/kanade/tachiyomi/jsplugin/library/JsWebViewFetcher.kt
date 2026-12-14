package eu.kanade.tachiyomi.jsplugin.library

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import eu.kanade.tachiyomi.util.system.setUserAgent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

internal class JsWebViewFetcher(
    private val context: Context,
    private val userAgentProvider: () -> String,
) {

    @Serializable
    data class Result(
        val ok: Boolean = false,
        val url: String = "",
        val html: String = "",
        val title: String = "",
        val error: String? = null,
    )

    suspend fun fetch(url: String, siteUrl: String?, optionsJson: String?): Result {
        val target = validateSameOrigin(url, siteUrl) ?: return Result(
            url = url,
            error = "cross-origin or invalid URL is not allowed for ${siteUrl.orEmpty()}",
        )
        if (!WebViewUtil.supportsWebView(context)) return Result(url = url, error = "WebView is not available")

        val options = optionsJson
            ?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            ?: JsonObject(emptyMap())
        val selector = (options["waitForSelector"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val timeoutMs = ((options["timeoutMs"] as? JsonPrimitive)?.longOrNull ?: DEFAULT_TIMEOUT_MS)
            .coerceIn(1_000L, MAX_TIMEOUT_MS)
        val settleMs = ((options["settleMs"] as? JsonPrimitive)?.longOrNull ?: DEFAULT_SETTLE_MS)
            .coerceIn(0L, timeoutMs)
        val userAgent = (options["userAgent"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: userAgentProvider()

        inFlight.incrementAndGet()
        return try {
            withTimeoutOrNull(timeoutMs) {
                mutex.withLock {
                    withContext(Dispatchers.Main) {
                        val webView = WebView(context).apply {
                            setDefaultSettings()
                            if (userAgent.isNotBlank()) setUserAgent(userAgent)
                        }
                        try {
                            load(webView, target, selector, settleMs)
                        } finally {
                            webView.stopLoading()
                            webView.destroy()
                        }
                    }
                }
            } ?: Result(url = target.toString(), error = "timed out waiting for page")
        } finally {
            inFlight.decrementAndGet()
        }
    }

    private suspend fun load(webView: WebView, target: HttpUrl, selector: String?, settleMs: Long): Result {
        val finished = CompletableDeferred<Unit>()
        val blocked = AtomicReference<String?>(null)
        var committedUrl: String? = null
        val errorStatus = java.util.concurrent.ConcurrentHashMap<String, Int>()
        fun isBlocked(request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame || sameOrigin(request.url.toString().toHttpUrlOrNull(), target)) return false
            blocked.compareAndSet(null, request.url.toString())
            finished.complete(Unit)
            return true
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                isBlocked(request)

            // Also sees POST navigations, which skip shouldOverrideUrlLoading.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!isBlocked(request)) {
                    if (request.isForMainFrame) errorStatus.remove(request.url.toString())
                    return null
                }
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    403,
                    "Blocked",
                    emptyMap(),
                    ByteArrayInputStream(ByteArray(0)),
                )
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                if (request.isForMainFrame) errorStatus[request.url.toString()] = errorResponse.statusCode
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                committedUrl = url
            }

            override fun onPageFinished(view: WebView, url: String?) {
                finished.complete(Unit)
            }
        }
        webView.loadUrl(target.toString())

        if (selector == null) {
            finished.await()
        } else {
            val check = "location.href !== 'about:blank' && !!document.querySelector(${Json.encodeToString(selector)})"
            while (blocked.get() == null && webView.evaluate(check) != "true") {
                delay(POLL_INTERVAL_MS)
            }
        }
        if (settleMs > 0) delay(settleMs)
        blocked.get()?.let { return Result(url = it, error = "redirected off the plugin's site") }

        val urlBefore = webView.url
        val page = runCatching {
            Json.parseToJsonElement(
                decodeJsString(webView.evaluate(SNAPSHOT_SCRIPT)),
            ).jsonObject
        }.getOrNull()
        // Checked against the WebView's own state, the page can rewrite anything the snapshot returns.
        val finalUrl = webView.url.orEmpty()
        val committed = listOf(urlBefore, committedUrl, finalUrl).all { sameOrigin(it?.toHttpUrlOrNull(), target) }
        if (!committed) return Result(url = finalUrl, error = "redirected off the plugin's site")
        if (page == null) return Result(url = finalUrl, error = "could not read the page")
        val html = (page["html"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val title = (page["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        // Older WebViews have no responseStatus, fall back to the error reported for the committed URL.
        val httpStatus = (page["status"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            ?: committedUrl?.let { errorStatus[it] }
            ?: 0
        if (httpStatus >= 400 && httpStatus !in SITE_CHECK_STATUSES) {
            return Result(url = finalUrl, error = "HTTP $httpStatus")
        }
        return Result(ok = httpStatus < 400, url = finalUrl, html = html, title = title)
    }

    private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { cont ->
        evaluateJavascript(script) { value -> if (cont.isActive) cont.resume(value ?: "null") }
    }

    private fun decodeJsString(value: String): String =
        runCatching { Json.decodeFromString<String>(value) }.getOrDefault("")

    private fun validateSameOrigin(url: String, siteUrl: String?): HttpUrl? {
        val target = url.toHttpUrlOrNull() ?: return null
        return target.takeIf { sameOrigin(it, siteUrl?.toHttpUrlOrNull()) }
    }

    private fun sameOrigin(a: HttpUrl?, b: HttpUrl?): Boolean =
        a != null && b != null && a.scheme == b.scheme && a.host == b.host && a.port == b.port

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 15_000L

        private const val MAX_TIMEOUT_MS = 60_000L
        private const val DEFAULT_SETTLE_MS = 300L
        private const val POLL_INTERVAL_MS = 250L

        // The status comes from the document being read, so it always matches the returned HTML.
        private const val SNAPSHOT_SCRIPT = "(function(){var n = performance.getEntriesByType('navigation')[0];" +
            "return JSON.stringify({status: n && typeof n.responseStatus === 'number' ? n.responseStatus : -1," +
            "title: document.title," +
            "html: document.documentElement ? document.documentElement.outerHTML : ''})})()"

        // A site check page comes back with one of these, the plugin gets the page to detect it.
        private val SITE_CHECK_STATUSES = setOf(403, 429, 503)

        private val mutex = Mutex()

        // Plugin call polling waits past its timeout while this is above zero.
        val inFlight = AtomicInteger(0)
    }
}
