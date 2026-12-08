package tachiyomi.source.local

import android.content.Context
import com.hippo.unifile.UniFile
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.source.local.image.LocalNovelCoverManager
import tachiyomi.source.local.io.LocalNovelSourceFileSystem
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import kotlin.coroutines.cancellation.CancellationException

class LocalNovelEntryResolverTest {

    private companion object {
        val baseFolder = mutableListOf<UniFile>()
        val context = mockk<Context>()

        init {
            Injekt.addSingleton<Context>(context)
            Injekt.addSingleton(
                mockk<LocalNovelSourceFileSystem> {
                    every { getFilesInBaseDirectory() } answers { baseFolder.toList() }
                },
            )
            Injekt.addSingleton(mockk<LocalNovelCoverManager> { every { find(any()) } returns null })
        }
    }

    private val deleteCalls = mutableListOf<UniFile>()

    /** The real Local novels source over a base folder holding [children]. */
    private fun localNovelSource(vararg children: UniFile): LocalNovelSource {
        setBaseFolder(*children)
        mockkStatic("tachiyomi.core.common.i18n.LocalizeKt")
        return try {
            every { context.stringResource(any<StringResource>()) } returns ""
            LocalNovelSource()
        } finally {
            unmockkStatic("tachiyomi.core.common.i18n.LocalizeKt")
        }
    }

    private fun setBaseFolder(vararg children: UniFile) {
        baseFolder.clear()
        baseFolder.addAll(children)
    }

    private fun child(
        childName: String,
        directory: Boolean = false,
        modified: Long = 0L,
        deletable: Boolean = true,
    ): UniFile {
        val child = mockk<UniFile>()
        every { child.name } returns childName
        every { child.isDirectory } returns directory
        every { child.lastModified() } returns modified
        every { child.delete() } answers {
            deleteCalls.add(child)
            deletable && baseFolder.remove(child)
        }
        return child
    }

    /** Runs [block] with a listing record registered, as a browse screen has for as long as it is open. */
    private fun <T> withListingRecord(block: (LocalNovelListingRecord) -> T): T {
        val record = LocalNovelListingRecord()
        LocalNovelSource.registerListingRecord(record)
        return try {
            block(record)
        } finally {
            LocalNovelSource.unregisterListingRecord(record)
        }
    }

    private fun LocalNovelSource.list() {
        runBlocking { getPopularManga(1) }
    }

    /** What one listing of this source records. */
    private fun LocalNovelSource.listedEntries(): List<LocalNovelEntryRef> = withListingRecord {
        list()
        it.snapshot()
    }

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
    fun `deletion removes exactly the listed folder or file`() {
        val tale = child("Folder Tale", directory = true)
        val harbor = child("Lantern Harbor.epub")
        val moss = child("Moss and Ember.epub")
        val source = localNovelSource(tale, harbor, moss)
        val refs = source.listedEntries().associateBy { it.name }

        assertTrue(source.deleteNovelEntry(refs.getValue("Folder Tale")))
        assertTrue(source.deleteNovelEntry(refs.getValue("Lantern Harbor.epub")))

        assertEquals(listOf(tale, harbor), deleteCalls)
    }

    @Test
    fun `deletion requires the exact case`() {
        val source = localNovelSource(child("Lantern Harbor.epub"), child("Folder Tale", directory = true))
        val refs = source.listedEntries()
        setBaseFolder(child("lantern harbor.epub"), child("folder tale", directory = true))

        refs.forEach { assertFalse(source.deleteNovelEntry(it), "'${it.name}' must not be deleted") }

        assertEquals(emptyList<UniFile>(), deleteCalls)
    }

