package eu.kanade.tachiyomi.util.chapter

import eu.kanade.tachiyomi.network.NetworkHelper
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.download.service.NovelDownloadPreferences

class ChapterImageEmbedderTest {

    private val embedder = ChapterImageEmbedder(
        networkHelper = mockk<NetworkHelper>(relaxed = true),
        novelDownloadPreferences = mockk<NovelDownloadPreferences>(relaxed = true),
    )

    @Test
    fun `absolute urls are returned unchanged`() {
        assertEquals("https://cdn.com/a.jpg", embedder.resolveUrl("https://cdn.com/a.jpg", "https://x.com/ch1"))
        assertEquals("http://cdn.com/a.jpg", embedder.resolveUrl("http://cdn.com/a.jpg", null))
    }

    @Test
    fun `protocol-relative urls inherit https`() {
        assertEquals("https://cdn.com/a.jpg", embedder.resolveUrl("//cdn.com/a.jpg", "https://x.com/ch1"))
    }

    @Test
    fun `root-relative urls resolve against the base host`() {
        assertEquals(
            "https://x.com/images/a.jpg",
            embedder.resolveUrl("/images/a.jpg", "https://x.com/novel/ch1"),
        )
    }

    @Test
    fun `relative urls resolve against the base path`() {
        assertEquals(
            "https://x.com/novel/images/a.jpg",
            embedder.resolveUrl("images/a.jpg", "https://x.com/novel/ch1"),
        )
    }

    @Test
    fun `relative url with no base url is returned as-is`() {
        assertEquals("images/a.jpg", embedder.resolveUrl("images/a.jpg", null))
    }

    @Test
    fun `root-relative url with no base url is returned as-is`() {
        assertEquals("/images/a.jpg", embedder.resolveUrl("/images/a.jpg", null))
    }

    @Test
    fun `malformed base url falls back to the original relative url`() {
        assertEquals("images/a.jpg", embedder.resolveUrl("images/a.jpg", "not a url"))
    }

    @Test
    fun `escaped ampersands are requested plain and written back escaped`() {
        val raw = "https://x.com/a.jpg?w=1&amp;sig=2"
        val url = embedder.unescapeUrl(raw)
        assertEquals("https://x.com/a.jpg?w=1&sig=2", url)
        assertEquals(raw, embedder.escapeUrlLike(raw, url))
        // A url in a <style> block isn't entity-escaped, so it stays as written.
        assertEquals(url, embedder.escapeUrlLike(url, url))
    }

    @Test
    fun `relative chapter paths resolve against the source site`() {
        assertEquals("https://x.com/novel/ch-1", embedder.absoluteBase("/novel/ch-1", "https://x.com"))
        assertEquals("https://x.com/ch-1", embedder.absoluteBase("ch-1", "https://x.com/"))
    }

    @Test
    fun `absolute chapter urls are kept`() {
        assertEquals("https://y.com/ch", embedder.absoluteBase("https://y.com/ch", "https://x.com"))
    }

    @Test
    fun `no base without a usable url`() {
        assertEquals(null, embedder.absoluteBase(null, null))
    }

    @Test
    fun `images are recognized by their bytes`() {
        fun bytes(text: String) = text.toByteArray(Charsets.ISO_8859_1)
        assertEquals("image/png", embedder.imageTypeOf(bytes("\u0089PNG\r\n")))
        assertEquals("image/gif", embedder.imageTypeOf(bytes("GIF89a")))
        assertEquals("image/jpeg", embedder.imageTypeOf(bytes("\u00FF\u00D8\u00FF\u00E0")))
        assertEquals("image/webp", embedder.imageTypeOf(bytes("RIFF1234WEBPVP8 ")))
        assertEquals("image/avif", embedder.imageTypeOf(bytes("1234ftypavif")))
        assertEquals("image/svg+xml", embedder.imageTypeOf(bytes("<?xml version=\"1.0\"?>\n<svg></svg>")))
        assertEquals(null, embedder.imageTypeOf(bytes("")))
    }

    @Test
    fun `a web page is not an image even with an svg in it`() {
        val page = "\n<!DOCTYPE HTML>\n<html><body><svg></svg></body></html>".toByteArray()
        assertEquals(true, embedder.isHtmlPage(page))
        assertEquals(null, embedder.imageTypeOf(page))
    }

    @Test
    fun `quotes in a url can't end the attribute it is written to`() {
        val raw = "https://x.com/a.jpg?t=&quot;b&quot;&amp;c=1"
        assertEquals("https://x.com/a.jpg?t=%22b%22&amp;c=1", embedder.escapeUrlLike(raw, embedder.unescapeUrl(raw)))
    }
}
