package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class NovelWebViewRemoteImageClientTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var server: HttpServer
    private val hits = AtomicInteger()

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                hits.incrementAndGet()
                if (exchange.requestURI.path == "/moved.png") {
                    exchange.responseHeaders.add("Location", "/target.png")
                    exchange.sendResponseHeaders(302, -1)
                    exchange.close()
                    return@createContext
                }
                val type = if (exchange.requestURI.path.endsWith(".png")) "image/png" else "text/html"
                val body = "body".toByteArray()
                exchange.responseHeaders.add("Content-Type", type)
                val cacheable = exchange.requestURI.path.startsWith("/private")
                val cacheControl = if (cacheable) "private, max-age=3600" else "no-cache, no-store"
                exchange.responseHeaders.add("Cache-Control", cacheControl)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    private fun fetchTwice(path: String, cookie: String? = null, headers: Map<String, String> = emptyMap()) {
        val client = NovelWebViewRemoteImageClient.build(OkHttpClient(), File(tempDir, "cache"), 1024 * 1024)
        val url = "http://127.0.0.1:${server.address.port}$path"
        repeat(2) {
            val request = Request.Builder().url(url)
                .apply { cookie?.let { header("Cookie", it) } }
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
            client.newCall(request).execute().use { it.body.bytes() }
        }
        client.cache?.close()
    }

    @Test
    fun `images fetched with cookies are not force-cached`() {
        fetchTwice("/a.png", cookie = "session=1")
        assertEquals(2, hits.get())
    }

    @Test
    fun `images fetched with a custom source key are not force-cached`() {
        fetchTwice("/a.png", headers = mapOf("X-API-Key" to "secret"))
        assertEquals(2, hits.get())
    }

    @Test
    fun `images fetched with plain source headers are still cached`() {
        fetchTwice("/a.png", headers = mapOf("User-Agent" to "tsundoku", "Referer" to "https://example.org/"))
        assertEquals(1, hits.get())
    }

    @Test
    fun `cacheable images fetched with cookies are not stored`() {
        val client = NovelWebViewRemoteImageClient.build(OkHttpClient(), File(tempDir, "cache"), 1024 * 1024)
        val url = "http://127.0.0.1:${server.address.port}/private.png"
        val withCookie = Request.Builder().url(url).header("Cookie", "session=1").build()
        client.newCall(withCookie).execute().use { it.body.bytes() }
        // Cookie removed: the image must come from the server, not from the earlier cookie-bearing response.
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body.bytes() }
        client.cache?.close()
        assertEquals(2, hits.get())
    }

    @Test
    fun `redirects are not followed`() {
        val client = NovelWebViewRemoteImageClient.build(OkHttpClient(), File(tempDir, "cache"), 1024 * 1024)
        val url = "http://127.0.0.1:${server.address.port}/moved.png"
        val code = client.newCall(Request.Builder().url(url).build()).execute().use { it.code }
        client.cache?.close()
        assertEquals(302, code)
        assertEquals(1, hits.get())
    }

    @Test
    fun `images are cached despite no-store headers`() {
        fetchTwice("/bg.png")
        assertEquals(1, hits.get())
    }

    @Test
    fun `non-images are left alone`() {
        fetchTwice("/page")
        assertEquals(2, hits.get())
    }

    @Test
    fun `toProxiedImage passes image responses without adding CORS`() {
        val out = NovelWebViewRemoteImageClient.toProxiedImage(
            200,
            "",
            "Image/PNG; charset=binary",
            mapOf("X-A" to "1"),
        )
        assertNotNull(out)
        assertEquals("image/png", out!!.mimeType)
        assertEquals(200, out.statusCode)
        assertEquals("OK", out.reasonPhrase)
        assertNull(out.headers["Access-Control-Allow-Origin"])
        assertEquals("1", out.headers["X-A"])
    }

    @Test
    fun `toProxiedImage keeps an existing CORS header`() {
        val out = NovelWebViewRemoteImageClient.toProxiedImage(
            200,
            "OK",
            "image/jpeg",
            mapOf("access-control-allow-origin" to "https://example.com"),
        )
        assertEquals("https://example.com", out!!.headers["access-control-allow-origin"])
        assertEquals(1, out.headers.keys.count { it.equals("Access-Control-Allow-Origin", true) })
    }

    @Test
    fun `toProxiedImage rejects non-images, redirects and errors`() {
        assertNull(NovelWebViewRemoteImageClient.toProxiedImage(200, "OK", "text/html", emptyMap()))
        assertNull(NovelWebViewRemoteImageClient.toProxiedImage(200, "OK", null, emptyMap()))
        assertNull(NovelWebViewRemoteImageClient.toProxiedImage(200, "OK", "image/", emptyMap()))
        assertNull(NovelWebViewRemoteImageClient.toProxiedImage(302, "Found", "image/png", emptyMap()))
        assertNull(NovelWebViewRemoteImageClient.toProxiedImage(199, "", "image/png", emptyMap()))
        assertNull(NovelWebViewRemoteImageClient.toProxiedImage(404, "Not Found", "image/png", emptyMap()))
    }

    @Test
    fun `isPrivateHost flags loopback and private ranges only`() {
        listOf(
            "localhost", "LOCALHOST.", "a.localhost", "printer.local", "10.1.2.3", "127.0.0.1", "192.168.0.5",
            "172.16.0.1", "172.31.255.255", "169.254.1.1", "100.64.0.1", "0.0.0.0", "[::1]", "fd00::1", "fe80::1",
            "fe90::1", "febf::1",
        ).forEach { assertTrue(NovelWebViewRemoteImageClient.isPrivateHost(it), it) }
        listOf("example.com", "172.32.0.1", "8.8.8.8", "100.128.0.1", "cdn.example.com", "fec0::1").forEach {
            assertFalse(NovelWebViewRemoteImageClient.isPrivateHost(it), it)
        }
    }

    // Stand-in for the Public Suffix List, which JVM unit tests can't load from the Android build of OkHttp.
    private val psl: (String) -> String? = { host ->
        val labels = host.split('.')
        val suffix = if (labels.takeLast(2).joinToString(".") in setOf("github.io", "com.cn")) 2 else 1
        labels.takeIf { it.size > suffix }?.takeLast(suffix + 1)?.joinToString(".")
    }

    @Test
    fun `isSourceHost matches the source site and its subdomains only`() {
        val source = "www.novelsite.com"
        listOf("novelsite.com", "www.novelsite.com", "cdn.novelsite.com", "IMG.NovelSite.com").forEach {
            assertTrue(NovelWebViewRemoteImageClient.isSourceHost(it, source, psl), it)
        }
        listOf("i.imgur.com", "novelsite.com.evil.net", "othersite.com").forEach {
            assertFalse(NovelWebViewRemoteImageClient.isSourceHost(it, source, psl), it)
        }
        assertFalse(NovelWebViewRemoteImageClient.isSourceHost("other.github.io", "novels.github.io", psl))
        assertFalse(NovelWebViewRemoteImageClient.isSourceHost("attacker.github.io", "www.github.io", psl))
        assertFalse(NovelWebViewRemoteImageClient.isSourceHost("novelsite.com", null, psl))
    }

    @Test
    fun `isSourceHost keeps hosts under a multi-part suffix apart`() {
        assertFalse(NovelWebViewRemoteImageClient.isSourceHost("pictures.com.cn", "novels.com.cn", psl))
        assertTrue(NovelWebViewRemoteImageClient.isSourceHost("img.novels.com.cn", "novels.com.cn", psl))
    }

    @Test
    fun `isSourceHost uses the registrable domain for sibling subdomains`() {
        val site: (String) -> String? = { "novelsite.com".takeIf { _ -> it.endsWith(".novelsite.com") } }
        assertTrue(NovelWebViewRemoteImageClient.isSourceHost("cdn.novelsite.com", "read.novelsite.com", site))
        // Without a suffix list only the source host and its own subdomains match.
        assertFalse(NovelWebViewRemoteImageClient.isSourceHost("cdn.novelsite.com", "read.novelsite.com") { null })
    }

    @Test
    fun `failure reasons are short and readable`() {
        assertEquals("Host not found", NovelWebViewRemoteImageClient.failureReason(java.net.UnknownHostException("x")))
        assertEquals("Timed out", NovelWebViewRemoteImageClient.failureReason(java.net.SocketTimeoutException()))
        assertEquals("HTTP 404", NovelWebViewRemoteImageClient.failureReason(java.io.IOException("HTTP 404")))
        assertEquals(
            "IllegalStateException",
            NovelWebViewRemoteImageClient.failureReason(IllegalStateException("long internal detail")),
        )
    }

    @Test
    fun `source headers stop at a redirect to another site`() {
        val seen = mutableMapOf<String, String?>()
        val port = server.address.port
        server.createContext("/hop") { exchange ->
            seen[exchange.requestURI.path] = exchange.requestHeaders.getFirst("X-API-Key")
            val next = when (exchange.requestURI.path) {
                "/hop/1" -> "http://127.0.0.1:$port/hop/2"
                "/hop/2" -> "http://localhost:$port/hop/3"
                else -> null
            }
            next?.let { exchange.responseHeaders.add("Location", it) }
            exchange.sendResponseHeaders(if (next != null) 302 else 200, -1)
            exchange.close()
        }
        val client = OkHttpClient.Builder()
            .addNetworkInterceptor(NovelWebViewRemoteImageClient.CrossSiteRedirectInterceptor)
            .build()
        val request = Request.Builder().url("http://127.0.0.1:$port/hop/1").header("X-API-Key", "k").build()
        client.newCall(request).execute().close()
        assertEquals(mapOf("/hop/1" to "k", "/hop/2" to "k", "/hop/3" to null), seen)
    }
}
