package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelWebViewAssetUrlTest {

    private val scheme = NovelWebViewImageCache.URL_SCHEME_NOVEL_IMAGE
    private val prefix = NovelWebViewImageCache.ASSET_URL_PREFIX

    @Test
    fun `chapter assets leave the custom scheme for https urls`() {
        // A custom scheme on the reader's https page is mixed content: CSS and fonts are blocked.
        val html = """<img src="${scheme}image_0.png"><div style="background:url('${scheme}css%2Fbg.png')"></div>"""
        val out = NovelWebViewImageCache.toWebUrls(html, chapterId = 7)
        assertFalse(out.contains(scheme))
        assertTrue(out.contains("""src="${prefix}c7/image_0.png""""))
        assertTrue(out.contains("""url('${prefix}c7/css/bg.png')"""))
    }

    @Test
    fun `chapter id already in the scheme url wins over the page chapter`() {
        val out = NovelWebViewImageCache.toWebUrls("""<img src="${scheme}12/a.png">""", chapterId = 7)
        assertTrue(out.contains("${prefix}c12/a.png"))
    }

    @Test
    fun `untagged asset urls keep working without a chapter id`() {
        val out = NovelWebViewImageCache.toWebUrls("""<img src="${scheme}a.png">""", chapterId = null)
        val url = out.substringAfter("src=\"").substringBefore('"')
        assertEquals(null to "a.png", NovelWebViewImageCache.parseAssetUrl(url))
    }

    @Test
    fun `paths with spaces and folders round trip`() {
        val url = NovelWebViewImageCache.assetUrl(3, "OEBPS/Images/my image+1.png")
        assertEquals(3L to "OEBPS/Images/my image+1.png", NovelWebViewImageCache.parseAssetUrl(url))
    }

    @Test
    fun `spaces encoded as plus and encoded pluses are told apart`() {
        val out = NovelWebViewImageCache.toWebUrls("<img src=\"${scheme}Images%2Fmy+image%2B1.png\">", chapterId = 3)
        val url = out.substringAfter("src=\"").substringBefore('"')
        assertEquals(3L to "Images/my image+1.png", NovelWebViewImageCache.parseAssetUrl(url))
    }

    @Test
    fun `relative url inside a chapter stylesheet resolves to the sibling asset`() {
        val css = java.net.URI(NovelWebViewImageCache.assetUrl(3, "OEBPS/Styles/style.css"))
        val resolved = css.resolve("../Images/bg.png").toString()
        assertEquals(3L to "OEBPS/Images/bg.png", NovelWebViewImageCache.parseAssetUrl(resolved))
    }

    @Test
    fun `query and fragment are not part of the path`() {
        assertEquals(1L to "a.png", NovelWebViewImageCache.parseAssetUrl("${prefix}c1/a.png?v=2#x"))
    }

    @Test
    fun `non asset urls are not parsed`() {
        assertNull(NovelWebViewImageCache.parseAssetUrl("$prefix"))
        assertNull(NovelWebViewImageCache.parseAssetUrl("${prefix}zz/a.png"))
    }

    @Test
    fun `edited html saves back to the custom scheme`() {
        val web = NovelWebViewImageCache.toWebUrls("""<img src="${scheme}dir%2Fa%20b.png">""", chapterId = 4)
        val saved = NovelWebViewImageCache.fromWebUrls(web)
        assertFalse(saved.contains(prefix))
        assertTrue(saved.contains(scheme))
    }

    @Test
    fun `local page urls map to the chapter's files`() {
        val base = NovelWebViewHosts.LOCAL_BASE_URL
        assertEquals("images/a b+c.png", NovelWebViewImageCache.parseLocalUrl("${base}images/a%20b+c.png?v=1#x"))
        assertEquals(null, NovelWebViewImageCache.parseLocalUrl(base))
    }

    @Test
    fun `escaped quotes and srcset commas end a path`() {
        val html = """<p style="background:url(&quot;tsundoku-novel-image://a.png&quot;)"></p>""" +
            """<img srcset="tsundoku-novel-image://b.png, tsundoku-novel-image://c.png 2x">"""
        val web = NovelWebViewImageCache.toWebUrls(html, 3)
        val prefix = "${NovelWebViewImageCache.ASSET_URL_PREFIX}c3/"
        assertEquals(html.replace("tsundoku-novel-image://", prefix), web)
        assertEquals(html, NovelWebViewImageCache.fromWebUrls(web))
    }
}
