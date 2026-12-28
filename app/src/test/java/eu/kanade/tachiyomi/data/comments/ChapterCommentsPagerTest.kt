package eu.kanade.tachiyomi.data.comments

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.CommentsPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SComment
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

class ChapterCommentsPagerTest {

    private val source = mockk<Source>()
    private val chapter = mockk<SChapter>()
    private val fetched = mutableListOf<String>()
    private val site = mutableMapOf<String, String>()

    private val forms = mutableListOf<Map<String, String>>()

    private fun pager(url: String? = BASE) = ChapterCommentsPager(source, chapter, url) { address, form ->
        fetched += address
        form?.let { forms += it }
        site[form?.get("action")?.let { "$it ${form["offset"].orEmpty()}".trim() } ?: address]
            ?: throw IOException("offline")
    }

    private fun page(id: Int, vararg links: String) =
        """<ol class="comment-list"><li id="comment-$id" class="comment"><b class="fn">A</b>
           <a href="${BASE}comment-page-$id/#comment-$id">date</a>
           <div class="comment-content">text $id</div></li></ol>""" +
            links.joinToString("") { """<a href="$it#comments">page</a>""" }

    @Test
    fun `uses the source when it provides comments`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } returns
            CommentsPage(listOf(SComment("1", "A", "one")), true, canPost = true, loginUrl = "https://x")
        coEvery { source.getChapterComments(chapter, 2) } returns
            CommentsPage(listOf(SComment("1", "A", "one"), SComment("2", "B", "two")), false)
        val pager = pager()

        val first = pager.loadNext()
        assertTrue(first.canPost)
        assertEquals("https://x", first.loginUrl)
        assertEquals(listOf("2"), pager.loadNext().comments.map { it.id })
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `reads the web page for unsupported sources and old extensions`() = runTest {
        site[BASE] = page(1)
        for (error in listOf(UnsupportedOperationException(), AbstractMethodError())) {
            coEvery { source.getChapterComments(chapter, 1) } throws error
            val result = pager().loadNext()
            assertEquals(listOf("1"), result.comments.map { it.id })
            assertFalse(result.hasNextPage)
        }
    }

    @Test
    fun `fetches each comment page once`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws UnsupportedOperationException()
        site[BASE] = page(2, "${BASE}comment-page-1/")
        site["${BASE}comment-page-1/"] = page(1, "${BASE}comment-page-2/")
        val pager = pager()

        assertTrue(pager.loadNext().hasNextPage)
        val last = pager.loadNext()
        assertEquals(listOf("1"), last.comments.map { it.id })
        assertFalse(last.hasNextPage)
        assertEquals(listOf(BASE, "${BASE}comment-page-1/"), fetched)
    }

    @Test
    fun `a failed load can be repeated`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws UnsupportedOperationException()
        val pager = pager()
        assertThrows<IOException> { pager.loadNext() }
        site[BASE] = page(1)
        assertEquals(1, pager.loadNext().comments.size)
    }

    @Test
    fun `source errors are not hidden by the web page`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws IOException("HTTP 500")
        assertThrows<IOException> { pager().loadNext() }
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `reports sites without comments support`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws UnsupportedOperationException()
        site[BASE] = "<p>chapter</p>"
        assertThrows<CommentsUnsupportedException> { pager().loadNext() }
        assertThrows<CommentsUnsupportedException> { pager(url = null).loadNext() }
    }

    @Test
    fun `removes scripts and resolves links`() = runTest {
        val reply = SComment("2", "B", "<img src=x onerror=alert(1)>hi")
        coEvery { source.getChapterComments(chapter, 1) } returns CommentsPage(
            listOf(
                SComment("1", "A", """<script>x()</script><a href="/b" onclick="y()">b</a>""", replies = listOf(reply)),
            ),
            false,
        )
        val comment = pager().loadNext().comments.single()
        assertFalse("script" in comment.content || "onclick" in comment.content)
        assertTrue("https://example.org/b" in comment.content)
        assertEquals("hi", comment.replies.single().content)
    }

    @Test
    fun `stops when the source repeats a page`() = runTest {
        coEvery { source.getChapterComments(chapter, any()) } returns
            CommentsPage(listOf(SComment("1", "A", "one")), true)
        val pager = pager()
        assertTrue(pager.loadNext().hasNextPage)
        assertFalse(pager.loadNext().hasNextPage)
    }

    @Test
    fun `repeated page with duplicate ids ends pagination`() = runTest {
        val json = """{"hasNextPage":true,"comments":[{"id":"x","content":"a"},{"id":"x","content":"b"}]}"""
        coEvery { source.getChapterComments(chapter, any()) } answers {
            eu.kanade.tachiyomi.jsplugin.source.JsCommentsParser.parse(
                kotlinx.serialization.json.Json.parseToJsonElement(json),
                secondArg<Int>(),
            )
        }
        val pager = pager()
        assertEquals(2, pager.loadNext().comments.size)
        val repeated = pager.loadNext()
        assertTrue(repeated.comments.isEmpty())
        assertFalse(repeated.hasNextPage)
    }

    @Test
    fun `post drops invented parent ids but keeps supplied ones`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } returns CommentsPage(
            listOf(
                SComment("generated:real", "A", "one"),
                SComment("generated:p1-1", "B", "two", canReply = false),
            ),
            false,
            canPost = true,
        )
        coEvery { source.postChapterComment(chapter, any(), any()) } returns Unit
        val pager = pager()
        pager.loadNext()
        pager.post("reply", "generated:real")
        pager.post("reply", "generated:p1-1")
        coVerify { source.postChapterComment(chapter, "reply", "generated:real") }
        coVerify { source.postChapterComment(chapter, "reply", null) }
    }

    @Test
    fun `loads wpDiscuz comments page by page`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws UnsupportedOperationException()
        site[BASE] = """<div id="comments"></div><script>var wpdiscuzAjaxObj = {"wc_post_id":"42",
            "customAjaxUrl":"https:\/\/example.org\/ajax.php"};</script>"""
        site["wpdGetNonce"] = """{"success":true,"data":{"wpdiscuz_nonce":"abc"}}"""
        fun wpd(id: Int, replies: String = "") =
            """<div id='wpd-comm-${id}_0' class='comment wpd-comment'><div class='wpd-comment-wrap'>
               <div class='wpd-avatar'><img src='https://g.org/$id.png'></div>
               <div class='wpd-comment-author'> Ana </div><div class='wpd-comment-date'>1 day ago</div>
               <div class='wpd-comment-text'><p>text $id</p></div><div class='wpd-vote-result'>2</div>
               </div><div id='anchor'></div>$replies</div>"""
        fun response(html: String, more: String) =
            """{"success":true,"data":{"comment_list":${JsonPrimitive(html)}$more}}"""
        site["wpdLoadMoreComments 0"] = response(wpd(1, wpd(2)), ""","is_show_load_more":true,"last_parent_id":1""")
        site["wpdLoadMoreComments 1"] = response(wpd(3), ""","is_show_load_more":false,"last_parent_id":3""")
        val pager = pager()

        val first = pager.loadNext()
        val comment = first.comments.single()
        assertEquals("1", comment.id)
        assertEquals("Ana", comment.author)
        assertEquals("<p>text 1</p>", comment.content)
        assertEquals("https://g.org/1.png", comment.avatarUrl)
        assertEquals("1 day ago", comment.dateText)
        assertEquals(2, comment.likes)
        assertEquals(listOf("2"), comment.replies.map { it.id })
        assertTrue(first.hasNextPage)

        val second = pager.loadNext()
        assertEquals(listOf("3"), second.comments.map { it.id })
        assertFalse(second.hasNextPage)
        assertEquals(listOf(BASE) + List(3) { "https://example.org/ajax.php" }, fetched)
        assertEquals("1", forms.last()["lastParentId"])
        assertEquals("abc", forms.last()["wpdiscuz_nonce"])
        assertTrue(forms.all { it["postId"] == "42" })
    }

    @Test
    fun `loads Disqus comments`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws UnsupportedOperationException()
        site[BASE] = """<div id="disqus_thread"></div><script>
            var disqus_config = function () { this.page.identifier = 'ch 1'; };
            s.src = 'https://my-site.disqus.com/embed.js';</script>"""
        val query = "base=default&f=my-site&t_i=ch%201&t_u=https%3A%2F%2Fexample.org%2Fchapter-1%2F"
        site["https://disqus.com/embed/comments/?$query"] =
            """<script type="text/json" id="disqus-threadData">{"response":{"posts":[
               {"id":"1","parent":null,"message":"<p>hi</p>","createdAt":"2024-01-02T10:00:00","likes":4,
                "author":{"name":"Ana","avatar":{"permalink":"https://disqus.com/a.jpg"}}},
               {"id":"2","parent":1,"message":"yo","createdAt":"2024-01-02T11:00:00","author":{"name":"Leo"}},
               {"id":"3","parent":null,"message":"x","isDeleted":true}]}}</script>"""

        val page = pager().loadNext()
        val comment = page.comments.single()
        assertEquals("Ana", comment.author)
        assertEquals("<p>hi</p>", comment.content)
        assertEquals(1704189600000L, comment.date)
        assertEquals(4, comment.likes)
        assertEquals("https://disqus.com/a.jpg", comment.avatarUrl)
        assertEquals("Leo", comment.replies.single().author)
        assertFalse(page.hasNextPage)
    }

    @Test
    fun `keeps plain text that looks like an unknown tag`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } returns
            CommentsPage(listOf(SComment("1", "A", "a <T> b")), false)
        assertEquals("a &lt;T&gt; b", pager().loadNext().comments.single().content)
    }

    @Test
    fun `disallowed html is removed, not displayed`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } returns CommentsPage(
            listOf(SComment("1", "A", "<div>hi</div><img src=x><script>alert(1)</script>")),
            false,
        )
        val content = pager().loadNext().comments.single().content
        assertFalse("img" in content || "script" in content || "div" in content)
        assertTrue("hi" in content)
    }

    @Test
    fun `a later page without a comment section can be retried`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws UnsupportedOperationException()
        site[BASE] = page(2, "${BASE}comment-page-1/")
        site["${BASE}comment-page-1/"] = "<p>oops</p>"
        val pager = pager()
        assertTrue(pager.loadNext().hasNextPage)
        assertThrows<IllegalStateException> { pager.loadNext() }
        site["${BASE}comment-page-1/"] = page(1)
        assertEquals(listOf("1"), pager.loadNext().comments.map { it.id })
    }

    @Test
    fun `wpDiscuz failure is not an empty page`() = runTest {
        coEvery { source.getChapterComments(chapter, 1) } throws UnsupportedOperationException()
        site[BASE] = """<div id="comments"></div><script>var wpdiscuzAjaxObj = {"wc_post_id":"42",
            "customAjaxUrl":"https:\/\/example.org\/ajax.php"};</script>"""
        site["wpdGetNonce"] = """{"success":true,"data":{"wpdiscuz_nonce":"abc"}}"""
        site["wpdLoadMoreComments 0"] = """{"success":false,"data":"error"}"""
        assertThrows<IllegalStateException> { pager().loadNext() }
    }

    private companion object {
        const val BASE = "https://example.org/chapter-1/"
    }
}
