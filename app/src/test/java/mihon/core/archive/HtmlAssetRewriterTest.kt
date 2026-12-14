package mihon.core.archive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

class HtmlAssetRewriterTest {

    private fun toLocal(url: String) = "local://${url.substringBefore('?')}"

    @Test
    fun `rewrites plain src attribute`() {
        val out = HtmlAssetRewriter.rewriteHtml("""<img src="a.jpg">""", ::toLocal)
        assertEquals("""<img src="local://a.jpg">""", out)
    }

    @Test
    fun `leaves url untouched when mapping has no entry`() {
        val out = HtmlAssetRewriter.rewriteHtml("""<img src="a.jpg">""") { null }
        assertEquals("""<img src="a.jpg">""", out)
    }

    @Test
    fun `rewrites every srcset candidate independently`() {
        val out = HtmlAssetRewriter.rewriteHtml(
            """<img srcset="a.jpg 1x, b.jpg 2x, c.jpg 3x">""",
            ::toLocal,
        )
        assertEquals("""<img srcset="local://a.jpg 1x, local://b.jpg 2x, local://c.jpg 3x">""", out)
    }

    @Test
    fun `srcset candidates sharing a url prefix that only differ by query are not corrupted`() {
        val map = mapOf(
            "image_20.jpg" to "tsundoku-novel-image://image_20.jpg",
            "image_20.jpg?w=106&h=150" to "tsundoku-novel-image://image_20_thumb.jpg",
        )
        val out = HtmlAssetRewriter.rewriteHtml(
            """<img srcset="image_20.jpg 1443w, image_20.jpg?w=106&h=150 106w">""",
        ) { map[it] }
        assertEquals(
            """<img srcset="tsundoku-novel-image://image_20.jpg 1443w, """ +
                """tsundoku-novel-image://image_20_thumb.jpg 106w">""",
            out,
        )
    }

    @Test
    fun `srcset candidate with no mapping falls back to its original url unchanged`() {
        val out = HtmlAssetRewriter.rewriteHtml(
            """<img srcset="known.jpg 1x, unknown.jpg 2x">""",
        ) { url -> "local://$url".takeIf { url == "known.jpg" } }
        assertEquals("""<img srcset="local://known.jpg 1x, unknown.jpg 2x">""", out)
    }

    @Test
    fun `blank srcset candidates from stray commas are dropped`() {
        val out = HtmlAssetRewriter.rewriteHtml("""<img srcset="a.jpg 1x, , b.jpg 2x">""", ::toLocal)
        assertEquals("""<img srcset="local://a.jpg 1x, local://b.jpg 2x">""", out)
    }

    @Test
    fun `rewrites background-image url inside a style attribute`() {
        val out = HtmlAssetRewriter.rewriteHtml(
            """<div style="background-image:url('bg.png')"></div>""",
            ::toLocal,
        )
        assertEquals("""<div style="background-image:url('local://bg.png')"></div>""", out)
    }

    @Test
    fun `rewrites url references inside a style block`() {
        val out = HtmlAssetRewriter.rewriteHtml(
            """<style>.a { background: url(bg.png); }</style>""",
            ::toLocal,
        )
        assertEquals("""<style>.a { background: url(local://bg.png); }</style>""", out)
    }

    @Test
    fun `does not touch url-like text inside a script tag`() {
        val html = """<script>var x = "url(a.jpg)";</script>"""
        assertEquals(html, HtmlAssetRewriter.rewriteHtml(html, ::toLocal))
    }

    @Test
    fun `extractImageUrls only collects img src and srcset, not link href or script src`() {
        val urls = HtmlAssetRewriter.extractImageUrls(
            """<link href="style.css"><script src="app.js"></script>""" +
                """<img src="a.jpg" srcset="b.jpg 1x, c.jpg 2x">""" +
                """<video src="clip.mp4"><source src="clip.webm"></video>""",
        )
        assertEquals(setOf("a.jpg", "b.jpg", "c.jpg"), urls)
    }

    @Test
    fun `extractImageUrls collects every srcset candidate`() {
        val urls = HtmlAssetRewriter.extractImageUrls(
            """<img src="a.jpg" srcset="b.jpg 1x, c.jpg?w=100 2x, d.jpg 3x">""",
        )
        assertEquals(setOf("a.jpg", "b.jpg", "c.jpg?w=100", "d.jpg"), urls)
    }

