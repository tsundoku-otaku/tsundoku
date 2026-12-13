package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import eu.kanade.tachiyomi.network.interceptor.rateLimitExempt
import okhttp3.Cache
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File

// Responses served from shouldInterceptRequest bypass the WebView's HTTP cache, so proxied images need their own.
internal object NovelWebViewRemoteImageClient {
    const val DIR_NAME = "novel_webview_remote_images"
    private const val CACHE_SIZE = 100L * 1024 * 1024
    const val MAX_AGE_SECONDS = 7 * 24 * 60 * 60

    // One Cache per directory: each source's client is wrapped around this same instance.
    @Volatile private var cache: Cache? = null

    private fun cache(cacheDir: File): Cache =
        cache ?: synchronized(this) {
            cache ?: Cache(File(cacheDir, DIR_NAME), CACHE_SIZE).also { cache = it }
        }

    fun get(base: OkHttpClient, cacheDir: File): OkHttpClient = build(base, cache(cacheDir))

    // Returns the bytes freed. Deleting files under an open Cache corrupts its journal, so evict through it.
    // Locked with cache() so the first image request can't open the cache mid-delete.
    fun clear(cacheDir: File): Long = synchronized(this) {
        val dir = File(cacheDir, DIR_NAME)
        val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val open = cache
        if (open != null) open.evictAll() else dir.deleteRecursively()
        size
    }

    fun build(base: OkHttpClient, dir: File, maxSize: Long): OkHttpClient = build(base, Cache(dir, maxSize))

    // Redirects aren't followed: OkHttp keeps custom headers across hosts, so source headers could
    // reach the target. A 3xx falls back to WebView like any other non-2xx response.
    private fun build(base: OkHttpClient, cache: Cache): OkHttpClient =
        base.newBuilder()
            .cache(cache)
            .followRedirects(false)
            .followSslRedirects(false)
            .addNetworkInterceptor(ForceImageCacheInterceptor)
            .build()

    // Matched by class name: extensions bundle their own copies of the rate limit interceptors.
    fun withoutRateLimit(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .apply {
            interceptors().removeAll(::isRateLimiter)
            networkInterceptors().removeAll(::isRateLimiter)
        }
        .build()
        .rateLimitExempt()

    private fun isRateLimiter(interceptor: Interceptor): Boolean =
        interceptor.javaClass.name.contains("RateLimit", ignoreCase = true) &&
            !interceptor.javaClass.name.contains("Exempt", ignoreCase = true)

    // Transfer headers describe OkHttp's response, not the decoded body; WebView drops the image on a stale one.
    private val DROPPED_RESPONSE_HEADERS = setOf(
        "content-encoding",
        "content-length",
        "transfer-encoding",
        "connection",
        "keep-alive",
        "set-cookie",
        "content-type",
    )

    fun forwardedHeaders(headers: okhttp3.Headers): Map<String, String> =
        headers.names()
            .filter { it.lowercase() !in DROPPED_RESPONSE_HEADERS }
            .associateWith { headers.values(it).joinToString(", ") }

    class ProxiedImage(
        val mimeType: String,
        val statusCode: Int,
        val reasonPhrase: String,
        val headers: Map<String, String>,
    )

    // Only real image responses are handed to the page. The origin's own CORS headers pass through
    // unchanged, so page scripts can't read cookie-authenticated images WebView would keep from them.
    fun toProxiedImage(
        statusCode: Int,
        message: String,
        contentType: String?,
        headers: Map<String, String>,
    ): ProxiedImage? {
        if (statusCode !in 200..299) return null
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (!mime.startsWith("image/") || mime.length == "image/".length) return null
        return ProxiedImage(mime, statusCode, message.ifBlank { "OK" }, headers)
    }

    // Same site as the source (subdomains included), so its images keep the source's own client and headers.
    // Sites are compared by Public Suffix List domain; without one, only the source host and its subdomains match.
    fun isSourceHost(
        host: String,
        sourceHost: String?,
        registrableDomain: (String) -> String? = ::publicSuffixDomain,
    ): Boolean {
        if (sourceHost.isNullOrBlank()) return false
        // www. is kept: on a shared suffix such as github.io, stripping it would widen the source to every tenant.
        val a = host.trim().trimEnd('.').lowercase()
        val b = sourceHost.trim().trimEnd('.').lowercase()
        if (a == b || a.endsWith(".$b")) return true
        val domain = registrableDomain(b) ?: return false
        return registrableDomain(a) == domain
    }

    private fun publicSuffixDomain(host: String): String? =
        runCatching { HttpUrl.Builder().scheme("https").host(host).build().topPrivateDomain() }.getOrNull()

    // fe80::/10 covers fe80 through febf.
    private val LINK_LOCAL_V6 = Regex("^fe[89ab][0-9a-f]:")

    private val ipv4Regex = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

    // Literal addresses and well-known local names only; no DNS lookup is done here.
    fun isPrivateHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').removeSurrounding("[", "]").lowercase()
        if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        if (h.endsWith(".internal") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
        val v4 = ipv4Regex.matchEntire(h)
        if (v4 != null) {
            val (a, b) = v4.groupValues[1].toInt() to v4.groupValues[2].toInt()
            return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) ||
                (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)
        }
        if (h.contains(':')) {
            return h == "::1" || h == "::" || h.startsWith("fc") || h.startsWith("fd") ||
                LINK_LOCAL_V6.containsMatchIn(h) || h.startsWith("::ffff:")
        }
        return false
    }

