package mihon.core.archive

/** Shared HTML resource-URL discovery and rewriting for the embedder and local-novel resolver. */
object HtmlAssetRewriter {

    private val RESOURCE_TAG_REGEX = Regex(
        "<(?:img|source|video|audio|track|embed|object|image|link|script)\\b(?:\"[^\"]*\"|'[^']*'|[^>])*>",
        RegexOption.IGNORE_CASE,
    )
    private val URL_ATTR_REGEX = Regex(
        "(?<![\\w:-])(data-srcset|data-src|src|href|poster|data|srcset|xlink:href)(\\s*=\\s*)(?:([\"'])(.*?)\\3|([^\\s\"'>]+))",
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
    private val STYLE_ATTR_REGEX = Regex(
        "(style\\s*=\\s*)([\"'])(.*?)\\2",
        RegexOption.IGNORE_CASE,
    )

    private val IMAGE_TAG_REGEX = Regex(
        "<img\\b(?:\"[^\"]*\"|'[^']*'|[^>])*>",
        RegexOption.IGNORE_CASE,
    )
    private val IMAGE_ATTR_REGEX = Regex(
        "(?<![\\w:-])(src|srcset)(\\s*=\\s*)(?:([\"'])(.*?)\\3|([^\\s\"'>]+))",
        RegexOption.IGNORE_CASE,
    )
    private val DATA_SRC_ATTR_REGEX = Regex(
        "(?<![\\w:-])data-src(\\s*=\\s*)(?:([\"'])(.*?)\\2|([^\\s\"'>]+))",
        RegexOption.IGNORE_CASE,
    )

    private val BG_PROPERTY_REGEX = Regex("background(?:-image)?\\s*:", RegexOption.IGNORE_CASE)
    private val OPEN_TAG_REGEX = Regex("<[a-z](?:\"[^\"]*\"|'[^']*'|[^>\"']++)*+>", RegexOption.IGNORE_CASE)

    // Every attribute with its value, so a "style=" inside another attribute's value isn't taken for one.
    private val TAG_ATTR_REGEX = Regex(
        "([^\\s\"'<>/=]+)(\\s*=\\s*)(?:([\"'])(.*?)\\3|([^\\s\"'>]+))",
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

    private fun lazyLoadSrc(tag: String): String? =
        DATA_SRC_ATTR_REGEX.find(tag)?.attrValue(quoteGroup = 2)?.takeIf { it.isNotBlank() }

    fun rewriteHtml(content: String, toScheme: (String) -> String?): String {
        val withTags = RESOURCE_TAG_REGEX.replace(content) { tagMatch ->
            URL_ATTR_REGEX.replace(tagMatch.value) { attr ->
                val name = attr.groupValues[1]
                val eq = attr.groupValues[2]
                val quote = attr.groupValues[3]
                val value = attr.attrValue(quoteGroup = 3)
                val newValue = if (name.endsWith("srcset", ignoreCase = true)) {
                    rewriteSrcset(value, toScheme)
                } else {
                    toScheme(value) ?: value
                }
                "$name$eq$quote$newValue$quote"
            }
        }
        val withStyleBlocks = STYLE_BLOCK_REGEX.replace(withTags) { m ->
            "${m.groupValues[1]}${rewriteCssUrls(m.groupValues[2], toScheme)}${m.groupValues[3]}"
        }
        return STYLE_ATTR_REGEX.replace(withStyleBlocks) { m ->
            val eqAndQuote = m.groupValues[1]
            val quote = m.groupValues[2]
            "$eqAndQuote$quote${rewriteCssUrls(m.groupValues[3], toScheme)}$quote"
        }
    }

    fun rewriteCssUrls(css: String, toScheme: (String) -> String?): String {
        return CSS_URL_REGEX.replace(css) { m ->
            val quote = m.groupValues[1]
            val url = m.groupValues[2]
            "url($quote${toScheme(url) ?: url}$quote)"
        }
    }

    fun rewriteSrcset(srcset: String, toScheme: (String) -> String?): String {
        return srcset.split(',').joinToString(", ") { candidate ->
            val trimmed = candidate.trim()
            if (trimmed.isEmpty()) return@joinToString candidate
            val spaceIdx = trimmed.indexOf(' ')
            val url = if (spaceIdx >= 0) trimmed.substring(0, spaceIdx) else trimmed
            val descriptor = if (spaceIdx >= 0) trimmed.substring(spaceIdx) else ""
            "${toScheme(url) ?: url}$descriptor"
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
                    value.split(',').forEach { candidate ->
                        val trimmed = candidate.trim()
                        if (trimmed.isNotEmpty()) {
                            val spaceIdx = trimmed.indexOf(' ')
                            addIfFetchable(if (spaceIdx >= 0) trimmed.substring(0, spaceIdx) else trimmed)
                        }
                    }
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
            val src = lazyLoadSrc(tag) ?: IMAGE_ATTR_REGEX.findAll(tag)
                .firstOrNull { it.groupValues[1].equals("src", ignoreCase = true) }?.attrValue(quoteGroup = 3)
                ?: return newTag
            if (toScheme(src) == null) return newTag
            val original = originalOf(src)?.replace("&", "&amp;")?.replace("\"", "&quot;") ?: return newTag
            return "<img $ORIGINAL_SRC_ATTR=\"$original\"" + newTag.substring(4)
        }

        fun rewriteAttrs(tag: String): String {
            val lazySrc = lazyLoadSrc(tag)
            // A lazy loader copies data-src into src later, so it must point at the saved copy too.
            val withLazy = if (lazySrc == null) {
                tag
            } else {
                DATA_SRC_ATTR_REGEX.replace(tag) { attr ->
                    val eq = attr.groupValues[1]
                    val quote = attr.groupValues[2]
                    "data-src$eq$quote${toScheme(lazySrc) ?: lazySrc}$quote"
                }
            }
            return IMAGE_ATTR_REGEX.replace(withLazy) { attr ->
                val name = attr.groupValues[1]
                val eq = attr.groupValues[2]
                val quote = attr.groupValues[3]
                val value = attr.attrValue(quoteGroup = 3)
                val newValue = when {
                    name.equals("srcset", ignoreCase = true) -> rewriteSrcset(value, toScheme)
                    lazySrc != null -> toScheme(lazySrc) ?: value
                    else -> toScheme(value) ?: value
                }
                "$name$eq$quote$newValue$quote"
            }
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
        return OPEN_TAG_REGEX.replace(withStyleBlocks) { tag ->
            TAG_ATTR_REGEX.replace(tag.value) { m ->
                val (name, eq, quote) = m.destructured
                if (!name.equals("style", ignoreCase = true)) return@replace m.value
                "$name$eq$quote${mapCssBackgroundUrls(m.attrValue(quoteGroup = 3), map)}$quote"
            }
        }
    }

    // Every url() in background-image and the background shorthand, reading each declaration once.
    private fun mapCssBackgroundUrls(css: String, map: (String) -> String?): String {
        val out = StringBuilder()
        var copied = 0
        var i = 0
        while (true) {
            i = (BG_PROPERTY_REGEX.find(css, i) ?: break).range.last + 1
            while (i < css.length && css[i] != ';' && css[i] != '}') {
                val url = if (css[i] == 'u' || css[i] == 'U') CSS_URL_REGEX.matchAt(css, i) else null
                if (url == null) {
                    i++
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
