package eu.kanade.tachiyomi.ui.reader.comments

import eu.kanade.tachiyomi.data.comments.ChapterCommentsPager
import eu.kanade.tachiyomi.source.model.CommentsPage
import eu.kanade.tachiyomi.source.model.SComment
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.IOException

class ReaderCommentsTest {

    private fun page(vararg ids: String, next: Boolean = false) =
        CommentsPage(ids.map { SComment(it, "A", it) }, next)

    private fun ReaderComments.ids() = state.value.comments.map { it.id }

    @Test
    fun `loads pages in order and keeps them when reopened`() = runTest {
        val pager = mockk<ChapterCommentsPager>()
        coEvery { pager.loadNext() } returnsMany listOf(page("1", next = true), page("2"))
        val comments = ReaderComments(this) { pager }
        comments.open(1)
        runCurrent()
        comments.loadMore()
        runCurrent()
        comments.loadMore()
        comments.open(1)
        runCurrent()
        assertEquals(listOf("1", "2"), comments.ids())
        coVerify(exactly = 2) { pager.loadNext() }
    }

    @Test
    fun `keeps posting state while loading later pages`() = runTest {
        val pager = mockk<ChapterCommentsPager>()
        coEvery { pager.loadNext() } returnsMany listOf(
            CommentsPage(listOf(SComment("1", "A", "one")), true, canPost = true, loginUrl = "https://login"),
            page("2"),
        )
        val comments = ReaderComments(this) { pager }

        comments.open(1)
        runCurrent()
        assertEquals(true, comments.state.value.canPost)
        assertEquals("https://login", comments.state.value.loginUrl)

        comments.loadMore()
        runCurrent()

        assertEquals(true, comments.state.value.canPost)
        assertEquals("https://login", comments.state.value.loginUrl)
    }

    @Test
    fun `a slow chapter does not overwrite the one opened after it`() = runTest {
        val slowResult = CompletableDeferred<CommentsPage>()
        val slow = mockk<ChapterCommentsPager> { coEvery { loadNext() } coAnswers { slowResult.await() } }
        val fast = mockk<ChapterCommentsPager> { coEvery { loadNext() } returns page("2") }
        val comments = ReaderComments(this) { if (it == 1L) slow else fast }
        comments.open(1)
        runCurrent()
        comments.open(2)
        runCurrent()
        slowResult.complete(page("1"))
        runCurrent()
        assertEquals(listOf("2"), comments.ids())
        comments.open(1)
        assertEquals(listOf("1"), comments.ids())
    }

    @Test
    fun `an error can be retried`() = runTest {
        val pager = mockk<ChapterCommentsPager>()
        coEvery { pager.loadNext() } throws IOException() andThen page("1")
        val comments = ReaderComments(this) { pager }
        comments.open(1)
        runCurrent()
        assertNotNull(comments.state.value.error)
        assertFalse(comments.state.value.isLoading)
        comments.loadMore()
        runCurrent()
        assertNull(comments.state.value.error)
        assertEquals(listOf("1"), comments.ids())
    }

    @Test
    fun `retrying a failed refresh replaces the list`() = runTest {
        val first = mockk<ChapterCommentsPager> { coEvery { loadNext() } returns page("1", next = true) }
        val second = mockk<ChapterCommentsPager>()
        coEvery { second.loadNext() } throws IOException() andThen page("1", "2")
        val pagers = ArrayDeque(listOf(first, second))
        val comments = ReaderComments(this) { pagers.removeFirst() }
        comments.open(1)
        runCurrent()
        comments.refresh()
        runCurrent()
        assertEquals(listOf("1"), comments.ids())
        comments.loadMore()
        runCurrent()
        assertEquals(listOf("1", "2"), comments.ids())
    }

    @Test
    fun `posting reloads the comments`() = runTest {
        val first = mockk<ChapterCommentsPager>(relaxUnitFun = true) { coEvery { loadNext() } returns page("1") }
        val second = mockk<ChapterCommentsPager> { coEvery { loadNext() } returns page("1", "2") }
        val pagers = ArrayDeque(listOf(first, second))
        val comments = ReaderComments(this) { pagers.removeFirst() }
        comments.open(1)
        runCurrent()
        comments.post(" hi ", "1")
        runCurrent()
        coVerify { first.post("hi", "1") }
        assertEquals(1, comments.state.value.postedCount)
        assertEquals(listOf("1", "2"), comments.ids())
    }

    @Test
    fun `a failed post reports the error and does not count as sent`() = runTest {
        val pager = mockk<ChapterCommentsPager> {
            coEvery { loadNext() } returns page("1")
            coEvery { post(any(), any()) } throws IOException()
        }
        val comments = ReaderComments(this) { pager }
        comments.open(1)
        runCurrent()
        comments.post("hi", null)
        runCurrent()
        assertNotNull(comments.state.value.postError)
        assertEquals(0, comments.state.value.postedCount)
        assertFalse(comments.state.value.isPosting)
    }
}
