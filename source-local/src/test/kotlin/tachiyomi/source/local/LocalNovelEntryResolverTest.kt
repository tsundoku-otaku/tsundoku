package tachiyomi.source.local

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.coroutines.cancellation.CancellationException

class LocalNovelEntryResolverTest {

    private data class Entry(val name: String?, val isDirectory: Boolean)

    private val folder = Entry("Folder Tale", isDirectory = true)
    private val epub = Entry("Lantern Harbor.epub", isDirectory = false)
    private val other = Entry("Moss and Ember.epub", isDirectory = false)
    private val entries = listOf(folder, epub, other)

    private fun resolve(url: String, list: List<Entry> = entries) =
        resolveLocalNovelEntry(url, list, { it.name }, { it.isDirectory })

    private fun resolveForDelete(url: String, list: List<Entry> = entries) =
        findLocalNovelEntryByName(url, list) { it.name }

    @Test
    fun `deletion finds a novel folder and a single file by exact name`() {
        assertEquals(folder, resolveForDelete("Folder Tale"))
        assertEquals(epub, resolveForDelete("Lantern Harbor.epub"))
    }

    @Test
    fun `deletion of a missing folder never falls back to a file with the same name`() {
        val sameStem = Entry("Story.epub", isDirectory = false)
        assertNull(resolveForDelete("Story", listOf(sameStem)))
    }

    @Test
    fun `deletion requires the exact case`() {
        assertNull(resolveForDelete("lantern harbor.epub"))
        assertNull(resolveForDelete("folder tale"))
    }

    @Test
    fun `resolves a novel folder by its exact name`() {
        assertEquals(folder, resolve("Folder Tale"))
    }

    @Test
    fun `resolves a single file novel by its exact file name`() {
        assertEquals(epub, resolve("Lantern Harbor.epub"))
    }

    @Test
    fun `resolves a single file novel by name without extension ignoring case`() {
        assertEquals(epub, resolve("lantern harbor"))
    }

    @Test
    fun `does not match a folder by name without extension`() {
        val dotted = Entry("Vol. 1", isDirectory = true)
        assertNull(resolve("Vol", listOf(dotted)))
    }

    @Test
    fun `prefers exact name over extension-less match`() {
        val plain = Entry("Lantern Harbor", isDirectory = true)
        assertEquals(plain, resolve("Lantern Harbor", listOf(epub, plain)))
    }

    @Test
    fun `returns null when nothing matches`() {
        assertNull(resolve("Paper Kite Atlas.epub"))
        assertNull(resolve("Lantern"))
    }

    @Test
    fun `never resolves urls that point outside the base folder`() {
        val nested = listOf(Entry("..", true), Entry(".", true), Entry("", false), epub)
        listOf("..", ".", "", "../Lantern Harbor.epub", "Folder Tale/Chapter 01.epub", "a\\b", "/").forEach {
            assertNull(resolve(it, nested), "url '$it' must not resolve")
            assertNull(resolveForDelete(it, nested), "url '$it' must not resolve for deletion")
        }
    }

    @Test
    fun `ignores entries without a name`() {
        assertNull(resolve("Lantern Harbor.epub", listOf(Entry(null, false))))
    }

    @Test
    fun `delete reports successes and failures separately and keeps going`(): Unit = runBlocking {
        val result = deleteLocalNovelEntries(
            items = listOf("a", "b", "c", "d"),
            delete = {
                when (it) {
                    "a" -> true
                    "b" -> false
                    "c" -> error("permission denied")
                    else -> true
                }
            },
            cleanUp = { true },
        )
        assertEquals(listOf("a", "d"), result.deleted)
        assertEquals(listOf("b", "c"), result.failed)
    }

    @Test
    fun `a cleanup that returns false or throws counts as a failure and keeps going`(): Unit = runBlocking {
        val reported = mutableListOf<Pair<String, String?>>()
        val result = deleteLocalNovelEntries(
            items = listOf("a", "b", "c", "d"),
            delete = { true },
            cleanUp = {
                when (it) {
                    "b" -> false
                    "c" -> error("database is locked")
                    else -> true
                }
            },
            onCleanUpFailure = { item, e -> reported.add(item to e?.message) },
        )
        assertEquals(listOf("a", "d"), result.deleted)
        assertEquals(listOf("b", "c"), result.failed)
        assertEquals(listOf("b" to null, "c" to "database is locked"), reported)
    }

    @Test
    fun `cleanup does not run after a failed delete`(): Unit = runBlocking {
        val cleaned = mutableListOf<String>()
        val reported = mutableListOf<String>()
        deleteLocalNovelEntries(
            items = listOf("a", "b", "c"),
            delete = {
                when (it) {
                    "a" -> false
                    "b" -> error("permission denied")
                    else -> true
                }
            },
            cleanUp = { cleaned.add(it) },
            onCleanUpFailure = { item, _ -> reported.add(item) },
        )
        assertEquals(listOf("c"), cleaned)
        assertEquals(emptyList<String>(), reported)
    }

