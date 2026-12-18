package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class NovelPageLoaderTest {

    private class FakeLoader(private val requeueOnRetry: Boolean = false) : PageLoader() {
        val loads = AtomicInteger()
        override var isLocal = true
        override suspend fun getPages(): List<ReaderPage> = emptyList()
        override suspend fun loadPage(page: ReaderPage) {
            loads.incrementAndGet()
            page.text = "text"
            page.status = Page.State.Ready
        }
        override fun retryPage(page: ReaderPage) {
            if (requeueOnRetry) page.status = Page.State.Queue
        }
    }

    @Test
    fun `restarts a load another caller cancelled back to the queue`() = runBlocking {
        val loader = FakeLoader()
        val page = ReaderPage(0, "/c")
        page.status = Page.State.LoadPage

        val result = async { NovelPageLoader.awaitPageText("test", page, loader, 5_000, this@runBlocking) }
        delay(50)
        assertEquals(0, loader.loads.get())
        page.status = Page.State.Queue

        assertTrue(result.await())
        assertEquals(1, loader.loads.get())
    }

    @Test
    fun `leaves a page the loader re-queued on retry to the loader`() = runBlocking {
        val loader = FakeLoader(requeueOnRetry = true)
        val page = ReaderPage(0, "/c")
        page.status = Page.State.Error(Exception())

        val result = async { NovelPageLoader.awaitPageText("test", page, loader, 5_000, this@runBlocking) }
        delay(50)
        assertEquals(0, loader.loads.get())
        page.text = "text"
        page.status = Page.State.Ready

        assertTrue(result.await())
        assertEquals(0, loader.loads.get())
    }

    @Test
    fun `reloads an errored page when the loader has no retry`() = runBlocking {
        val loader = FakeLoader()
        val page = ReaderPage(0, "/c")
        page.status = Page.State.Error(Exception())

        assertTrue(NovelPageLoader.awaitPageText("test", page, loader, 5_000, this))
        assertEquals(1, loader.loads.get())
    }

    @Test
    fun `a load stuck past the timeout fails so the next call can retry it`() = runBlocking {
        val loader = FakeLoader()
        val page = ReaderPage(0, "/c")
        page.status = Page.State.LoadPage

        val timedOut = runCatching { NovelPageLoader.awaitPageText("test", page, loader, 50, this@runBlocking) }
        assertTrue(timedOut.exceptionOrNull() is kotlinx.coroutines.TimeoutCancellationException)
        assertTrue(page.status is Page.State.Error)

        assertTrue(NovelPageLoader.awaitPageText("test", page, loader, 5_000, this@runBlocking))
        assertEquals(1, loader.loads.get())
    }

    @Test
    fun `gives up on a loader that returns without starting the page`() = runBlocking {
        val loader = object : PageLoader() {
            override var isLocal = false
            override suspend fun getPages(): List<ReaderPage> = emptyList()

            // Outlasts the first look at the status, so only the load ending can settle the page
            override suspend fun loadPage(page: ReaderPage) = delay(100)
        }
        val page = ReaderPage(0, "/c")

        assertFalse(NovelPageLoader.awaitPageText("test", page, loader, 10_000, this@runBlocking))
    }

    @Test
    fun `does not restart a page the loader starts after returning`() = runBlocking {
        val loads = AtomicInteger()
        val loader = object : PageLoader() {
            override var isLocal = false
            override suspend fun getPages(): List<ReaderPage> = emptyList()
            override suspend fun loadPage(page: ReaderPage) {
                loads.incrementAndGet()
                this@runBlocking.launch {
                    delay(50)
                    page.status = Page.State.LoadPage
                    delay(500)
                    page.text = "text"
                    page.status = Page.State.Ready
                }
            }
        }
        val page = ReaderPage(0, "/c")

        assertTrue(NovelPageLoader.awaitPageText("test", page, loader, 10_000, this@runBlocking))
        assertEquals(1, loads.get())
    }
}
