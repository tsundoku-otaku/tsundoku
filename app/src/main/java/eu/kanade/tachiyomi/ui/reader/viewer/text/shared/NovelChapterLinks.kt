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
            val segments = link.pathSegments.filter { it.isNotEmpty() }
            val name = segments.lastOrNull() ?: return null
            val fullPath = segments.joinToString("/")
            val files = chapters.filter { '#' !in storedUrl(it) }
            return files.firstOrNull { storedUrl(it).trimStart('/') == fullPath }
                ?: files.firstOrNull { storedUrl(it).substringAfterLast('/') == name }
        }
        val key = webKey(link)
        return chapters.firstOrNull { chapter -> webUrl(chapter)?.toHttpUrlOrNull()?.let(::webKey) == key }
    }

    private fun webKey(url: HttpUrl): String = buildString {
        append(url.host.removePrefix("www."))
        if (url.port != HttpUrl.defaultPort(url.scheme)) append(':').append(url.port)
        append(url.encodedPath.trimEnd('/'))
        url.encodedQuery?.let { append('?').append(it) }
    }
}
