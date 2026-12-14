package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HtmlUtilsImagesTest {

    private fun render(html: String, target: RenderTarget) = HtmlUtils.sanitizeForRender(
        html,
        target = target,
        keepEmbeddedCss = true,
        keepEmbeddedJs = false,
        blockMedia = false,
    )

    private fun img(html: String) = Jsoup.parseBodyFragment(html).selectFirst("img")!!

    @Test
    fun `lazy data-src replaces a placeholder src`() {
        val el = img("""<img src="/img/placeholder.gif" data-src="https://x.com/real.png">""")
        assertTrue(HtmlUtils.promoteLazySource(el))
        assertEquals("https://x.com/real.png", el.attr("src"))
    }

    @Test
    fun `lazy data-src fills a missing src`() {
        val el = img("""<img data-lazy-src="https://x.com/real.png">""")
        assertTrue(HtmlUtils.promoteLazySource(el))
        assertEquals("https://x.com/real.png", el.attr("src"))
    }

    @Test
    fun `a real src is never replaced`() {
        val el = img("""<img src="https://x.com/a.png" data-src="https://x.com/b.png">""")
        assertFalse(HtmlUtils.promoteLazySource(el))
        assertEquals("https://x.com/a.png", el.attr("src"))
    }

    @Test
    fun `lazy images render in both readers`() {
        val html = """<img src="data:image/gif;base64,R0lGOD" data-src="https://x.com/real.png">"""
        for (target in RenderTarget.entries) {
            assertTrue(render(html, target).contains("""src="https://x.com/real.png""""), target.name)
        }
    }

    @Test
    fun `TextView gets svg wrapped images as plain images`() {
        val html = """<svg viewBox="0 0 10 10"><image xlink:href="tsundoku-novel-image://Images/p.jpg"/></svg>"""
        val out = render(html, RenderTarget.TEXT_VIEW)
        assertFalse(out.contains("<svg"))
        assertTrue(out.contains("""<img src="tsundoku-novel-image://Images/p.jpg">"""))
    }

    @Test
    fun `WebView keeps svg wrapped images as they are`() {
        val html = """<svg viewBox="0 0 10 10"><image href="a.jpg"></image></svg>"""
        assertTrue(render(html, RenderTarget.WEB_VIEW).contains("<svg"))
    }

    @Test
    fun `saved images map to their web address`() {
        val html = """<img data-td-original="https://x.com/a.png" src="tsundoku-novel-image://image_0.png">""" +
            """<img data-td-original="javascript:alert(1)" src="tsundoku-novel-image://image_1.png">"""
        assertEquals(
            mapOf("tsundoku-novel-image://image_0.png" to "https://x.com/a.png"),
            HtmlUtils.savedImageOriginals(html),
        )
    }

    @Test
    fun `the web address survives sanitizing`() {
        val html = """<img data-td-original="https://x.com/a.png" src="tsundoku-novel-image://image_0.png">"""
        for (target in RenderTarget.entries) {
            assertTrue(render(html, target).contains("data-td-original"), target.name)
        }
    }

    @Test
    fun `every saved size maps to the image's web address`() {
        val html = """<img data-td-original="https://x.com/a.png" src="a.png" srcset="b.png 1x, c.png 2x">"""
        assertEquals(setOf("a.png", "b.png", "c.png"), HtmlUtils.savedImageOriginals(html).keys)
    }

    @Test
    fun `lazy attributes resolve against base`() {
        val html = """<base href="https://cdn.com/i/"><img data-lazy-src="p.jpg">"""
        assertTrue(render(html, RenderTarget.TEXT_VIEW).contains("""src="https://cdn.com/i/p.jpg""""))
    }

    @Test
    fun `svg wrapped images resolve against base`() {
        val html = """<base href="https://cdn.com/a/"><svg><image xlink:href="p.jpg"/></svg>"""
        assertTrue(render(html, RenderTarget.TEXT_VIEW).contains("""<img src="https://cdn.com/a/p.jpg">"""))
    }

    @Test
    fun `a downloaded image isn't replaced by its web sizes`() {
        val saved = img("""<img src="tsundoku-novel-image://image_0.jpg" data-srcset="https://x.com/a.jpg 800w">""")
        assertFalse(HtmlUtils.promoteLazySource(saved))
        val local = img("""<img src="tsundoku-novel-image://a.jpg" data-srcset="tsundoku-novel-image://b.jpg 2x">""")
        assertTrue(HtmlUtils.promoteLazySource(local))
    }

    @Test
    fun `a transparent srcset gives way to the lazy sizes`() {
        val attrs = """srcset="data:image/gif;base64,R0lG" data-srcset="https://x.com/a.jpg 300w""""
        val online = img("""<img src="https://x.com/a.jpg" $attrs>""")
        assertTrue(HtmlUtils.promoteLazySource(online))
        assertEquals("https://x.com/a.jpg 300w", online.attr("srcset"))
        val saved = img("""<img src="tsundoku-novel-image://image_0.jpg" $attrs>""")
        assertTrue(HtmlUtils.promoteLazySource(saved))
        assertFalse(saved.hasAttr("srcset"))
    }

    @Test
    fun `inline lazy sizes don't cost the chapter its saved images`() {
        val html = """<img src="https://x.com/a.jpg" data-srcset="data:image/png;base64,AA">""" +
            """<img src="tsundoku-novel-image://image_0.jpg">"""
        for (target in RenderTarget.entries) {
            assertTrue(render(html, target).contains("tsundoku-novel-image://image_0.jpg"), target.name)
        }
    }

    @Test
    fun `a transparent srcset is dropped without lazy sizes`() {
        val gif = "data:image/gif;base64,R0lG"
        val saved =
            img("""<img src="tsundoku-novel-image://a.jpg" srcset="$gif" data-lazy-src="https://x.com/a.jpg">""")
        assertTrue(HtmlUtils.promoteLazySource(saved))
        assertFalse(saved.hasAttr("srcset"))
        assertFalse(HtmlUtils.promoteLazySource(saved))
        val inline = img("""<img src="https://x.com/a.jpg" srcset="$gif">""")
        assertFalse(HtmlUtils.promoteLazySource(inline))
    }
}