    @Test
    fun `extractImageUrls collects background-image but not other css url declarations`() {
        val urls = HtmlAssetRewriter.extractImageUrls(
            """<div style="background-image:url('bg.png')"></div>""" +
                """<style>@font-face { src: url(font.woff2); } .a { cursor: url(cur.png), auto; }</style>""",
        )
        assertEquals(setOf("bg.png"), urls)
    }

    @Test
    fun `rewriteImageUrls rewrites img src and srcset but leaves link and script untouched`() {
        val out = HtmlAssetRewriter.rewriteImageUrls(
            """<link href="style.css"><script src="app.js"></script><img src="a.jpg" srcset="a.jpg 1x, b.jpg 2x">""",
        ) { url -> "local/$url".takeIf { url == "a.jpg" || url == "b.jpg" } }
        assertEquals(
            """<link href="style.css"><script src="app.js"></script>""" +
                """<img src="local/a.jpg" srcset="local/a.jpg 1x, local/b.jpg 2x">""",
            out,
        )
    }

    @Test
    fun `rewriteImageUrls rewrites background-image and preserves everything else in the style block`() {
        val out = HtmlAssetRewriter.rewriteImageUrls(
            """<style>.a { background-image: url(bg.png); } @font-face { src: url(font.woff2); }</style>""",
        ) { url -> "local/$url".takeIf { url == "bg.png" } }
        assertEquals(
            """<style>.a { background-image: url(local/bg.png); } @font-face { src: url(font.woff2); }</style>""",
            out,
        )
    }

    @Test
    fun `extractImageUrls prefers a lazy-load data-src over its placeholder src`() {
        val urls = HtmlAssetRewriter.extractImageUrls(
            """<img data-src="real.jpg" src="placeholder.gif">""",
        )
        assertEquals(setOf("real.jpg"), urls)
    }

    @Test
    fun `rewriteImageUrls points src and data-src at the saved copy, not the placeholder`() {
        val out = HtmlAssetRewriter.rewriteImageUrls(
            """<img data-src="real.jpg" src="placeholder.gif">""",
        ) { url -> "local/$url".takeIf { url == "real.jpg" } }
        // A lazy loader that still runs copies data-src into src, so both point at the saved copy.
        assertEquals("""<img data-src="local/real.jpg" src="local/real.jpg">""", out)
    }

    @Test
    fun `extractImageUrls collects picture source srcset candidates`() {
        val urls = HtmlAssetRewriter.extractImageUrls(
            """<picture><source srcset="a.webp"><source srcset="b.avif"><img src="fallback.jpg"></picture>""",
        )
        assertEquals(setOf("a.webp", "b.avif", "fallback.jpg"), urls)
    }

    @Test
    fun `rewriteImageUrls rewrites picture source srcset alongside the fallback img`() {
        val out = HtmlAssetRewriter.rewriteImageUrls(
            """<picture><source srcset="a.webp"><img src="fallback.jpg"></picture>""",
        ) { url -> "local/$url" }
        assertEquals("""<picture><source srcset="local/a.webp"><img src="local/fallback.jpg"></picture>""", out)
    }

    @Test
    fun `extractImageUrls does not treat a standalone video or audio source as an image`() {
        val urls = HtmlAssetRewriter.extractImageUrls(
            """<video src="clip.mp4"><source src="clip.webm"></video>""",
        )
        assertTrue(urls.isEmpty())
    }

    @Test
    fun `background shorthand urls are found and rewritten`() {
        val html = """<div style="background: #000 url('https://x.com/bg.png') no-repeat"></div>"""
        assertEquals(listOf("https://x.com/bg.png"), HtmlAssetRewriter.extractImageUrls(html).toList())
        val out = HtmlAssetRewriter.rewriteImageUrls(html) { "local://bg.png" }
        assertEquals("""<div style="background: #000 url('local://bg.png') no-repeat"></div>""", out)
    }

    @Test
    fun `lazy data-src images are found`() {
        val html = """<img src="blank.gif" data-src="https://x.com/real.png">"""
        assertTrue("https://x.com/real.png" in HtmlAssetRewriter.extractImageUrls(html))
    }

