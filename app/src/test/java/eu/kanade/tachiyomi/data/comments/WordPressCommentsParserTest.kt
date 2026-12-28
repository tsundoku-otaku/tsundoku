package eu.kanade.tachiyomi.data.comments

import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WordPressCommentsParserTest {

    private fun parse(html: String) =
        WordPressCommentsParser.parse(Jsoup.parse(html, "https://example.org/novel/chapter-1/"))

    @Test
    fun `reads html5 comments with nested replies`() {
        val comments = parse(HTML5)!!.comments

        assertEquals(listOf("12", "15"), comments.map { it.id })
        val first = comments.first()
        assertEquals("Ana", first.author)
        assertEquals("<p>Great <em>chapter</em></p>", first.content)
        assertEquals("https://example.org/a.png", first.avatarUrl)
        assertEquals(1704189600000L, first.date)
        assertEquals("2 January 2024", first.dateText)
        assertEquals(listOf("13"), first.replies.map { it.id })
        assertEquals("Leo", first.replies.single().author)
        assertFalse("Agreed" in first.content)
    }

    @Test
    fun `reads old xhtml comments without the author and date in the text`() {
        val comment = parse(
            """
            <ol class="commentlist"><li class="comment even" id="comment-7">
              <div id="div-comment-7" class="comment-body">
                <div class="comment-author vcard"><cite class="fn">Rafa</cite> <span class="says">says:</span></div>
                <div class="comment-meta commentmetadata"><a href="#comment-7">January 1, 2024 at 3:00 pm</a></div>
                <p>Nice</p>
                <div class="reply"><a class="comment-reply-link" href="?replytocom=7">Reply</a></div>
              </div>
            </li></ol>
            """,
        )!!.comments.single()

        assertEquals("7", comment.id)
        assertEquals("Rafa", comment.author)
        assertEquals("<p>Nice</p>", comment.content)
        assertEquals(0L, comment.date)
        assertEquals("January 1, 2024 at 3:00 pm", comment.dateText)
    }

    @Test
    fun `skips pingbacks`() {
        val html = """<ol class="comment-list"><li class="pingback" id="comment-1">Pingback: x</li></ol>"""
        assertEquals(0, parse(html)!!.comments.size)
    }

    @Test
    fun `an empty comment section has no comments`() {
        val result = parse("""<div id="comments"><p>No comments yet</p></div>""")
        assertNotNull(result)
        assertEquals(0, result!!.comments.size)
    }

    @Test
    fun `a page without a comment section is not supported`() {
        assertNull(parse("<article><ol><li>Not a comment</li></ol></article>"))
    }

    @Test
    fun `a Disqus page is not supported`() {
        assertNull(parse("""<div id="comments"><div id="disqus_thread"></div></div>"""))
    }

    @Test
    fun `finds other comment pages but not permalinks or reply links`() {
        val result = parse(HTML5)!!
        assertEquals(listOf("https://example.org/novel/chapter-1/comment-page-1/"), result.pageUrls)
        assertEquals(setOf("https://example.org/novel/chapter-1/comment-page-2/"), result.selfUrls)
    }

    @Test
    fun `ignores comment page links written by commenters or leading to another site`() {
        val result = parse(
            """
            <ol class="comment-list"><li class="comment" id="comment-1"><div class="comment-content">
              <a href="https://evil.example/comment-page-9/">x</a><a href="/novel/chapter-1/comment-page-8/">y</a>
            </div></li></ol>
            <a href="https://evil.example/comment-page-7/">z</a>
            """,
        )!!
        assertEquals(emptyList<String>(), result.pageUrls)
    }

    @Test
    fun `ignores downgraded and author comment page links`() {
        val result = parse(
            """
            <ol class="comment-list"><li class="comment" id="comment-1">
              <div class="comment-author"><a href="/novel/chapter-1/comment-page-9/">Ana</a></div>
              <div class="comment-content"><p>hi</p></div>
            </li></ol>
            <nav><a href="http://example.org/novel/chapter-1/comment-page-1/">Older</a></nav>
            """,
        )!!
        assertEquals(emptyList<String>(), result.pageUrls)
    }

    private companion object {
        const val HTML5 = """
            <div id="comments"><ol class="comment-list">
              <li id="comment-12" class="comment depth-1 parent">
                <article id="div-comment-12" class="comment-body">
                  <footer class="comment-meta">
                    <div class="comment-author vcard"><img class="avatar" src="/a.png"><b class="fn">Ana</b></div>
                    <div class="comment-metadata">
                      <a href="/novel/chapter-1/comment-page-2/#comment-12">
                        <time datetime="2024-01-02T10:00:00+00:00">2 January 2024</time></a></div>
                  </footer>
                  <div class="comment-content"><p>Great <em>chapter</em></p></div>
                  <a href="/novel/chapter-1/comment-page-2/?replytocom=12#respond">Reply</a>
                </article>
                <ol class="children"><li id="comment-13" class="comment depth-2">
                  <article class="comment-body"><b class="fn">Leo</b>
                    <div class="comment-content"><p>Agreed</p></div></article>
                </li></ol>
              </li>
              <li id="comment-15" class="comment depth-1"><article class="comment-body">
                <b class="fn">Bia</b><div class="comment-content"><p>Hm</p></div></article></li>
            </ol>
            <nav><a href="/novel/chapter-1/comment-page-1/#comments">Older</a></nav></div>
        """
    }
}
