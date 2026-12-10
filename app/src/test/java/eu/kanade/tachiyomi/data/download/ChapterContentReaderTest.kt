package eu.kanade.tachiyomi.data.download

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalNovelSource
import java.io.ByteArrayInputStream

class ChapterContentReaderTest {

    private val manga = Manga.create().copy(id = 1, title = "Novel")
    private val source = mockk<Source>()
    private val contentResolver = mockk<ContentResolver>()
    private val context = mockk<Context> {
        every { contentResolver } returns
            this@ChapterContentReaderTest.contentResolver
    }
    private val downloadProvider = mockk<DownloadProvider> {
        every { getValidChapterDirNames(any(), any(), any()) } answers { listOf(firstArg<String>()) }
    }

    private fun chapter(name: String) = Chapter.create().copy(
        id = name.hashCode().toLong(),
        name = name,
        url = "/$name",
    )

    /** A downloaded chapter directory holding one HTML page with [text]. */
    private fun chapterDir(name: String, text: String): UniFile {
        val uri = mockk<Uri>()
        val page = mockk<UniFile> {
            every { isFile } returns true
            every { this@mockk.name } returns "page.html"
            every { this@mockk.uri } returns uri
        }
        every { contentResolver.openInputStream(uri) } answers { ByteArrayInputStream(text.toByteArray()) }
        return mockk {
            every { this@mockk.name } returns name
            every { listFiles() } returns arrayOf(page)
        }
    }

    private fun givenDownloads(vararg dirs: UniFile) {
        val mangaDir = mockk<UniFile> {
            every { listFiles() } returns arrayOf(*dirs)
            every { findFile(any()) } answers { dirs.firstOrNull { it.name == firstArg() } }
        }
        coEvery { downloadProvider.findMangaDir(manga.title, source) } returns mangaDir
        coEvery { downloadProvider.findChapterDir(any(), any(), any(), manga.title, source) } answers {
            dirs.firstOrNull { it.name == firstArg() }
        }
    }

    @Test
    fun `downloaded chapters are found in one listing of the download directory`() = runTest {
        givenDownloads(chapterDir("Chapter 1", "<p>one</p>"), chapterDir("Chapter 2", "<p>two</p>"))
        val contentReader = ChapterContentReader(context, downloadProvider)

        val texts = contentReader.openChapterTextReader(manga, source, readsLocally = false).use { reader ->
            listOf(reader.read(chapter("Chapter 1")), reader.read(chapter("Chapter 2")))
        }

        assertEquals(listOf("<p>one</p>", "<p>two</p>"), texts)
        coVerify(exactly = 1) { downloadProvider.findMangaDir(manga.title, source) }
        coVerify(exactly = 0) { downloadProvider.findChapterDir(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `downloaded chapters the listing cannot answer read the same as one at a time`() = runTest {
        givenDownloads(chapterDir("Chapter 1", "<p>one</p>"))
        val contentReader = ChapterContentReader(context, downloadProvider)
        val missing = chapter("Chapter 9")

        val text = contentReader.openChapterTextReader(manga, source, readsLocally = false).use { it.read(missing) }

        assertNull(text)
        assertEquals(contentReader.readDownloadedContent(manga, missing, source), text)
        coVerify { downloadProvider.findChapterDir("Chapter 9", any(), any(), manga.title, source) }
    }

    @Test
    fun `local novels read through one source reader that is closed with the scan`() = runTest {
        val localReader = mockk<LocalNovelSource.ChapterTextReader>(relaxUnitFun = true) {
            coEvery { read(any()) } answers { "text of ${firstArg<String>()}" }
        }
        val localSource = mockk<LocalNovelSource> { every { openChapterTextReader() } returns localReader }

        val texts = ChapterContentReader(context, downloadProvider)
            .openChapterTextReader(manga, localSource, readsLocally = true)
            .use { reader -> listOf(reader.read(chapter("a")), reader.read(chapter("b"))) }

        assertEquals(listOf("text of /a", "text of /b"), texts)
        verify(exactly = 1) { localSource.openChapterTextReader() }
        verify(exactly = 1) { localReader.close() }
    }

    @Test
    fun `other local sources keep reading each chapter from the source`() = runTest {
        coEvery { source.fetchPageText(any()) } answers { "page ${firstArg<Page>().url}" }

        val text = ChapterContentReader(context, downloadProvider)
            .openChapterTextReader(manga, source, readsLocally = true)
            .use { it.read(chapter("a")) }

        assertEquals("page /a", text)
        coVerify(exactly = 1) { source.fetchPageText(any()) }
    }

    @Test
    fun `closing waits for a read that is still running`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var closes = 0
        val reader = ChapterContentReader.ChapterTextReader(
            readChapter = {
                gate.await()
                "text"
            },
            onClose = { closes++ },
        )

        val read = async { reader.read(chapter("a")) }
        yield()
        reader.close()
        assertEquals(0, closes)

        gate.complete(Unit)
        assertEquals("text", read.await())
        assertEquals(1, closes)
        reader.close()
        assertEquals(1, closes)
    }

    @Test
    fun `a failed read still lets the reader close once`() = runTest {
        var closes = 0
        val reader = ChapterContentReader.ChapterTextReader(
            readChapter = { throw IllegalStateException("unreadable") },
            onClose = { closes++ },
        )

        assertThrows<IllegalStateException> { reader.use { it.read(chapter("a")) } }

        assertEquals(1, closes)
    }

    @Test
    fun `a cancelled parallel scan closes the reader after every read has returned`() = runTest {
        var active = 0
        var activeAtClose = -1
        var closes = 0
        val started = CompletableDeferred<Unit>()
        val reader = ChapterContentReader.ChapterTextReader(
            readChapter = {
                active++
                try {
                    started.complete(Unit)
                    CompletableDeferred<String>().await()
                } finally {
                    active--
                }
            },
            onClose = {
                activeAtClose = active
                closes++
            },
        )

        // The same shape as chapter search and word count: parallel reads inside the reader's use block.
        val scan = launch {
            reader.use {
                coroutineScope {
                    (1..4).map { index -> async { reader.read(chapter("c$index")) } }.awaitAll()
                }
            }
        }
        started.await()
        scan.cancelAndJoin()

        assertEquals(1, closes)
        assertEquals(0, activeAtClose)
    }

    @Test
    fun `reads after closing are refused`() = runTest {
        val reader = ChapterContentReader.ChapterTextReader(readChapter = { "text" }, onClose = {})
        reader.close()

        val error = assertThrows<IllegalStateException> { reader.read(chapter("a")) }
        assertTrue(error.message!!.contains("closed"))
    }
}
