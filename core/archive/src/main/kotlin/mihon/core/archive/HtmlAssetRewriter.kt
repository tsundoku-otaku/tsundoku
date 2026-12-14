package mihon.core.archive

import org.jsoup.parser.Parser

/** Shared HTML resource-URL discovery and rewriting for the embedder and local-novel resolver. */
object HtmlAssetRewriter {

    private val RESOURCE_TAG_REGEX = Regex(
        "<(?:img|source|video|audio|track|embed|object|image|link|script)\\b(?:\"[^\"]*\"|'[^']*'|[^>])*>",
        RegexOption.IGNORE_CASE,
    )
    private val URL_ATTR_REGEX = Regex(
        "(?<![\\w:-])(data-srcset|data-src|data-lazy-src|data-original|data-lazy|src|href|poster|data|srcset|xlink:href)(\\s*=\\s*)(?:([\"'])(.*?)\\3|([^\\s\"'>]+))",
        RegexOption.IGNORE_CASE,
    )
    private val CSS_URL_REGEX = Regex(
        "url\\(\\s*([\"']?)([^\"')]+)\\1\\s*\\)",
        RegexOption.IGNORE_CASE,
    )
    private val STYLE_BLOCK_REGEX = Regex(
        "(<style\\b[^>]*>)(.*?)(</style>)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val IMAGE_TAG_REGEX = Regex(
        "<img\\b(?:\"[^\"]*\"|'[^']*'|[^>])*>",
        RegexOption.IGNORE_CASE,
    )
    private val IMAGE_ATTR_REGEX = Regex(
        "(?<![\\w:-])(src|srcset)(\\s*=\\s*)(?:([\"'])(.*?)\\3|([^\\s\"'>]+))",
        RegexOption.IGNORE_CASE,
    )
    private val LAZY_ATTR_REGEX = Regex(
        "(?<![\\w:-])(data-srcset|${LAZY_SRC_ATTRIBUTES.joinToString("|")})(\\s*=\\s*)" +
            "(?:([\"'])(.*?)\\3|([^\\s\"'>]+))",
        RegexOption.IGNORE_CASE,
    )

    // An unclosed string ends at the line break, so every quote is read once.
    private const val CSS_STRING = "\"(?:[^\"\\\\\\n]++|\\\\.)*+\"?|'(?:[^'\\\\\\n]++|\\\\.)*+'?"
    private val CSS_STRING_REGEX = Regex(CSS_STRING, RegexOption.DOT_MATCHES_ALL)

