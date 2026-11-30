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
 * Deletes every item with [delete] and, right after an item's own delete succeeds, runs [cleanUp] for it before
 * the next item is deleted. [cleanUp] is skipped for an item whose delete fails.
 *
 * An item whose delete or cleanup returns false or throws is reported in [LocalNovelDeleteResult.failed] and the
 * remaining items are still processed. [onCleanUpFailure] is told about each failed cleanup, with the exception
 * if one was thrown.
 */
inline fun <T> deleteLocalNovelEntries(
    items: Collection<T>,
    delete: (T) -> Boolean,
    cleanUp: (T) -> Boolean,
    onCleanUpFailure: (T, Exception?) -> Unit = { _, _ -> },
): LocalNovelDeleteResult<T> {
    val deleted = mutableListOf<T>()
    val failed = mutableListOf<T>()
    items.forEach { item ->
        val removed = try {
            delete(item)
        } catch (_: Exception) {
            false
        }
        val success = removed &&
            try {
                cleanUp(item).also { cleaned -> if (!cleaned) onCleanUpFailure(item, null) }
            } catch (e: Exception) {
                onCleanUpFailure(item, e)
                false
            }
        if (success) deleted.add(item) else failed.add(item)
    }
    return LocalNovelDeleteResult(deleted, failed)
}