    // Headers that carry no credentials: OkHttp's own, conditional requests, and the ones the viewer sets.
    private val PLAIN_REQUEST_HEADERS = setOf(
        "accept", "accept-encoding", "accept-language", "connection", "host", "if-modified-since",
        "if-none-match", "referer", "user-agent",
    )

    // Cookies, Authorization or a source's custom key (X-API-Key...) may gate the image. The cache key is
    // the URL alone, so a stored copy would reach requests without them.
    fun hasCredentials(request: Request): Boolean =
        request.headers.names().any { it.lowercase() !in PLAIN_REQUEST_HEADERS }

    // For clients that follow redirects: OkHttp only drops Authorization on a new host, so a source's own
    // headers (keys, cookies) are removed here before they reach another site.
    object CrossSiteRedirectInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.call().request()
            val request = chain.request()
            if (isSourceHost(request.url.host, original.url.host)) return chain.proceed(request)
            val builder = request.newBuilder()
            original.headers.names()
                .filter { it.lowercase() !in PLAIN_REQUEST_HEADERS && request.header(it) == original.header(it) }
                .forEach(builder::removeHeader)
            return chain.proceed(builder.build())
        }
    }

    // Image hosts often send no-cache or nothing at all; images rarely change, so keep them for a week.
    // Responses to requests carrying credentials are never stored, so a gated image can't be served
    // from disk after its credentials are cleared or to a request without them.
    object ForceImageCacheInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            if (hasCredentials(chain.request())) {
                return response.newBuilder().header("Cache-Control", "no-store").build()
            }
            if (!response.isSuccessful) return response
            val type = response.header("Content-Type") ?: return response
            if (!type.trim().startsWith("image/", ignoreCase = true)) return response
            return response.newBuilder()
                .header("Cache-Control", "public, max-age=$MAX_AGE_SECONDS")
                .removeHeader("Pragma")
                .removeHeader("Expires")
                .build()
        }
    }

    /** Short reason for a failed image request, for the reader's error box. */
    fun failureReason(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "Host not found"
        is java.net.SocketTimeoutException -> "Timed out"
        is java.net.ConnectException -> "Connection refused"
        is javax.net.ssl.SSLException -> "Secure connection failed"
        else -> e.message?.takeIf { it.startsWith("HTTP ") } ?: e.javaClass.simpleName
    }
}
