package tachiyomi.source.local

/**
 * Finds the child of the local novel base folder whose name is exactly [url]: either a novel folder or a single
 * loose file (e.g. one `.epub`). Urls that are not a plain child name (empty, `.`/`..`, or containing a path
 * separator) never match, so callers can never reach outside the base folder.
 *
 * Destructive operations must use this, so they never act on an entry other than the one that was selected.
 */
fun <T> findLocalNovelEntryByName(url: String, entries: List<T>, nameOf: (T) -> String?): T? {
    if (!isPlainChildName(url)) return null

    return entries.firstOrNull { nameOf(it) == url }
}

/**
 * Finds the entry that a stored novel url refers to, for reading. Like [findLocalNovelEntryByName], but older
 * library entries may store a file name without its extension, so a file with that name is accepted too.
 */
fun <T> resolveLocalNovelEntry(
    url: String,
    entries: List<T>,
    nameOf: (T) -> String?,
    isDirectory: (T) -> Boolean,
): T? {
    if (!isPlainChildName(url)) return null

    return findLocalNovelEntryByName(url, entries, nameOf)
        ?: entries.firstOrNull {
            !isDirectory(it) && nameOf(it)?.substringBeforeLast('.').orEmpty().equals(url, ignoreCase = true)
        }
}

private fun isPlainChildName(url: String): Boolean =
    url.isNotEmpty() && url != "." && url != ".." && url.none { it == '/' || it == '\\' }

class LocalNovelDeleteResult<T>(val deleted: List<T>, val failed: List<T>)

/**
 * Deletes every item with [delete]. An item whose delete returns false or throws is reported in
 * [LocalNovelDeleteResult.failed] and the remaining items are still processed.
 */
inline fun <T> deleteLocalNovelEntries(items: Collection<T>, delete: (T) -> Boolean): LocalNovelDeleteResult<T> {
    val deleted = mutableListOf<T>()
    val failed = mutableListOf<T>()
    items.forEach { item ->
        val success = try {
            delete(item)
        } catch (_: Exception) {
            false
        }
        if (success) deleted.add(item) else failed.add(item)
    }
    return LocalNovelDeleteResult(deleted, failed)
}
