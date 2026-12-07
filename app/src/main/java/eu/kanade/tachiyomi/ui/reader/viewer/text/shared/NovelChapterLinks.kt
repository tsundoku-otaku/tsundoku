package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Matches a tapped link to one of the novel's own chapters, so it opens in the reader. */
internal object NovelChapterLinks {

    /**
     * [storedUrl] is the chapter url as saved, [webUrl] its absolute site url (null when it has none).
     * Local chapters are files in the novel folder, so links between them resolve under [localHost].
     */
    fun <T> find(
        url: String,
        localHost: String,
        chapters: List<T>,
        storedUrl: (T) -> String,
        webUrl: (T) -> String?,
    ): T? {
        val link = url.toHttpUrlOrNull() ?: return null
        if (link.host == localHost) {
            // The local origin is served on the default port only; another port is some other server.
            if (link.port != HttpUrl.defaultPort(link.scheme)) return null
            val segments = link.pathSegments.filter { it.isNotEmpty() }
            val name = segments.lastOrNull() ?: return null
            val fullPath = segments.joinToString("/")
            // EPUB chapters are "<folder>/<file>.epub#<entry>"; a '#' elsewhere is part of a file name.
            val files = chapters.filter { !EPUB_ENTRY.containsMatchIn(storedUrl(it)) }
            return files.firstOrNull { storedUrl(it).trimStart('/') == fullPath }
                ?: files.firstOrNull { storedUrl(it).substringAfterLast('/') == name }
        }
        val key = webKey(link)
        return chapters.firstOrNull { chapter -> webUrl(chapter)?.toHttpUrlOrNull()?.let(::webKey) == key }
    }

    private val EPUB_ENTRY = Regex("""\.epub#""", RegexOption.IGNORE_CASE)

    private fun webKey(url: HttpUrl): String = buildString {
        append(url.host.removePrefix("www."))
        if (url.port != HttpUrl.defaultPort(url.scheme)) append(':').append(url.port)
        append(url.encodedPath.trimEnd('/'))
        url.encodedQuery?.let { append('?').append(it) }
    }
}