    @Test
    fun `each item is cleaned up before the next item is deleted`(): Unit = runBlocking {
        val steps = mutableListOf<String>()
        deleteLocalNovelEntries(
            items = listOf("a", "b"),
            delete = { steps.add("delete $it") },
            cleanUp = { steps.add("clean $it") },
        )
        assertEquals(listOf("delete a", "clean a", "delete b", "clean b"), steps)
    }

    /** What a cancelled run did: the steps taken, the failures reported and what the call threw. */
    private class CancelledRun(val steps: List<String>, val reported: List<String>, val thrown: Throwable?)

    /**
     * Runs a deletion of `a`, `b`, `c` in its own coroutine, which [beforeStart], [onDelete] or [onCleanUp] can cancel.
     * Each cleanup suspends after [onCleanUp], as a database update does, and only records "cleaned" if it gets
     * past that point.
     */
    private fun runCancelled(
        beforeStart: (cancel: () -> Unit) -> Unit = {},
        onDelete: (item: String, cancel: () -> Unit) -> Unit = { _, _ -> },
        onCleanUp: (item: String, cancel: () -> Unit) -> Unit = { _, _ -> },
    ): CancelledRun = runBlocking {
        val steps = mutableListOf<String>()
        val reported = mutableListOf<String>()
        var thrown: Throwable? = null
        coroutineScope {
            launch {
                val job = currentCoroutineContext().job
                val cancel = { job.cancel() }
                beforeStart(cancel)
                try {
                    deleteLocalNovelEntries(
                        items = listOf("a", "b", "c"),
                        delete = {
                            steps.add("delete $it")
                            onDelete(it, cancel)
                            true
                        },
                        cleanUp = {
                            onCleanUp(it, cancel)
                            delay(1)
                            steps.add("cleaned $it")
                        },
                        onCleanUpFailure = { item, _ -> reported.add(item) },
                    )
                    steps.add("returned")
                } catch (e: Throwable) {
                    thrown = e
                    throw e
                }
            }
        }
        CancelledRun(steps, reported, thrown)
    }

    private fun assertStoppedByCancellation(run: CancelledRun, vararg steps: String) {
        assertEquals(steps.toList(), run.steps)
        assertEquals(emptyList<String>(), run.reported)
        assertTrue(run.thrown is CancellationException, "expected a cancellation, got ${run.thrown}")
    }

    @Test
    fun `nothing is deleted once already cancelled`() {
        val run = runCancelled(beforeStart = { cancel -> cancel() })
        assertStoppedByCancellation(run)
    }

    @Test
    fun `cancelling during a delete still cleans up that item and deletes nothing further`() {
        val run = runCancelled(onDelete = { item, cancel -> if (item == "b") cancel() })
        assertStoppedByCancellation(run, "delete a", "cleaned a", "delete b", "cleaned b")
    }

    @Test
    fun `cancelling during a cleanup lets it finish and deletes nothing further`() {
        val run = runCancelled(onCleanUp = { item, cancel -> if (item == "a") cancel() })
        assertStoppedByCancellation(run, "delete a", "cleaned a")
    }

    @Test
    fun `cancelling during the last cleanup is still rethrown`() {
        val run = runCancelled(onCleanUp = { item, cancel -> if (item == "c") cancel() })
        assertStoppedByCancellation(
            run,
            "delete a",
            "cleaned a",
            "delete b",
            "cleaned b",
            "delete c",
            "cleaned c",
        )
    }

    @Test
    fun `a cancellation thrown by delete or cleanup is rethrown, not counted as a failure`(): Unit = runBlocking {
        val reported = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        listOf("delete", "cleanup").forEach { failing ->
            val thrown = runCatching {
                deleteLocalNovelEntries(
                    items = listOf("a", "b"),
                    delete = {
                        deleted.add(it)
                        if (failing == "delete") throw CancellationException("stop")
                        true
                    },
                    cleanUp = { throw CancellationException("stop") },
                    onCleanUpFailure = { item, _ -> reported.add(item) },
                )
            }.exceptionOrNull()
            assertTrue(thrown is CancellationException, "$failing: expected a cancellation, got $thrown")
        }
        assertEquals(listOf("a", "a"), deleted)
        assertEquals(emptyList<String>(), reported)
    }

    @Test
    fun `delete of nothing succeeds with empty result`(): Unit = runBlocking {
        val result = deleteLocalNovelEntries(emptyList<String>(), delete = { true }, cleanUp = { true })
        assertEquals(0, result.deleted.size)
        assertEquals(0, result.failed.size)
    }
}