    @Test
    fun `saved images keep their web address`() {
        val out = HtmlAssetRewriter.rewriteImageUrls(
            """<img src="/a.png?x=1&amp;y=2">""",
            originalOf = { "https://x.com/a.png?x=1&y=2" },
        ) { "tsundoku-novel-image://image_0.png" }
        val attr = HtmlAssetRewriter.ORIGINAL_SRC_ATTR
        assertEquals(
            """<img $attr="https://x.com/a.png?x=1&amp;y=2" src="tsundoku-novel-image://image_0.png">""",
            out,
        )
    }

    @Test
    fun `images that weren't saved get no web address attribute`() {
        val html = """<img src="a.png">"""
        val out = HtmlAssetRewriter.rewriteImageUrls(html, originalOf = { "https://x.com/a.png" }) { null }
        assertEquals(html, out)
    }

    @Test
    fun `background urls in the chapter's text are left alone`() {
        val html = """<p style="color: red">background: text</p><code>url(b.png) background: url(c.png)</code>"""
        assertTrue(HtmlAssetRewriter.extractImageUrls(html).isEmpty())
        assertEquals(html, HtmlAssetRewriter.rewriteImageUrls(html) { "local" })
    }

    @Test
    fun `every url in a background is found`() {
        val html = """<style>.a { background: url(data:image/png;base64,AA), url(a.png), URL('b.png') }</style>"""
        assertEquals(setOf("a.png", "b.png"), HtmlAssetRewriter.extractImageUrls(html))
    }

