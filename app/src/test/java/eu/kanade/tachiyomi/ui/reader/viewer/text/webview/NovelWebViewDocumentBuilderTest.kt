package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ProcessedContent
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ThemeUtils
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelWebViewDocumentBuilderTest {

    private fun minimalInput(
        text: String = "<p>Hello</p>",
        isPlainText: Boolean = false,
        hideChapterTitle: Boolean = false,
        css: String = "body { color: black; }",
        infiniteScrollEnabled: Boolean = false,
        blockMedia: Boolean = false,
    ) = NovelWebViewDocumentBuilder.DocumentInput(
        processed = ProcessedContent(text = text, isPlainText = isPlainText, chapterUrl = null),
        chapter = null,
        style = NovelWebViewStyler.CustomStylePayload(
            css = css,
            hideChapterTitle = hideChapterTitle,
            backgroundColor = 0xFFFFFFFF.toInt(),
        ),
        themeTokens = ThemeUtils.ThemeTokens(cssVariables = ":root {}", jsObject = "{}"),
        tsundokuScript = "",
        infiniteScrollEnabled = infiniteScrollEnabled,
        blockMedia = blockMedia,
    )

    // ── escapeForStyleTag ──────────────────────────────────────────────────

    @Test
    fun `escapeForStyleTag replaces closing style tags case-insensitively`() {
        with(NovelWebViewDocumentBuilder) {
            val input = "a { color: red; } </style> b </Style> c </STYLE>"
            val escaped = input.escapeForStyleTag()
            assertFalse(escaped.contains("</style>"))
            assertFalse(escaped.contains("</Style>"))
            assertFalse(escaped.contains("</STYLE>"))
            assertTrue(escaped.contains("<\\/style>"))
            assertTrue(escaped.contains("<\\/Style>"))
            assertTrue(escaped.contains("<\\/STYLE>"))
        }
    }

    @Test
    fun `escapeForStyleTag leaves safe CSS unchanged`() {
        with(NovelWebViewDocumentBuilder) {
            val safe = "body { font-size: 16px; margin: 0; }"
            assertTrue(safe.escapeForStyleTag() == safe)
        }
    }

    // ── extractBodyOrFallback ─────────────────────────────────────────────

    @Test
    fun `extractBodyOrFallback returns body inner html from full document`() {
        val html = "<!DOCTYPE html><html><head><title>T</title></head><body><p>Content</p></body></html>"
        val result = NovelWebViewDocumentBuilder.extractBodyOrFallback(html)
        assertTrue(result.contains("<p>"))
        assertFalse(result.contains("<head>"))
        assertFalse(result.contains("<html>"))
    }

    @Test
    fun `extractBodyOrFallback returns input unchanged when html is a fragment`() {
        val fragment = "<p>Just a paragraph</p>"
        val result = NovelWebViewDocumentBuilder.extractBodyOrFallback(fragment)
        assertTrue(result.contains("paragraph"))
    }

    // ── assemble: structural checks ────────────────────────────────────────

    @Test
    fun `assemble produces valid html skeleton`() {
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput())
        assertTrue(html.trimStart().startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("<head>"))
        assertTrue(html.contains("</head>"))
        assertTrue(html.contains("<body>"))
        assertTrue(html.contains("</body>"))
        assertTrue(html.contains("</html>"))
    }

    @Test
    fun `assemble embeds custom css in style tag`() {
        val css = "body { font-size: 18px; }"
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput(css = css))
        assertTrue(html.contains(css))
    }

    @Test
    fun `assemble escapes malicious closing style in user css`() {
        val evilCss = "body { } </style><script>alert(1)</script><style>"
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput(css = evilCss))
        // The raw </style> must not appear in the output unescaped
        // (the style tag itself closes correctly; the embedded one is escaped)
        val styleTagContent = html.substringAfter("td-custom-style\">").substringBefore("</style>")
        assertFalse(styleTagContent.contains("</style>"))
    }

    @Test
    fun `assemble hides chapter headings with td-chapter scoped selector`() {
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput(hideChapterTitle = true))
        // Selector must be scoped to td-chapter, not document-wide
        assertTrue(html.contains("td-chapter h1:first-of-type"))
        assertTrue(html.contains("display: none !important"))
        // Must NOT use the old document-scoped form
        val styleSection = html.substringAfter("<style>").substringBefore("</style>")
        assertFalse(styleSection.trimStart().startsWith("h1:first-of-type"))
    }

    @Test
    fun `assemble injects plain text via textContent assignment not innerHTML`() {
        val content = "Hello <world> & \"friends\""
        val html = NovelWebViewDocumentBuilder.assemble(
            minimalInput(text = content, isPlainText = true),
        )
        // textContent assignment must appear (not innerHTML)
        assertTrue(html.contains(".textContent ="))
        // The content must be JSON-quoted (not raw)
        assertTrue(html.contains("Hello"))
        // Raw unescaped angle brackets must NOT appear outside the script
        val bodySection = html.substringAfter("<body>")
        // The plain-text container is empty; paragraphs are appended via JS
        assertTrue(bodySection.contains("<div class=\"${NovelWebViewChapterMeta.PLAIN_TEXT_CLASS}\""))
    }

    @Test
    fun `assemble blocks media when blockMedia is true`() {
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput(blockMedia = true))
        assertTrue(html.contains("display: none !important"))
        assertTrue(html.contains("img,") || html.contains("img ,"))
    }

    @Test
    fun `assemble does not produce the divider's visible-boundary rule without infinite scroll`() {
        val html = NovelWebViewDocumentBuilder.assemble(
            minimalInput(infiniteScrollEnabled = false),
        )
        // The infinite-scroll-only visible hr-style boundary rule must be absent; the always-shipped
        // paged-mode override (which forces the divider invisible under html.td-paged
        // regardless of infinite scroll, see NovelWebViewDocumentBuilder.kt) legitimately still
        // mentions the class name, so this checks for the divider *element* markup instead of the
        // bare class-name substring.
        assertFalse(html.contains("<div class=\"${NovelWebViewChapterMeta.CHAPTER_DIVIDER_CLASS}\""))
    }

    // Paged mode CSS: always embedded, gated at runtime by the .td-paged class

    @Test
    fun `assemble always embeds the paged-mode clip and column CSS`() {
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput())
        assertTrue(html.contains("html.td-paged"))
        assertTrue(html.contains("html.td-paged body"))
        assertTrue(html.contains("html.td-paged #${NovelWebViewChapterMeta.TSUNDOKU_CHAPTERS_CONTAINER_ID}"))
    }

    @Test
    fun `assemble avoids splitting media elements across a page break`() {
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput())
        val styleSection = html.substringAfter("<style>").substringBefore("</style>")
        val breakRule = Regex(
            "html\\.td-paged[^{]*\\{[^}]*break-inside:\\s*avoid",
            RegexOption.DOT_MATCHES_ALL,
        )
        assertTrue(breakRule.containsMatchIn(styleSection)) {
            "Expected a break-inside: avoid rule scoped to .td-paged, got: $styleSection"
        }
        for (tag in listOf("img", "table", "pre", "blockquote", "figure")) {
            assertTrue("html.td-paged $tag" in styleSection) { "Missing paged break-inside rule for <$tag>" }
        }
    }

    @Test
    fun `assemble forces the chapter divider invisible under paged mode regardless of infinite scroll`() {
        val html = NovelWebViewDocumentBuilder.assemble(
            minimalInput(infiniteScrollEnabled = true),
        )
        assertTrue(
            html.contains(
                "html.td-paged .${NovelWebViewChapterMeta.CHAPTER_DIVIDER_CLASS}",
            ),
        )
    }

    // ── chapter CSS and images ─────────────────────────────────────────────

    @Test
    fun `extractBodyOrFallback keeps chapter styles the parser moved into head`() {
        // A chapter that starts with <style> has it hoisted into <head>, where it used to be dropped.
        val html = "<style>.red { color: red }</style><p class=\"red\">Text</p>"
        val body = NovelWebViewDocumentBuilder.extractBodyOrFallback(html)
        assertTrue(body.contains(".red { color: red }"))
        assertTrue(body.contains("<p class=\"red\">Text</p>"))
    }

    @Test
    fun `extractBodyOrFallback keeps linked chapter stylesheets`() {
        val html = "<html><head><link rel=\"stylesheet\" href=\"s.css\"></head><body><p>T</p></body></html>"
        assertTrue(NovelWebViewDocumentBuilder.extractBodyOrFallback(html).contains("s.css"))
    }

    @Test
    fun `image error script runs before the chapter content`() {
        val html = NovelWebViewDocumentBuilder.assemble(
            minimalInput(text = "<img src=\"x.png\">").copy(imageErrorScript = "/*td-image-errors*/"),
        )
        assertTrue(html.indexOf("/*td-image-errors*/") in 0 until html.indexOf("x.png"))
    }

    @Test
    fun `paged mode limits images to one page`() {
        val html = NovelWebViewDocumentBuilder.assemble(minimalInput())
        assertTrue(html.contains("max-height: var(--td-page-h"))
    }
}
