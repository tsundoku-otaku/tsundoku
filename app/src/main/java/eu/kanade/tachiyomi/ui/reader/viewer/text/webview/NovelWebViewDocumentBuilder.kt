@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ProcessedContent
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ThemeUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.ATTR_DATA_PLAIN_TEXT
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_DIVIDER_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_ID_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_NUMBER_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_PATH_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_TAG_NAME
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_TITLE_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_URL_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.PAGED_BODY_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.PAGED_NO_TRANSITION_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.PAGED_TRANSITION_BADGE_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.PAGED_TRANSITION_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.PLAIN_TEXT_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.STYLE_ID_CUSTOM
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TSUNDOKU_CHAPTERS_CONTAINER_ID
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TSUNDOKU_CHAPTER_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.VISIBLE_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.htmlAttributeEscape
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.quoteForJson

internal object NovelWebViewDocumentBuilder {

    data class DocumentInput(
        val processed: ProcessedContent,
        val chapter: ReaderChapter?,
        val style: NovelWebViewStyler.CustomStylePayload,
        val themeTokens: ThemeUtils.ThemeTokens,
        val tsundokuScript: String,
        val imageErrorScript: String = "",
        val infiniteScrollEnabled: Boolean,
        val blockMedia: Boolean,
    )

    fun assemble(input: DocumentInput): String {
        val chapterModel = input.chapter?.chapter
        val chapterId = chapterModel?.id ?: -1L
        val chapterName = chapterModel?.name.orEmpty()
        val chapterNumber = chapterModel?.chapterNumber ?: -1.0
        val chapterPath = chapterModel?.url.orEmpty()

        val chapterDivider = buildChapterDivider(chapterId, chapterName, chapterNumber, chapterPath, input)
        val (chapterWrapperStart, chapterWrapperEnd) = buildChapterWrapper(
            chapterId,
            chapterName,
            chapterNumber,
            chapterPath,
            input,
        )

        val mediaBlockCss = if (input.blockMedia) {
            "img, video, audio, source, svg, image { display: none !important; }"
        } else {
            ""
        }

        val finalContent = if (input.processed.isPlainText) {
            // Per-paragraph <p> (textContent-set, never parsed as markup) instead of one <pre>, so
            // plain text exposes the same block elements the copy/quote paragraph-index counter walks.
            val paragraphsJsonArray = input.processed.text
                .split(Regex("\n{2,}"))
                .filter { it.isNotEmpty() }
                .joinToString(",", prefix = "[", postfix = "]") { quoteForJson(it) }
            """
                <div class="$PLAIN_TEXT_CLASS" $ATTR_DATA_PLAIN_TEXT="1"></div>
                <script>
                    (function() {
                        var container = document.querySelector('.$PLAIN_TEXT_CLASS');
                        var paragraphs = $paragraphsJsonArray;
                        var frag = document.createDocumentFragment();
                        for (var i = 0; i < paragraphs.length; i++) {
                            var p = document.createElement('p');
                            p.style.whiteSpace = 'pre-wrap';
                            p.style.wordBreak = 'break-word';
                            p.style.overflowWrap = 'anywhere';
                            p.textContent = paragraphs[i];
                            frag.appendChild(p);
                        }
                        container.appendChild(frag);
                    })();
                </script>
            """.trimIndent()
        } else {
            extractBodyOrFallback(input.processed.text)
        }

        val chapterDividerCss = if (input.infiniteScrollEnabled) {
            """.$CHAPTER_DIVIDER_CLASS {
                        height: 1px;
                        margin: 32px auto;
                        padding: 0;
                        border: none;
                        border-top: 1px solid currentColor;
                        opacity: 0.4;
                        width: 60%;
                    }"""
        } else {
            ""
        }

        val escapedInitialStyle = input.style.css.escapeForStyleTag()
        val hideHeadingCss = if (input.style.hideChapterTitle) {
            "$CHAPTER_TAG_NAME h1:first-of-type, $CHAPTER_TAG_NAME h2:first-of-type, " +
                "$CHAPTER_TAG_NAME h3:first-of-type, $CHAPTER_TAG_NAME h4:first-of-type, " +
                "$CHAPTER_TAG_NAME h5:first-of-type, $CHAPTER_TAG_NAME h6:first-of-type " +
                "{ display: none !important; }"
        } else {
            ""
        }

        val escapedThemeCss = input.themeTokens.cssVariables.escapeForStyleTag()
        val escapedThemeJson = input.themeTokens.jsObject
            .replace("\\", "\\\\")
            .replace("</script>", "<\\/script>")
            .replace("</Script>", "<\\/Script>")
            .replace("</SCRIPT>", "<\\/SCRIPT>")
        val themeExposureScript = "window.TsundokuTheme = $escapedThemeJson;"

        return """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <script>${input.imageErrorScript}</script>
                <style>
                    $escapedThemeCss
                    $chapterDividerCss
                    $CHAPTER_TAG_NAME {
                        display: block;
                        contain: content;
                    }
                    /* body keeps the user's margin (that's the paged reading gutter) but still needs
                       its own overflow:hidden - its box is only pageWidth wide, so without this the
                       overflowing multicol columns bleed text into the margin on either side. */
                    html.$PAGED_BODY_CLASS {
                        height: 100%;
                        overflow: hidden;
                        margin: 0;
                    }
                    html.$PAGED_BODY_CLASS body {
                        overflow: hidden;
                    }
                    html.$PAGED_BODY_CLASS #$TSUNDOKU_CHAPTERS_CONTAINER_ID {
                        column-gap: 0;
                        column-fill: auto;
                        height: 100%;
                        box-sizing: border-box;
                        will-change: transform;
                        transition: transform 220ms ease;
                    }
                    /* Suppressed via JS (transition: none) around any non-user-turn transform change
                       (restore, resize/rotation repagination, chapter append) - see setTransform(). */
                    html.$PAGED_BODY_CLASS #$TSUNDOKU_CHAPTERS_CONTAINER_ID.$PAGED_NO_TRANSITION_CLASS {
                        transition: none;
                    }
                    /* Media taller than a page would be cut off; --td-page-h comes from the paged reader. */
                    html.$PAGED_BODY_CLASS img,
                    html.$PAGED_BODY_CLASS svg,
                    html.$PAGED_BODY_CLASS video,
                    html.$PAGED_BODY_CLASS .td-img-error {
                        max-height: var(--td-page-h, 100vh);
                        box-sizing: border-box;
                    }
                    html.$PAGED_BODY_CLASS img {
                        width: auto;
                        object-fit: contain;
                    }
                    html.$PAGED_BODY_CLASS img,
                    html.$PAGED_BODY_CLASS .td-img-error,
                    html.$PAGED_BODY_CLASS table,
                    html.$PAGED_BODY_CLASS pre,
                    html.$PAGED_BODY_CLASS blockquote,
                    html.$PAGED_BODY_CLASS figure {
                        break-inside: avoid;
                    }
                    /* The infinite-scroll chapter-boundary marker (chapterDividerCss above) renders
                       as a visible hr-like line in continuous mode; in paged mode it would show up
                       as a stray horizontal line mid-page instead of a clean boundary, so keep it
                       invisible here regardless of infinite scroll. */
                    html.$PAGED_BODY_CLASS .$CHAPTER_DIVIDER_CLASS {
                        visibility: hidden !important;
                        height: 0 !important;
                        margin: 0 !important;
                        padding: 0 !important;
                        border: none !important;
                    }
                    /* Pull-to-refresh-style edge badge - icon only, no chapter title text. */
                    .$PAGED_TRANSITION_CLASS {
                        position: fixed;
                        top: 0;
                        bottom: 0;
                        width: 72px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        opacity: 0;
                        pointer-events: none;
                        transition: opacity 150ms ease;
                        z-index: 2147483647;
                    }
                    .$PAGED_TRANSITION_CLASS[data-side="start"] { left: 0; }
                    .$PAGED_TRANSITION_CLASS[data-side="end"] { right: 0; }
                    .$PAGED_TRANSITION_CLASS.$VISIBLE_CLASS {
                        opacity: 1;
                    }
                    .$PAGED_TRANSITION_BADGE_CLASS {
                        width: 40px;
                        height: 40px;
                        border-radius: 50%;
                        background: rgba(128, 128, 128, 0.4);
                        color: inherit;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                    }
                    img {
                        max-width: 100%;
                        height: auto;
                        display: block;
                        margin: 8px auto;
                        min-height: 100px;
                        background: rgba(150, 150, 150, 0.2) url('data:image/svg+xml;utf8,<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40" viewBox="0 0 50 50"><circle cx="25" cy="25" r="20" fill="none" stroke="%23888" stroke-width="5" stroke-dasharray="31.4 31.4"><animateTransform attributeName="transform" type="rotate" from="0 25 25" to="360 25 25" dur="1s" repeatCount="indefinite"/></circle></svg>') no-repeat center center;
                    }
                    video {
                        max-width: 100%;
                        height: auto;
                    }
                    .td-img-error {
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        justify-content: center;
                        gap: 6px;
                        max-width: 100%;
                        width: 100%;
                        min-height: 120px;
                        margin: 8px auto;
                        padding: 12px;
                        box-sizing: border-box;
                        border: 1px dashed currentColor;
                        border-radius: 8px;
                        background: rgba(150, 150, 150, 0.15);
                        text-align: center;
                        text-indent: 0;
                        font-size: 0.85em;
                        line-height: 1.3;
                        overflow: hidden;
                        break-inside: avoid;
                        user-select: none;
                        -webkit-user-select: none;
                    }
                    .td-img-error-msg { font-weight: bold; opacity: 0.85; }
                    .td-img-error-url {
                        opacity: 0.7;
                        font-size: 0.85em;
                        word-break: break-all;
                        max-width: 100%;
                        display: -webkit-box;
                        -webkit-line-clamp: 3;
                        -webkit-box-orient: vertical;
                        overflow: hidden;
                    }
                    .td-img-error-actions { display: flex; gap: 8px; flex-wrap: wrap; justify-content: center; }
                    .td-img-error-actions button {
                        font: inherit;
                        color: inherit;
                        background: rgba(150, 150, 150, 0.25);
                        border: 1px solid currentColor;
                        border-radius: 16px;
                        padding: 6px 14px;
                    }
                    $hideHeadingCss
                    $mediaBlockCss
                </style>
                <style id="$STYLE_ID_CUSTOM">$escapedInitialStyle</style>
                <script>${input.tsundokuScript}</script>
                <script>$themeExposureScript</script>
            </head>
            <body>
                $chapterDivider
                $chapterWrapperStart
                $finalContent
                $chapterWrapperEnd
            </body>
            </html>
        """.trimIndent()
    }