    @Test
    fun `long css without urls is read once`() {
        val html = "<style>${"background: x ".repeat(50_000)}</style>"
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertTrue(HtmlAssetRewriter.extractImageUrls(html).isEmpty())
        }
    }

    @Test
    fun `an unquoted style attribute is read`() {
        val html = """<div style=background-image:url(a.png)></div>"""
        assertEquals(setOf("a.png"), HtmlAssetRewriter.extractImageUrls(html))
        assertEquals(
            """<div style=background-image:url(local)></div>""",
            HtmlAssetRewriter.rewriteImageUrls(html) { "local" },
        )
    }

    @Test
    fun `style text inside another attribute is left alone`() {
        val html = """<div title="style=background:url(fake.png)" data-style="background:url(b.png)"></div>"""
        assertTrue(HtmlAssetRewriter.extractImageUrls(html).isEmpty())
        assertEquals(html, HtmlAssetRewriter.rewriteImageUrls(html) { "local" })
    }

    @Test
    fun `lazy attributes are used like the reader uses them`() {
        fun urls(html: String) = HtmlAssetRewriter.extractImageUrls(html)
        assertEquals(setOf("real.jpg"), urls("""<img src="loading.gif" data-lazy-src="real.jpg">"""))
        assertEquals(setOf("a.jpg"), urls("""<img src="a.jpg" data-lazy="true">"""))
        assertEquals(setOf("a.jpg"), urls("""<img src="a.jpg" data-original="b.jpg">"""))
        assertEquals(setOf("b.jpg"), urls("""<img src="blank.gif" data-srcset="a.jpg 300w, b.jpg 800w">"""))
        assertEquals(
            """<img src="local" data-lazy-src="local">""",
            HtmlAssetRewriter.rewriteImageUrls("""<img src="loading.gif" data-lazy-src="real.jpg">""") { "local" },
        )
    }

    @Test
    fun `srcset urls may contain commas`() {
        val html = """<img srcset="https://x.com/w_1,c_2/a.png 1x, https://x.com/w_3,c_4/a.png 2x">"""
        assertEquals(
            setOf("https://x.com/w_1,c_2/a.png", "https://x.com/w_3,c_4/a.png"),
            HtmlAssetRewriter.extractImageUrls(html),
        )
    }

    @Test
    fun `escaped quotes are not part of a background url`() {
        val html = """<div style="background:url(&quot;https://x.com/a.png?b=1&amp;c=2&quot;)"></div>"""
        assertEquals(setOf("https://x.com/a.png?b=1&c=2"), HtmlAssetRewriter.extractImageUrls(html))
        val expected = """<div style="background:url(&quot;local&quot;)"></div>"""
        assertEquals(expected, HtmlAssetRewriter.rewriteImageUrls(html) { "local" })
        assertEquals(expected, HtmlAssetRewriter.rewriteHtml(html) { "local" })
        assertEquals(html, HtmlAssetRewriter.rewriteImageUrls(html) { null })
    }

    @Test
    fun `a long attribute without a value is read once`() {
        val html = "<div ${"a".repeat(200_000)} style=\"background:url(a.png)\">"
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertEquals(setOf("a.png"), HtmlAssetRewriter.extractImageUrls(html))
        }
    }

    @Test
    fun `a lazy image without src gets the saved one`() {
        val html = """<img class="l" data-srcset="a.jpg 300w, b.jpg 800w">"""
        assertEquals(setOf("b.jpg"), HtmlAssetRewriter.extractImageUrls(html))
        assertEquals(
            """<img data-td-original="https://x.com/b.jpg" src="local" class="l" data-srcset="a.jpg 300w, b.jpg 800w">""",
            HtmlAssetRewriter.rewriteImageUrls(html, originalOf = { "https://x.com/$it" }) {
                "local".takeIf { _ -> it == "b.jpg" }
            },
        )
    }

    @Test
    fun `an image that is already saved keeps its file`() {
        val html = """<img src="tsundoku-novel-image://image_0.jpg" data-src="https://x.com/a.jpg">"""
        assertEquals(setOf("tsundoku-novel-image://image_0.jpg"), HtmlAssetRewriter.extractImageUrls(html))
        val out = HtmlAssetRewriter.rewriteImageUrls(html) {
            "https://x.com/a.jpg".takeIf { _ ->
                it ==
                    "https://x.com/a.jpg"
            }
        }
        assertEquals(html, out)
    }

    @Test
    fun `lazy sizes of a picture source are not downloaded`() {
        val html = """<picture><source data-srcset="a.webp 300w, b.webp 800w"><img src="c.jpg"></picture>"""
        assertEquals(setOf("c.jpg"), HtmlAssetRewriter.extractImageUrls(html))
    }

    @Test
    fun `lazy flags are not addresses`() {
        val html = """<img src="data:image/png;base64,AA" data-lazy="true">"""
        assertEquals(
            html,
            HtmlAssetRewriter.rewriteHtml(html) {
                "local://$it".takeIf { _ -> !it.startsWith("data:") }
            },
        )
    }

    @Test
    fun `a lazy image that fails to save leaves a working src alone`() {
        val failed = "https://x.com/full.jpg"
        val real = """<img src="real.jpg" data-src="full.jpg">"""
        assertEquals(
            """<img src="real.jpg" data-src="$failed">""",
            HtmlAssetRewriter.rewriteImageUrls(real) { failed },
        )
        val placeholder = """<img src="blank.gif" data-src="full.jpg">"""
        assertEquals(
            """<img src="$failed" data-src="$failed">""",
            HtmlAssetRewriter.rewriteImageUrls(placeholder) { failed },
        )
        assertEquals(setOf("a.jpg"), HtmlAssetRewriter.extractImageUrls("""<img src="a.jpg" data-src="123">"""))
    }

    @Test
    fun `css strings and comments are not backgrounds`() {
        val html = """<style>.a::before { content: 'background: url(b.png)' } /* it's background: url(c.png) */ """ +
            """.d { background: url(d.png) }</style>"""
        assertEquals(setOf("d.png"), HtmlAssetRewriter.extractImageUrls(html))
    }

    @Test
    fun `lazy addresses may have no extension`() {
        val html = """<img src="blank.gif" data-src="image?id=123">"""
        assertEquals(setOf("image?id=123"), HtmlAssetRewriter.extractImageUrls(html))
    }

    @Test
    fun `backgrounds after an inline svg are found`() {
        val html = """<style>.i{background:url("data:image/svg+xml;charset=utf8,%3Csvg xmlns='http://w3.org'/%3E")}""" +
            """.b{background:url("b.png")}.c{background-image:url("c.png")}</style>"""
        assertEquals(setOf("b.png", "c.png"), HtmlAssetRewriter.extractImageUrls(html))
    }

    @Test
    fun `an unclosed css string is read once`() {
        val html = "<style>.a { content: \"${"\\\"".repeat(100_000)}\n } .b { background: url(b.png) }</style>"
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertEquals(setOf("b.png"), HtmlAssetRewriter.extractImageUrls(html))
        }
    }
}
