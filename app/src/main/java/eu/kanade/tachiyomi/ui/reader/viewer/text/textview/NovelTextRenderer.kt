package eu.kanade.tachiyomi.ui.reader.viewer.text.textview

import android.text.Html
import android.text.Selection
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.URLSpan
import android.view.View
import android.widget.TextView
import androidx.core.text.PrecomputedTextCompat
import androidx.core.widget.TextViewCompat
import eu.kanade.tachiyomi.data.translation.TranslationHtmlUtils
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.HtmlUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ProcessedContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class NovelTextRenderer(
    private val activity: ReaderActivity,
    private val preferences: ReaderPreferences,
    private val scope: CoroutineScope,
    private val onLink: (NovelLinkSpan, View) -> Unit,
) {

    fun render(
        block: ChapterTextBlock,
        processed: ProcessedContent,
        onTextSet: () -> Unit,
    ) {
        val rawHtmlMode = preferences.novelShowRawHtml.get()
        val plainTextMode = rawHtmlMode || processed.isPlainText

        var processedContent = if (!rawHtmlMode && processed.isPlainText &&
            TranslationHtmlUtils.hasSourceHashTag(processed.text)
        ) {
            TranslationHtmlUtils.extractTextFromHtml(processed.text)
        } else {
            processed.text
        }

        if (!plainTextMode) {
            processedContent = wrapParagraphs(processedContent)
        }

        val paragraphSpacing = if (rawHtmlMode) 0f else preferences.novelParagraphSpacing.get()
        val paragraphIndent = if (rawHtmlMode) 0f else preferences.novelParagraphIndent.get()
        val fontSize = preferences.novelFontSize.get()
        val density = activity.resources.displayMetrics.density
        val blockMedia = preferences.novelBlockMedia.get()

        val token = ++block.renderToken

        // Kept local until the final renderToken check so text and alt text are always committed
        // from the same render - a superseded render must not leave its alt list behind.
        var imageAlts: List<String> = emptyList()

        scope.launch {
            val imageGetter = if (!blockMedia && !plainTextMode) {
                val widthPx = block.chunkViews.firstOrNull()
                    ?.let { it.width - it.paddingLeft - it.paddingRight }
                    ?.takeIf { it > 0 }
                    // Not laid out yet: the screen minus the side margins, or images are cut at the sides.
                    ?: activity.resources.displayMetrics.widthPixels -
                    ((preferences.novelMarginLeft.get() + preferences.novelMarginRight.get()) * density).toInt()
                val baseUrl = withContext(Dispatchers.IO) { imageBaseUrl(processed.chapterUrl) }
                val originals = withContext(Dispatchers.Default) { HtmlUtils.savedImageOriginals(processedContent) }
                CoilImageGetter(activity, scope, widthPx, block::chunkViewFor, baseUrl, originals)
            } else {
                null
            }

            val spannable = withContext(Dispatchers.Default) {
                val spanned: CharSequence = if (plainTextMode) {
                    SpannableStringBuilder(processedContent)
                } else {
                    val cleanHtmlContent = normalizeHtmlForRendering(processedContent)
                    imageAlts = imageAltTexts(cleanHtmlContent)
                    Html.fromHtml(cleanHtmlContent, Html.FROM_HTML_MODE_LEGACY, imageGetter, null)
                }
                SpannableStringBuilder(spanned).also {
                    if (!plainTextMode) {
                        replaceLinkSpans(it)
                        replaceImageSpans(it)
                    }
                }
            }

            val spacingPx = (paragraphSpacing * fontSize * density).toInt()
            val indentPx = (paragraphIndent * fontSize * density).toInt()

            val chunks = withContext(Dispatchers.Default) {
                chunkRanges(spannable).map { (start, end) ->
                    SpannableStringBuilder(spannable.subSequence(start, end)).also {
                        if (spacingPx > 0 || indentPx > 0) {
                            applyParagraphSpans(it, spacingPx, indentPx)
                        }
                    }
                }
            }

            if (token != block.renderToken || !block.container.isAttachedToWindow) return@launch
            block.ensureChunkCount(chunks.size)

            if (chunks.isEmpty()) {
                block.chunkStarts = IntArray(0)
                block.fullText = ""
                block.imageAlts = emptyList()
                onTextSet()
                return@launch
            }

            val selectable = preferences.novelTextSelectable.get()
            val params = if (selectable) null else TextViewCompat.getTextMetricsParams(block.chunkViews.first())
            val (precomputed, fullText) = withContext(Dispatchers.Default) {
                params?.let { p -> chunks.map { PrecomputedTextCompat.create(it, p) } } to spannable.toString()
            }

            if (token != block.renderToken || !block.container.isAttachedToWindow) return@launch

            val starts = IntArray(chunks.size)
            var offset = 0
            chunks.forEachIndexed { i, chunk ->
                starts[i] = offset
                offset += chunk.length
            }

            block.clearSelections()
            if (precomputed != null) {
                precomputed.forEachIndexed { i, text ->
                    try {
                        TextViewCompat.setPrecomputedText(block.chunkViews[i], text)
                    } catch (_: IllegalArgumentException) {
                        block.chunkViews[i].text = chunks[i]
                    }
                }
            } else {
                chunks.forEachIndexed { i, chunk -> block.chunkViews[i].text = chunk }
            }
            block.chunkStarts = starts
            block.fullText = fullText
            block.imageAlts = imageAlts
            imageGetter?.startLoading()
            onTextSet()
        }
    }

    /**
     * Splits at the first paragraph boundary past every CHUNK_TARGET_CHARS so chunk
     * layouts stay small.
     */
    private fun chunkRanges(text: CharSequence): List<Pair<Int, Int>> {
        val length = text.length
        if (length == 0) return emptyList()
        val ranges = ArrayList<Pair<Int, Int>>(length / CHUNK_TARGET_CHARS + 1)
        var start = 0
        while (start < length) {
            var end = (start + CHUNK_TARGET_CHARS).coerceAtMost(length)
            if (end < length) {
                var newline = end
                while (newline < length && text[newline] != '\n') newline++
                end = if (newline < length) newline + 1 else length
            }
            ranges.add(start to end)
            start = end
        }
        return ranges
    }

    // The page url relative image paths resolve against: the chapter's, or the novel's when it has none.
    private fun imageBaseUrl(chapterUrl: String?): String? = runCatching {
        val source = activity.viewModel.source
        val sourceBase = when (source) {
            is eu.kanade.tachiyomi.jsplugin.source.JsSource -> source.baseUrl
            is eu.kanade.tachiyomi.source.online.HttpSource -> source.baseUrl
            else -> null
        }?.takeIf { it.isNotBlank() }
        eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.resolveWebViewBaseUrl(
            chapterUrl,
            (activity.viewModel.getMangaUrl() ?: activity.viewModel.manga?.url)
                .takeIf { chapterUrl.isNullOrBlank() || sourceBase == null },
            sourceBase,
        )
    }.getOrNull()

    private fun wrapParagraphs(html: String): String {
        var content = html.replace(Regex("<p>(?: |&#160;|&nbsp;)+"), "<p>")
        if (!content.contains("<p>", ignoreCase = true)) {
            content = content
                .replace("\n\n", "</p><p>")
                .replace("\r\n\r\n", "</p><p>")
            content = "<p>$content</p>"
        }
        return content
    }

    private fun replaceLinkSpans(text: SpannableStringBuilder) {
        text.getSpans(0, text.length, URLSpan::class.java).forEach { span ->
            val url = span.url.orEmpty()
            if (url.isBlank() || url.startsWith("#")) return@forEach
            // mailto:, tel: and the like keep their own handler; only web and relative links are ours.
            val scheme = SCHEME_REGEX.find(url)?.groupValues?.get(1)?.lowercase()
            if (scheme != null && scheme != "http" && scheme != "https") return@forEach
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            text.setSpan(NovelLinkSpan(url, onLink), start, end, flags)
        }
    }

    /**
     * Alt text of every `<img>` in [html], in document order - the same order in which
     * `Html.fromHtml` places object replacement characters (one per image) in the spannable.
     */
    private fun imageAltTexts(html: String): List<String> {
        return try {
            org.jsoup.Jsoup.parse(html).select("img").map { it.attr("alt") }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun normalizeHtmlForRendering(html: String): String {
        return try {
            val doc = org.jsoup.Jsoup.parse(html)
            doc.select("style, script").remove()
            unwrapPictureSources(doc)
            val targetWidth = activity.resources.displayMetrics.widthPixels
            doc.select("img").forEach { img ->
                applySrcsetCandidate(img, targetWidth)
                if (img.parent()?.tagName() != "p" && img.parent()?.tagName() != "div") {
                    img.wrap("<p style=\"text-align:center;\"></p>")
                }
            }
            doc.body().html()
        } catch (_: Exception) {
            html
        }
    }

    private fun applySrcsetCandidate(img: org.jsoup.nodes.Element, targetWidth: Int) {
        val srcset = img.attr("srcset").takeIf { it.isNotBlank() } ?: return
        val candidates = srcset.split(',').mapNotNull { entry ->
            val parts = entry.trim().split(Regex("\\s+"), limit = 2)
            val url = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val width = parts.getOrNull(1)?.trim()
                ?.let { Regex("^(\\d+)w$").find(it) }
                ?.groupValues?.get(1)?.toIntOrNull()
            url to width
        }
        if (candidates.isEmpty()) return
        val withWidth = candidates.filter { it.second != null }
        val best = withWidth.filter { it.second!! >= targetWidth }.minByOrNull { it.second!! }
            ?: withWidth.maxByOrNull { it.second!! }
            ?: candidates.first()
        img.attr("src", best.first)
    }

    private fun replaceImageSpans(text: SpannableStringBuilder) {
        for (span in text.getSpans(0, text.length, android.text.style.ImageSpan::class.java)) {
            if (span is ImageLineSpan) continue
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            text.setSpan(ImageLineSpan(span.drawable, span.source, preferences.novelLineHeight::get), start, end, flags)
        }
    }

    private fun applyParagraphSpans(spannable: Spannable, spacingPx: Int, indentPx: Int) {
        var i = 0
        var paragraphStart = 0
        while (i < spannable.length) {
            if (spannable[i] == '\n' || i == spannable.length - 1) {
                val paragraphEnd = i + 1
                if (spacingPx > 0 && paragraphEnd <= spannable.length) {
                    spannable.setSpan(
                        ParagraphSpacingSpan(spacingPx),
                        paragraphStart,
                        paragraphEnd,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                if (indentPx > 0 && paragraphEnd <= spannable.length) {
                    spannable.setSpan(
                        ParagraphIndentSpan(indentPx),
                        paragraphStart,
                        paragraphEnd,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                paragraphStart = paragraphEnd
            }
            i++
        }
    }

    companion object {
        private val SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
        private const val CHUNK_TARGET_CHARS = 6_000

        // <source> is void; Html.fromHtml corrupts the rest of the document without one.
        private val DECODABLE_IMAGE_TYPES = setOf(
            "image/jpeg",
            "image/jpg",
            "image/png",
            "image/webp",
            "image/gif",
            "image/bmp",
        )

        private fun org.jsoup.nodes.Element.isDecodableSource(): Boolean {
            val type = attr("type").trim().lowercase()
            return type.isEmpty() || type in DECODABLE_IMAGE_TYPES
        }

        internal fun unwrapPictureSources(doc: org.jsoup.nodes.Document) {
            doc.select("video source, audio source").remove()
            doc.select("picture").forEach { picture ->
                val sources = picture.select("source")
                val fallbackSrcset = sources.firstOrNull { it.isDecodableSource() && it.hasAttr("srcset") }
                    ?.attr("srcset")
                var img = picture.selectFirst("img")
                if (img == null) {
                    if (fallbackSrcset != null) {
                        img = picture.appendElement("img").attr("srcset", fallbackSrcset)
                    }
                } else if (!img.hasAttr("srcset") && fallbackSrcset != null) {
                    img.attr("srcset", fallbackSrcset)
                }
                sources.remove()
                picture.unwrap()
            }
        }

        fun clearTextViewSelection(textView: TextView) {
            val text = textView.text
            if (text is Spannable && text.isNotEmpty() &&
                Selection.getSelectionStart(text) >= 0
            ) {
                Selection.removeSelection(text)
            }
            if (textView.isFocused) {
                textView.clearFocus()
            }
        }
    }
}