    @Suppress("ktlint:standard:max-line-length")
    private fun buildChapterDivider(
        chapterId: Long,
        chapterName: String,
        chapterNumber: Double,
        chapterPath: String,
        input: DocumentInput,
    ): String {
        if (chapterId == -1L || !input.infiniteScrollEnabled) return ""
        val absoluteUrl = NovelWebViewChapterMeta
            .toAbsoluteChapterUrl(chapterPath, input.chapter?.chapter?.url)
            .htmlAttributeEscape()
        val name = chapterName.htmlAttributeEscape()
        val path = chapterPath.htmlAttributeEscape()
        // visibility:hidden (not display:none) so the first chapter's boundary marker still
        // generates a layout box: getBoundingClientRect().top on a display:none element is always 0,
        // which made updateChapterBoundaries record startOffset = scrollY (the scroll position at
        // requery time) instead of the chapter's true top, zeroing progress and misattributing
        // scroll to the wrong chapter whenever a reflow re-queried mid-scroll.
        return """<div class="$CHAPTER_DIVIDER_CLASS" $CHAPTER_ID_ATTR="$chapterId" $CHAPTER_TITLE_ATTR="$name" $CHAPTER_NUMBER_ATTR="$chapterNumber" $CHAPTER_PATH_ATTR="$path" $CHAPTER_URL_ATTR="$absoluteUrl" style="visibility:hidden;height:0;margin:0;padding:0;border:none;"></div>"""
    }