    // Comments and strings are matched too, so a "background:" inside one can be skipped.
    private val BG_PROPERTY_REGEX = Regex(
        "/\\*.*?(?:\\*/|\\z)|$CSS_STRING|(background(?:-image)?\\s*:)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val OPEN_TAG_REGEX = Regex("<[a-z](?:\"[^\"]*\"|'[^']*'|[^>\"']++)*+>", RegexOption.IGNORE_CASE)

    // Every attribute, with its value if any, so a "style=" inside another attribute's value isn't taken
    // for one. Possessive, so a long name without a value is read once.
    private val TAG_ATTR_REGEX = Regex(
        "([^\\s\"'<>/=]++)(?:(\\s*+=\\s*+)(?:([\"'])(.*?)\\3|([^\\s\"'>]+)))?",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val PICTURE_BLOCK_REGEX = Regex(
        "(<picture\\b[^>]*>)(.*?)(</picture>)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val PICTURE_SOURCE_TAG_REGEX = Regex(
        "<source\\b(?:\"[^\"]*\"|'[^']*'|[^>])*>",
        RegexOption.IGNORE_CASE,
    )

    private fun MatchResult.attrValue(quoteGroup: Int): String {
        val quotedGroup = quoteGroup + 1
        val bareGroup = quoteGroup + 2
        return if (groupValues[quoteGroup].isNotEmpty()) groupValues[quotedGroup] else groupValues[bareGroup]
    }

    private fun srcOf(tag: String): String? =
        IMAGE_ATTR_REGEX.findAll(tag)
            .firstOrNull { it.groupValues[1].equals("src", ignoreCase = true) }?.attrValue(quoteGroup = 3)

    // The image a lazy loader would show. data-src always wins; the others only stand in for a placeholder.
    private fun lazyLoadSrc(tag: String): String? {
        val attrs = LAZY_ATTR_REGEX.findAll(tag)
            .associate { it.groupValues[1].lowercase() to it.attrValue(quoteGroup = 3) }
        if (attrs.isEmpty()) return null
        val src = srcOf(tag).orEmpty()
        // Already saved: an edit must not swap it for the web address again.
        if (src.startsWith(NOVEL_IMAGE_SCHEME) || tag.contains(ORIGINAL_SRC_ATTR, ignoreCase = true)) return null
        attrs["data-src"]?.takeIf {
            isImageAddress(it) && !it.startsWith("data:", ignoreCase = true)
        }?.let { return it }
        if (!isPlaceholderSrc(src)) return null
        lazyImageSource(attrs::get)?.let { return it }
        if (!tag.startsWith("<img", ignoreCase = true)) return null
        return srcsetCandidates(attrs["data-srcset"].orEmpty())
            .maxByOrNull { (_, size) -> size?.dropLast(1)?.toDoubleOrNull() ?: 0.0 }?.first
    }

    fun rewriteHtml(content: String, toScheme: (String) -> String?): String {
        val withTags = RESOURCE_TAG_REGEX.replace(content) { tagMatch ->
            URL_ATTR_REGEX.replace(tagMatch.value) { attr ->
                val name = attr.groupValues[1]
                val eq = attr.groupValues[2]
                val quote = attr.groupValues[3]
                val value = attr.attrValue(quoteGroup = 3)
                val isFlag = LAZY_SRC_ATTRIBUTES.any { it.equals(name, ignoreCase = true) } && !isImageAddress(value)
                val newValue = when {
                    name.endsWith("srcset", ignoreCase = true) -> rewriteSrcset(value, toScheme)
                    isFlag -> value
                    else -> toScheme(value) ?: value
                }
                "$name$eq$quote$newValue$quote"
            }
        }
        val withStyleBlocks = STYLE_BLOCK_REGEX.replace(withTags) { m ->
            "${m.groupValues[1]}${rewriteCssUrls(m.groupValues[2], toScheme)}${m.groupValues[3]}"
        }
        return mapStyleAttributes(withStyleBlocks) { rewriteCssUrls(it, toScheme) }
    }

    fun rewriteCssUrls(css: String, toScheme: (String) -> String?): String {
        return CSS_URL_REGEX.replace(css) { m ->
            val quote = m.groupValues[1]
            val url = m.groupValues[2]
            "url($quote${toScheme(url) ?: url}$quote)"
        }
    }

    fun rewriteSrcset(srcset: String, toScheme: (String) -> String?): String {
        return srcsetCandidates(srcset).joinToString(", ") { (url, descriptor) ->
            listOfNotNull(toScheme(url) ?: url, descriptor).joinToString(" ")
        }
    }

    fun extractImageUrls(content: String): Set<String> {
        val urls = mutableSetOf<String>()
        fun addIfFetchable(url: String) {
            if (url.isNotBlank() && !url.startsWith("data:", ignoreCase = true)) urls.add(url)
        }
        fun collectFromTag(tag: String) {
            val lazySrc = lazyLoadSrc(tag)
            IMAGE_ATTR_REGEX.findAll(tag).forEach { attr ->
                val name = attr.groupValues[1]
                val value = attr.attrValue(quoteGroup = 3)
                if (name.equals("srcset", ignoreCase = true)) {
                    srcsetCandidates(value).forEach { addIfFetchable(it.first) }
                } else if (lazySrc == null) {
                    addIfFetchable(value)
                }
            }
            if (lazySrc != null) addIfFetchable(lazySrc)
        }

        IMAGE_TAG_REGEX.findAll(content).forEach { collectFromTag(it.value) }
        PICTURE_BLOCK_REGEX.findAll(content).forEach { block ->
            PICTURE_SOURCE_TAG_REGEX.findAll(block.groupValues[2]).forEach { collectFromTag(it.value) }
        }
        mapBackgroundUrls(content) { url ->
            addIfFetchable(url)
            null
        }

        return urls
    }

    /** Attribute keeping a saved image's web address, for copying or refetching it. */
    const val ORIGINAL_SRC_ATTR = "data-td-original"

    fun rewriteImageUrls(
        content: String,
        originalOf: (String) -> String? = { null },
        toScheme: (String) -> String?,
    ): String {
        fun withOriginal(tag: String, newTag: String): String {
            if (!tag.startsWith("<img", ignoreCase = true) || tag.contains(ORIGINAL_SRC_ATTR, ignoreCase = true)) {
                return newTag
            }
            val src = lazyLoadSrc(tag) ?: srcOf(tag) ?: return newTag
            if (toScheme(src) == null) return newTag
            val original = originalOf(src)?.replace("&", "&amp;")?.replace("\"", "&quot;") ?: return newTag
            return "<img $ORIGINAL_SRC_ATTR=\"$original\"" + newTag.substring(4)
        }

        fun rewriteAttrs(tag: String): String {
            val lazySrc = lazyLoadSrc(tag)
            // A lazy image that couldn't be saved only has its web address, which is no better than a real src.
            val lazyTarget = lazySrc?.let(toScheme)
                ?.takeIf { !it.startsWith("http", ignoreCase = true) || isPlaceholderSrc(srcOf(tag).orEmpty()) }
            // A lazy loader copies its attribute into src later, so it must point at the saved copy too.
            val withLazy = if (lazySrc == null) {
                tag
            } else {
                LAZY_ATTR_REGEX.replace(tag) { attr ->
                    val (name, eq, quote) = attr.destructured
                    val mapped = toScheme(attr.attrValue(quoteGroup = 3))
                    if (mapped == null) attr.value else "$name$eq$quote$mapped$quote"
                }
            }
            val rewritten = IMAGE_ATTR_REGEX.replace(withLazy) { attr ->
                val name = attr.groupValues[1]
                val eq = attr.groupValues[2]
                val quote = attr.groupValues[3]
                val value = attr.attrValue(quoteGroup = 3)
                val newValue = when {
                    name.equals("srcset", ignoreCase = true) -> rewriteSrcset(value, toScheme)
                    lazySrc != null -> lazyTarget ?: value
                    else -> toScheme(value) ?: value
                }
                "$name$eq$quote$newValue$quote"
            }
            if (lazyTarget == null || srcOf(tag) != null || !tag.startsWith("<img", ignoreCase = true)) return rewritten
            return "<img src=\"$lazyTarget\"" + rewritten.substring(4)
        }

        fun rewriteTag(tag: String): String = withOriginal(tag, rewriteAttrs(tag))

        val withImgTags = IMAGE_TAG_REGEX.replace(content) { rewriteTag(it.value) }
        val withSourceTags = PICTURE_BLOCK_REGEX.replace(withImgTags) { block ->
            val rewrittenInner = PICTURE_SOURCE_TAG_REGEX.replace(block.groupValues[2]) { rewriteTag(it.value) }
            "${block.groupValues[1]}$rewrittenInner${block.groupValues[3]}"
        }
        return mapBackgroundUrls(withSourceTags, toScheme)
    }

    // Only <style> blocks and style attributes hold CSS; the same words in the chapter's text are left alone.
    private fun mapBackgroundUrls(html: String, map: (String) -> String?): String {
        val withStyleBlocks = STYLE_BLOCK_REGEX.replace(html) { m ->
            "${m.groupValues[1]}${mapCssBackgroundUrls(m.groupValues[2], map)}${m.groupValues[3]}"
        }
        return mapStyleAttributes(withStyleBlocks) { mapCssBackgroundUrls(it, map) }
    }

    // The css is unescaped for [map], since serializers write a quote in url("a.png") as &quot;.
    private fun mapStyleAttributes(html: String, map: (String) -> String): String =
        OPEN_TAG_REGEX.replace(html) { tag ->
            if (!tag.value.contains("url(", ignoreCase = true)) return@replace tag.value
            TAG_ATTR_REGEX.replace(tag.value) { m ->
                val (name, eq, quote) = m.destructured
                if (!name.equals("style", ignoreCase = true)) return@replace m.value
                val css = Parser.unescapeEntities(m.attrValue(quoteGroup = 3), true)
                val mapped = map(css)
                if (mapped == css) return@replace m.value
                var value = mapped.replace("&", "&amp;")
                if (quote != "'") value = value.replace("\"", "&quot;")
                if (quote != "\"") value = value.replace("'", "&#39;")
                val newQuote = if (quote.isEmpty() && value.any { it.isWhitespace() }) "\"" else quote
                "$name$eq$newQuote$value$newQuote"
            }
        }

    // Every url() in background-image and the background shorthand, reading each declaration once.
    private fun mapCssBackgroundUrls(css: String, map: (String) -> String?): String {
        val out = StringBuilder()
        var copied = 0
        var i = 0
        while (true) {
            val property = BG_PROPERTY_REGEX.find(css, i) ?: break
            i = property.range.last + 1
            if (property.groupValues[1].isEmpty()) continue
            while (i < css.length && css[i] != ';' && css[i] != '}') {
                val url = if (css[i] == 'u' || css[i] == 'U') CSS_URL_REGEX.matchAt(css, i) else null
                if (url == null) {
                    // A string is passed whole: the ";" in an inline svg doesn't end the declaration.
                    val isQuote = css[i] == '"' || css[i] == '\''
                    val string = if (isQuote) CSS_STRING_REGEX.matchAt(css, i) else null
                    i = (string?.range?.last ?: i) + 1
                    continue
                }
                i = url.range.last + 1
                val quote = url.groupValues[1]
                val mapped = map(url.groupValues[2]) ?: continue
                out.append(css, copied, url.range.first).append("url($quote$mapped$quote)")
                copied = i
            }
        }
        return out.append(css, copied, css.length).toString()
    }
}
