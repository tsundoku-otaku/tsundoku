package eu.kanade.tachiyomi.jsplugin.source

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsCommentsParserTest {

    private fun parse(json: String) = JsCommentsParser.parse(Json.parseToJsonElement(json), 1)

    @Test
    fun `reads every field`() {
        val page = parse(
            """{"hasNextPage":true,"canPost":true,"loginUrl":"https://x/login","comments":[{"id":5,"author":"Ana",
               "content":"hi","avatarUrl":"https://x/a.png","date":"2024-01-02T10:00:00Z","likes":3,
               "isSpoiler":true,"replies":[{"id":"6","author":"Leo","content":"yo"}]}]}""",
        )
        assertTrue(page.hasNextPage && page.canPost)
        assertEquals("https://x/login", page.loginUrl)
        val comment = page.comments.single()
        assertEquals("5", comment.id)
        assertEquals("Ana", comment.author)
        assertEquals("https://x/a.png", comment.avatarUrl)
        assertEquals(1704189600000L, comment.date)
        assertEquals(3, comment.likes)
        assertTrue(comment.isSpoiler)
        assertEquals("6", comment.replies.single().id)
    }

    @Test
    fun `tolerates missing fields`() {
        val page = parse("""[{"content":"a","date":"yesterday"},{"author":"no text"},{"content":"b","date":null}]""")
        assertFalse(page.hasNextPage || page.canPost)
        assertEquals(listOf("a", "b"), page.comments.map { it.content })
        assertEquals(2, page.comments.map { it.id }.toSet().size)
        assertEquals("yesterday", page.comments.first().dateText)
        assertEquals(0L, page.comments.first().date)
    }

    @Test
    fun `accepts timestamps in seconds and milliseconds`() {
        val page = parse("""[{"content":"a","date":1704189600},{"content":"b","date":1704189600000}]""")
        assertEquals(listOf(1704189600000L, 1704189600000L), page.comments.map { it.date })
    }

    @Test
    fun `nothing returned means no comments`() {
        assertTrue(parse("null").comments.isEmpty())
    }

    @Test
    fun `generated ids are marked and never collide with provided ones`() {
        val page = parse(
            """[{"id":"generated:p1-1","content":"a"},{"content":"b"},{"id":"x","content":"c"},
               {"id":"x","content":"d","replies":[{"content":"e"}]}]""",
        )
        val ids = page.comments.map { it.id } + page.comments.last().replies.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(page.comments[1].id.startsWith(JsCommentsParser.GENERATED_ID_PREFIX))
        // A supplied id that merely looks generated is still a real reply target;
        // invented and collision ids are not
        assertTrue(page.comments[0].canReply)
        assertFalse(page.comments[1].canReply)
        assertTrue(page.comments[2].canReply)
        assertFalse(page.comments[3].canReply)
    }

    @Test
    fun `collision ids are stable across pages`() {
        val json = """{"hasNextPage":true,"comments":[{"id":"x","content":"a"},{"id":"x","content":"b"}]}"""
        val first = JsCommentsParser.parse(Json.parseToJsonElement(json), 1)
        val second = JsCommentsParser.parse(Json.parseToJsonElement(json), 2)
        assertEquals(first.comments.map { it.id }, second.comments.map { it.id })
    }

    @Test
    fun `empty parent keeps its replies`() {
        val page = parse("""[{"id":"1","content":"","replies":[{"id":"2","content":"hi"}]},{"id":"3"}]""")
        val parent = page.comments.single()
        assertEquals("1", parent.id)
        assertEquals(listOf("2"), parent.replies.map { it.id })
    }

    @Test
    fun `discarded empty entry releases its id`() {
        val page = parse("""[{"id":"1"},{"id":"1","content":"hi"}]""")
        assertEquals("1", page.comments.single().id)
    }
}