    private fun buildChapterWrapper(
        chapterId: Long,
        chapterName: String,
        chapterNumber: Double,
        chapterPath: String,
        input: DocumentInput,
    ): Pair<String, String> {
        if (chapterId == -1L) return "" to ""
        val absoluteUrl = NovelWebViewChapterMeta
            .toAbsoluteChapterUrl(chapterPath, input.chapter?.chapter?.url)
            .htmlAttributeEscape()
        val name = chapterName.htmlAttributeEscape()
        val path = chapterPath.htmlAttributeEscape()

        @Suppress("ktlint:standard:max-line-length")
        val start = """<$CHAPTER_TAG_NAME $CHAPTER_ID_ATTR="$chapterId" $CHAPTER_TITLE_ATTR="$name" $CHAPTER_NUMBER_ATTR="$chapterNumber" $CHAPTER_PATH_ATTR="$path" $CHAPTER_URL_ATTR="$absoluteUrl" $TSUNDOKU_CHAPTER_ATTR="1">"""
        val end = "</$CHAPTER_TAG_NAME>"
        return start to end
    }

    // The parser moves a leading <style> or <link> into <head>, so it's carried over.
    internal fun extractBodyOrFallback(html: String): String = try {
        val doc = org.jsoup.Jsoup.parse(html)
        val body = doc.body()
        val headStyles = doc.head().select("style, link[rel~=(?i)stylesheet]").joinToString("") { it.outerHtml() }
        when {
            body.hasText() -> headStyles + body.html()
            body.children().isNotEmpty() -> headStyles + body.html()
            else -> html
        }
    } catch (_: Exception) {
        html
    }

    internal fun String.escapeForStyleTag(): String =
        replace(Regex("</style>", RegexOption.IGNORE_CASE)) { "<\\/" + it.value.substring(2) }
}
