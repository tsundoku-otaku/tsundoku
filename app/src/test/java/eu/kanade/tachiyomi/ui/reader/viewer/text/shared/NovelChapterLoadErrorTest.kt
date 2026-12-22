package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class NovelChapterLoadErrorTest {

    private fun chapterWithPage(status: Page.State): Pair<ReaderChapter, ReaderPage> {
        val chapter = ReaderChapter(Chapter.create().copy(id = 1L, name = "Chapter 1"))
        val page = ReaderPage(0, "/c")
        page.status = status
        chapter.state = ReaderChapter.State.Loaded(listOf(page))
        return chapter to page
    }

    @Test
    fun `a failed page list is the chapter's error`() {
        val error = Exception("page list")
        val chapter = ReaderChapter(Chapter.create())
        chapter.state = ReaderChapter.State.Error(error)

        assertSame(error, NovelChapterLoadError.of(chapter))
        assertTrue(NovelChapterLoadError.isHandled(chapter, shown = error, loadingPage = null))
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = null, loadingPage = null))
    }

    @Test
    fun `a failed text page is handled once its error is shown`() {
        val error = Exception("404")
        val (chapter, _) = chapterWithPage(Page.State.Error(error))

        assertSame(error, NovelChapterLoadError.of(chapter))
        assertTrue(NovelChapterLoadError.isHandled(chapter, shown = error, loadingPage = null))
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = null, loadingPage = null))
    }

    @Test
    fun `a failed text page is handled while its own load is still to show the error`() {
        val (chapter, page) = chapterWithPage(Page.State.Error(Exception("404")))

        assertTrue(NovelChapterLoadError.isHandled(chapter, shown = null, loadingPage = page))
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = null, loadingPage = ReaderPage(0, "/c")))
    }

    @Test
    fun `the error shown is stale once the page loads again`() {
        val error = Exception("404")
        val (chapter, page) = chapterWithPage(Page.State.Error(error))

        page.status = Page.State.Queue
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = error, loadingPage = page))

        page.status = Page.State.Error(Exception("404"))
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = error, loadingPage = null))
    }

    @Test
    fun `a reload's new pages make the error shown stale`() {
        val error = Exception("404")
        val (chapter, oldPage) = chapterWithPage(Page.State.Error(error))

        val newPage = ReaderPage(0, "/c")
        newPage.status = Page.State.Error(Exception("404"))
        chapter.state = ReaderChapter.State.Loaded(listOf(newPage))

        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = error, loadingPage = oldPage))
    }

    @Test
    fun `a fetch still running after its timeout error is handled while watched`() {
        val timeout = Exception("timeout")
        val (chapter, page) = chapterWithPage(Page.State.LoadPage)

        assertTrue(NovelChapterLoadError.isHandled(chapter, shown = timeout, loadingPage = page))
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = timeout, loadingPage = null))
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = null, loadingPage = page))

        page.status = Page.State.Error(Exception("404"))
        assertTrue(NovelChapterLoadError.isHandled(chapter, shown = timeout, loadingPage = page))
    }

    @Test
    fun `a loaded chapter has nothing handled`() {
        val (chapter, page) = chapterWithPage(Page.State.Ready)
        page.text = "text"

        assertNull(NovelChapterLoadError.of(chapter))
        assertFalse(NovelChapterLoadError.isHandled(chapter, shown = Exception(), loadingPage = page))
    }
}
