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
                val type = if (exchange.requestURI.path.endsWith(".png")) "image/png" else "text/html"
                val body = "body".toByteArray()
                exchange.responseHeaders.add("Content-Type", type)
                exchange.responseHeaders.add("Cache-Control", "no-cache, no-store")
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

    private fun fetchTwice(path: String) {
        val client = NovelWebViewRemoteImageClient.build(OkHttpClient(), File(tempDir, "cache"), 1024 * 1024)
        val url = "http://127.0.0.1:${server.address.port}$path"
        repeat(2) {
            client.newCall(Request.Builder().url(url).build()).execute().use { it.body.bytes() }
        }
        client.cache?.close()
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

    @Test
    fun `isSourceHost matches the source site and its subdomains only`() {
        val source = "www.novelsite.com"
        listOf("novelsite.com", "www.novelsite.com", "cdn.novelsite.com", "IMG.NovelSite.com").forEach {
            assertTrue(NovelWebViewRemoteImageClient.isSourceHost(it, source), it)
        }
        listOf("i.imgur.com", "novelsite.com.evil.net", "othersite.com").forEach {
            assertFalse(NovelWebViewRemoteImageClient.isSourceHost(it, source), it)
        }
        assertFalse(NovelWebViewRemoteImageClient.isSourceHost("other.github.io", "novels.github.io"))
        assertFalse(NovelWebViewRemoteImageClient.isSourceHost("novelsite.com", null))
    }
}
