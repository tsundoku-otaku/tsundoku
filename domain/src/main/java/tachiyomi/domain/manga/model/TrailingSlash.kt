package tachiyomi.domain.manga.model

/** The URL with the trailing slash of its path toggled, keeping any query or fragment. */
fun trailingSlashVariant(url: String): String {
    val end = url.indexOfAny(charArrayOf('?', '#')).takeIf { it >= 0 } ?: url.length
    val path = url.substring(0, end)
    return (if (path.endsWith('/')) path.dropLast(1) else "$path/") + url.substring(end)
}
