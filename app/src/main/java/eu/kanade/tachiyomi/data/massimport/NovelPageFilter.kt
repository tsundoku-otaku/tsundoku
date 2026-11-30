package eu.kanade.tachiyomi.data.massimport

import java.net.URLDecoder

/**
 * Recognizes pasted page paths that can never be a novel/series entry (static files, listing,
 * search and taxonomy pages, chapter pages), so an unresolved URL is rejected instead of stored.
 */
object NovelPageFilter {
    private val STATIC_EXTENSION = Regex("\\.(jpe?g|png|webp|gif|svg|avif|bmp|ico|css|js|json|xml|txt|pdf)$")
    private val INTERNAL_SEGMENTS = setOf("wp-content", "wp-json", "wp-admin", "wp-includes", "api", "cdn-cgi")
    private val TAXONOMY_SEGMENTS = setOf(
        "genre", "genres", "tag", "tags", "category", "categories", "browse", "search",
    )
    private val TAXONOMY_PREFIX = Regex("^(genre|genres|tag|tags|category|categories)-")
    private val LISTING_ROOTS = setOf(
        "series", "novel", "novels", "manga", "book", "books", "story", "stories", "comics",
        "list", "latest", "popular", "ranking", "all", "completed", "ongoing", "updates",
    )
    private val SEARCH_KEYS = setOf("s", "q", "search", "keyword", "query")
    private val GENRE_KEY = Regex("^(include|exclude)?(genres?|tags?|categor(y|ies))(\\[])?$")
    private val CHAPTER_SLUG = Regex("(^|[-_])chapter[-_]?\\d")

    /**
     * @param listing true for urls a source stored itself (listing results): API paths and
     * chapter-like slugs can be legitimate there.
     */
    fun isNotNovelPage(path: String, listing: Boolean = false): Boolean {
        val pathPart = path.substringBefore('#').substringBefore('?').lowercase()
        val query = path.substringBefore('#').substringAfter('?', "")
        val segments = pathPart.split('/').filter { it.isNotEmpty() }

        if (segments.isEmpty() || segments.singleOrNull() == "0") return true
        if (STATIC_EXTENSION.containsMatchIn(segments.last())) return true
        if (segments.any { it in TAXONOMY_SEGMENTS }) return true
        if (!listing && segments.any { it in INTERNAL_SEGMENTS }) return true
        if (TAXONOMY_PREFIX.containsMatchIn(segments.first())) return true

        val paged = segments.size >= 2 && segments[segments.size - 2] == "page" && segments.last().all(Char::isDigit)
        val withoutPaging = if (paged) segments.dropLast(2) else segments
        if (withoutPaging.all { it in LISTING_ROOTS }) return true

        val keys = query.split('&')
            .map { key -> runCatching { URLDecoder.decode(key.substringBefore('='), "UTF-8") }.getOrDefault(key).lowercase() }
            .filter { it.isNotEmpty() }
        if (keys.any { it in SEARCH_KEYS || GENRE_KEY.matches(it) }) return true

        if (!listing) {
            if (segments.any { it == "chapter" }) return true
            if (CHAPTER_SLUG.containsMatchIn(segments.last())) return true
            val read = segments.indexOf("read")
            if (read >= 0 && segments.size - read > 2) return true
        }
        return false
    }

    /** `/novel/novel/x` -> `/novel/x`; keeps the leading slash and query. */
    fun collapseDuplicatePrefix(path: String): String {
        val leadingSlash = path.startsWith('/')
        val pathPart = path.substringBefore('?')
        val query = path.substring(pathPart.length)
        val segments = pathPart.split('/').filter { it.isNotEmpty() }.toMutableList()
        var changed = false
        while (segments.size > 2 && segments[0].equals(segments[1], ignoreCase = true) && segments[0].any { !it.isDigit() }) {
            segments.removeAt(0)
            changed = true
        }
        if (!changed) return path
        val trailing = if (pathPart.endsWith('/')) "/" else ""
        return (if (leadingSlash) "/" else "") + segments.joinToString("/") + trailing + query
    }
}
