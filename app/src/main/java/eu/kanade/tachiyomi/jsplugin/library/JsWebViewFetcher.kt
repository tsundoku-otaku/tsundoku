package eu.kanade.tachiyomi.jsplugin.library

import android.content.Context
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicInteger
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
                            load(webView, target.toString(), selector, settleMs)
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

    private suspend fun load(webView: WebView, url: String, selector: String?, settleMs: Long): Result {
        val finished = CompletableDeferred<Unit>()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                finished.complete(Unit)
            }
        }
        webView.loadUrl(url)

        if (selector == null) {
            finished.await()
        } else {
            val check = "!!document.querySelector(${Json.encodeToString(selector)})"
            while (webView.evaluate(check) != "true") {
                delay(POLL_INTERVAL_MS)
            }
        }
        if (settleMs > 0) delay(settleMs)

        val html = webView.evaluate("document.documentElement ? document.documentElement.outerHTML : ''")
        return Result(
            ok = true,
            url = webView.url ?: url,
            html = decodeJsString(html),
            title = webView.title.orEmpty(),
        )
    }

    private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { cont ->
        evaluateJavascript(script) { value -> if (cont.isActive) cont.resume(value ?: "null") }
    }

    private fun decodeJsString(value: String): String =
        runCatching { Json.decodeFromString<String>(value) }.getOrDefault("")

    private fun validateSameOrigin(url: String, siteUrl: String?): HttpUrl? {
        val target = url.toHttpUrlOrNull() ?: return null
        val site = siteUrl?.toHttpUrlOrNull() ?: return null
        val sameOrigin = target.scheme == site.scheme && target.host == site.host && target.port == site.port
        return target.takeIf { sameOrigin }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 15_000L

        private const val MAX_TIMEOUT_MS = 60_000L
        private const val DEFAULT_SETTLE_MS = 300L
        private const val POLL_INTERVAL_MS = 250L

        private val mutex = Mutex()

        // Plugin call polling waits past its timeout while this is above zero.
        val inFlight = AtomicInteger(0)
    }
}