    @Test
    fun `deletion reports an entry that could not be deleted`() {
        val locked = child("Lantern Harbor.epub", deletable = false)
        val source = localNovelSource(locked)

        assertFalse(source.deleteNovelEntry(source.listedEntries().single()))

        assertEquals(listOf(locked), deleteCalls)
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

    /** Stands in for the rewrite the browse list applies to entry names: trim, drop a trailing "/", cut at "#". */
    private val browseRewrite: (String) -> String = { it.trim().trimEnd('/').substringBefore('#') }

    private fun file(name: String) = LocalNovelEntryRef(name, isDirectory = false)

    private fun dir(name: String) = LocalNovelEntryRef(name, isDirectory = true)

    private fun targetsFor(rowUrls: List<String>, entries: List<LocalNovelEntryRef>) =
        resolveLocalNovelDeleteTargets(rowUrls, { it }, entries, browseRewrite)

    private fun entryFor(rowUrl: String, vararg entries: LocalNovelEntryRef) =
        targetsFor(listOf(rowUrl), entries.toList()).single().entry

    @Test
    fun `a row with an ordinary name stands for that entry`() {
        val tale = dir("Folder Tale")
        val harbor = file("Lantern Harbor.epub")
        assertEquals(harbor, entryFor("Lantern Harbor.epub", tale, harbor))
        assertEquals(tale, entryFor("Folder Tale", tale, harbor))
    }

    @Test
    fun `a row for a lone name containing a hash stands for that file`() {
        val numbered = file("Lantern Harbor #2.epub")
        assertEquals(numbered, entryFor("Lantern Harbor ", numbered, file("Moss.epub")))
    }

    @Test
    fun `a row for a lone name with edge spaces stands for that entry`() {
        val leading = file(" Quartz Road.epub")
        val trailing = dir("Moss Tale ")
        assertEquals(leading, entryFor("Quartz Road.epub", leading, file("Moss.epub")))
        assertEquals(trailing, entryFor("Moss Tale", trailing))
    }

    @Test
    fun `a row shared by two entries stands for neither`() {
        assertNull(entryFor("Story.epub", file("Story.epub"), file("Story.epub#draft.epub")))
        assertNull(entryFor("Story", dir("Story"), file("Story#2.epub")))
    }

    @Test
    fun `a row that no entry is rewritten to stands for nothing`() {
        assertNull(entryFor("Story", file("Story.epub"), file("Lantern Harbor.epub")))
        assertNull(entryFor("Story"))
    }

    @Test
    fun `each selected row is resolved on its own`() {
        val targets = targetsFor(
            rowUrls = listOf("Story.epub", "Moss.epub", "Gone.epub"),
            entries = listOf(file("Story.epub"), file("Story.epub#draft.epub"), file("Moss.epub")),
        )
        assertEquals(listOf(null, file("Moss.epub"), null), targets.map { it.entry })
        assertEquals(listOf("Story.epub", "Moss.epub", "Gone.epub"), targets.map { it.item })
    }

    @Test
    fun `browsable entries leave out hidden entries and unsupported files but keep every folder`() {
        val hidden = Entry(".Story.epub", isDirectory = false)
        val hiddenFolder = Entry(".trash", isDirectory = true)
        val unsupported = Entry("Story#notes.pdf", isDirectory = false)
        val all = listOf(folder, hidden, hiddenFolder, unsupported, epub)
        val browsable = browsableLocalNovelEntries(all, { it.name }, { it.isDirectory }) {
            it.name.orEmpty().endsWith(".epub")
        }
        assertEquals(listOf(folder, epub), browsable)
    }

    /**
     * A browse screen lists [source], [beforeTap] happens, the rows are resolved as the Delete action does,
     * [whileConfirming] changes the base folder, then deletion is confirmed. Returns the rows that could not be
     * deleted.
     */
    private fun deleteRows(
        source: LocalNovelSource,
        rowUrls: List<String>,
        beforeTap: () -> Unit = {},
        whileConfirming: () -> Unit = {},
    ): List<String> = withListingRecord { record ->
        source.list()
        beforeTap()
        val targets = targetsFor(rowUrls, record.snapshot())
        whileConfirming()
        runBlocking {
            deleteLocalNovelEntries(
                items = targets,
                delete = { target -> target.entry?.let(source::deleteNovelEntry) == true },
                cleanUp = { true },
            ).failed.map { it.item }
        }
    }

    /** A shared row whose first and only listing so far was [narrowed], which shows just one of its two files. */
    private fun assertSharedRowRefusedAfter(narrowed: suspend LocalNovelSource.() -> MangasPage) {
        val source = localNovelSource(
            child("Story.epub"),
            child("Story.epub#draft.epub", modified = System.currentTimeMillis()),
        )
        withListingRecord { record ->
            val shown = runBlocking { source.narrowed() }.mangas.map { it.url }
            assertEquals(listOf("Story.epub#draft.epub"), shown)

            assertEquals(listOf(file("Story.epub"), file("Story.epub#draft.epub")), record.snapshot())
            assertNull(targetsFor(listOf("Story.epub"), record.snapshot()).single().entry)
        }
    }

    @Test
    fun `a first listing that is a search records every entry, so a shared row is refused`() {
        assertSharedRowRefusedAfter { getSearchManga(1, "draft", FilterList()) }
    }

    @Test
    fun `a first listing that is Latest records every entry, so a shared row is refused`() {
        assertSharedRowRefusedAfter { getLatestUpdates(1) }
    }

    @Test
    fun `a shared row is refused after its row-mate is removed before Delete is tapped`() {
        listOf(false, true).forEach { listsAgain ->
            val story = child("Story.epub")
            val source = localNovelSource(story, child("Story.epub#draft.epub"))

            val failed = deleteRows(
                source,
                listOf("Story.epub"),
                beforeTap = {
                    setBaseFolder(story)
                    if (listsAgain) source.list()
                },
            )

            assertEquals(emptyList<UniFile>(), deleteCalls, "lists again: $listsAgain")
            assertEquals(listOf("Story.epub"), failed, "lists again: $listsAgain")
        }
    }

    @Test
    fun `a listing made through another instance of the source reaches the same record`() {
        val story = child("Story.epub")
        val first = localNovelSource(story)

        withListingRecord { record ->
            first.list()
            val replacement = localNovelSource(story, child("Story.epub#draft.epub"))
            replacement.list()

            assertNull(targetsFor(listOf("Story.epub"), record.snapshot()).single().entry)
        }
    }

    @Test
    fun `every registered record learns of a listing, and an unregistered one stops growing`() {
        val source = localNovelSource(child("Moss.epub"))

        withListingRecord { open ->
            val closed = withListingRecord { record ->
                source.list()
                record
            }
            setBaseFolder(child("Moss.epub"), child("Reef.epub"))
            source.list()

            assertEquals(listOf(file("Moss.epub")), closed.snapshot())
            assertEquals(listOf(file("Moss.epub"), file("Reef.epub")), open.snapshot())
        }
    }

    @Test
    fun `hidden entries and unsupported files are never recorded`() {
        val source = localNovelSource(
            child(".Story.epub"),
            child(".trash", directory = true),
            child("Story#notes.pdf"),
            child("Story", directory = true),
        )

        assertEquals(listOf(dir("Story")), source.listedEntries())
    }

    @Test
    fun `a name listed as a folder and later as a file is refused`() {
        val source = localNovelSource(child("Story", directory = true))
        val replacement = child("Story")

        val failed = deleteRows(
            source,
            listOf("Story"),
            beforeTap = {
                setBaseFolder(replacement)
                source.list()
            },
        )

        assertEquals(emptyList<UniFile>(), deleteCalls)
        assertEquals(listOf("Story"), failed)
    }

    @Test
    fun `a same-stem file is not deleted when the selected folder vanishes during the confirmation`() {
        val story = child("Story", directory = true)
        val sameStem = child("Story.epub")
        val source = localNovelSource(story, sameStem)

        val failed = deleteRows(source, listOf("Story")) { setBaseFolder(sameStem) }

        assertEquals(emptyList<UniFile>(), deleteCalls)
        assertEquals(listOf("Story"), failed)
    }

    @Test
    fun `nothing else is deleted when one entry of a shared row vanishes during the confirmation`() {
        val numbered = child("Story#2.epub")
        val source = localNovelSource(child("Story", directory = true), numbered)

        val failed = deleteRows(source, listOf("Story")) { setBaseFolder(numbered) }

        assertEquals(emptyList<UniFile>(), deleteCalls)
        assertEquals(listOf("Story"), failed)
    }

    @Test
    fun `nothing else is deleted when the resolved entry vanishes during the confirmation`() {
        val source = localNovelSource(child("Story#2.epub"))

        val failed = deleteRows(source, listOf("Story")) { setBaseFolder(child("Story#3.epub")) }

        assertEquals(emptyList<UniFile>(), deleteCalls)
        assertEquals(listOf("Story"), failed)
    }

    @Test
    fun `a folder replaced by a same-named file during the confirmation is not deleted`() {
        val source = localNovelSource(child("Story", directory = true))

        val failed = deleteRows(source, listOf("Story")) { setBaseFolder(child("Story")) }

        assertEquals(emptyList<UniFile>(), deleteCalls)
        assertEquals(listOf("Story"), failed)
    }

    @Test
    fun `a file replaced by a same-named folder during the confirmation is not deleted`() {
        val source = localNovelSource(child("Moss.epub"))

        val failed = deleteRows(source, listOf("Moss.epub")) {
            setBaseFolder(child("Moss.epub", directory = true))
        }

        assertEquals(emptyList<UniFile>(), deleteCalls)
        assertEquals(listOf("Moss.epub"), failed)
    }

    @Test
    fun `confirming deletes exactly the resolved entry even if another now shares its row`() {
        val numbered = child("Story#2.epub")
        val source = localNovelSource(numbered)

        val failed = deleteRows(source, listOf("Story")) {
            setBaseFolder(child("Story", directory = true), numbered)
        }

        assertEquals(listOf(numbered), deleteCalls)
        assertEquals(emptyList<String>(), failed)
    }

    @Test
    fun `delete of nothing succeeds with empty result`(): Unit = runBlocking {
        val result = deleteLocalNovelEntries(emptyList<String>(), delete = { true }, cleanUp = { true })
        assertEquals(0, result.deleted.size)
        assertEquals(0, result.failed.size)
    }
}
