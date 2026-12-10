package tachiyomi.source.local

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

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

/**
 * The entries of the local novel base folder that the source lists for browsing, before any search or "Latest"
 * filter: folders and supported files, without hidden ones.
 */
fun <T> browsableLocalNovelEntries(
    entries: List<T>,
    nameOf: (T) -> String?,
    isDirectory: (T) -> Boolean,
    isSupportedFile: (T) -> Boolean,
): List<T> =
    entries
        .filterNot { nameOf(it).orEmpty().startsWith('.') }
        .filter { isDirectory(it) || isSupportedFile(it) }
        .distinctBy { nameOf(it).orEmpty() }

/** A child of the local novel base folder, as it was when it was listed: its exact name and its kind. */
data class LocalNovelEntryRef(val name: String, val isDirectory: Boolean)

/** A selected browse row and the entry to delete for it; null if the row did not stand for exactly one entry. */
data class LocalNovelDeleteTarget<T>(val item: T, val entry: LocalNovelEntryRef?)

/**
 * Works out which entry each browse row in [items] stands for. The browse list rewrites entry names into row urls
 * with [rewrite], so several entries can share one row. A row gets an entry only if the name of exactly one of
 * [browsableEntries] is rewritten to its url.
 *
 * [browsableEntries] must hold every entry the rows may stand for, not narrowed by a search or filter and including
 * entries seen earlier that are gone now, or a shared row could look like a single entry.
 */
fun <T> resolveLocalNovelDeleteTargets(
    items: Collection<T>,
    urlOf: (T) -> String,
    browsableEntries: List<LocalNovelEntryRef>,
    rewrite: (String) -> String,
): List<LocalNovelDeleteTarget<T>> {
    val entriesByUrl = browsableEntries.groupBy { rewrite(it.name) }
    return items.map { LocalNovelDeleteTarget(it, entriesByUrl[urlOf(it)]?.singleOrNull()) }
}

/**
 * The child to delete for [target]: the one with exactly that name, if it is still the same kind (folder or file).
 */
fun <T> findLocalNovelEntryToDelete(
    target: LocalNovelEntryRef,
    entries: List<T>,
    nameOf: (T) -> String?,
    isDirectory: (T) -> Boolean,
): T? =
    findLocalNovelEntryByName(target.name, entries, nameOf)?.takeIf { isDirectory(it) == target.isDirectory }

class LocalNovelDeleteResult<T>(val deleted: List<T>, val failed: List<T>)

/**
 * Deletes every item with [delete] and, right after an item's own delete succeeds, runs [cleanUp] for it before
 * the next item is deleted. [cleanUp] is skipped for an item whose delete fails.
 *
 * An item whose delete or cleanup returns false or throws is reported in [LocalNovelDeleteResult.failed] and the
 * remaining items are still processed. [onCleanUpFailure] is told about each failed cleanup, with the exception
 * if one was thrown.
 *
 * Cancelling the calling coroutine is not a failure: an item already being processed is finished, including its
 * [cleanUp], no further item is deleted, and the [CancellationException] is thrown to the caller.
 */
suspend fun <T> deleteLocalNovelEntries(
    items: Collection<T>,
    delete: (T) -> Boolean,
    cleanUp: suspend (T) -> Boolean,
    onCleanUpFailure: (T, Exception?) -> Unit = { _, _ -> },
): LocalNovelDeleteResult<T> {
    val deleted = mutableListOf<T>()
    val failed = mutableListOf<T>()
    items.forEach { item ->
        currentCoroutineContext().ensureActive()
        // Not cancellable, so that a deleted entry is never left without its cleanup.
        val success = withContext(NonCancellable) {
            val removed = try {
                delete(item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            removed &&
                try {
                    cleanUp(item).also { cleaned -> if (!cleaned) onCleanUpFailure(item, null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onCleanUpFailure(item, e)
                    false
                }
        }
        if (success) deleted.add(item) else failed.add(item)
    }
    currentCoroutineContext().ensureActive()
    return LocalNovelDeleteResult(deleted, failed)
}
