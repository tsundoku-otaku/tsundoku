package mihon.core.archive

// Image rules shared by the downloader and the reader, so what one saves is what the other shows.

/** Attributes lazy loaders keep the real image in, most common first. */
val LAZY_SRC_ATTRIBUTES = listOf("data-src", "data-lazy-src", "data-original", "data-lazy")

private val LAZY_PLACEHOLDER_NAME =
    Regex("(?i)(blank|placeholder|lazy|loading|spacer|pixel|1x1)[^/]*\\.(gif|png|svg|jpe?g|webp)")

/** The src a lazy loader leaves until it swaps the real one in: missing, a data: placeholder or a spinner. */
fun isPlaceholderSrc(src: String): Boolean {
    val value = src.trim()
    return value.isEmpty() || value.startsWith("data:", ignoreCase = true) ||
        LAZY_PLACEHOLDER_NAME.containsMatchIn(value.substringAfterLast('/'))
}

/** False for a lazy attribute used as a flag, like data-lazy="true". */
internal fun isImageAddress(value: String): Boolean = value.any { it == '.' || it == '/' }

/** The first lazy attribute holding an address. */
fun lazyImageSource(attr: (String) -> String?): String? =
    LAZY_SRC_ATTRIBUTES.firstNotNullOfOrNull { key ->
        attr(key)?.trim()?.takeIf { !it.startsWith("data:", ignoreCase = true) && isImageAddress(it) }
    }

// The HTML srcset rules: a url runs to whitespace and gives up trailing commas, and its descriptors
// run to the next comma outside parentheses, so "a.jpg 1x,b.jpg 2x" is two candidates while a comma
// inside a url stays part of it.
fun srcsetCandidates(value: String): List<Pair<String, String?>> {
    val candidates = mutableListOf<Pair<String, String?>>()
    var i = 0
    while (i < value.length) {
        while (i < value.length && (value[i].isHtmlSpace() || value[i] == ',')) i++
        if (i >= value.length) break
        val urlStart = i
        while (i < value.length && !value[i].isHtmlSpace()) i++
        var url = value.substring(urlStart, i)
        if (url.endsWith(',')) {
            url = url.trimEnd(',')
            if (url.isNotEmpty()) candidates += url to null
            continue
        }
        val descriptorStart = i
        var depth = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '(') {
                depth++
            } else if (c == ')' && depth > 0) {
                depth--
            } else if (c == ',' && depth == 0) {
                break
            }
            i++
        }
        val descriptor = value.substring(descriptorStart, i).trim { it.isHtmlSpace() }.ifEmpty { null }
        candidates += url to descriptor
    }
    return candidates
}

// HTML splits srcset on ASCII whitespace only; a no-break space stays part of the url.
private fun Char.isHtmlSpace() = this == ' ' || this == '\t' || this == '\n' || this == '\u000C' || this == '\r'
