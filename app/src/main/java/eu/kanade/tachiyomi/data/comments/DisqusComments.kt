package eu.kanade.tachiyomi.data.comments

import eu.kanade.tachiyomi.source.model.SComment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** Reads the first page of a Disqus thread from the frame websites embed. */
object DisqusComments {

    private val SHORTNAME = listOf(
        Regex("""//([\w-]+)\.disqus\.com/embed\.js"""),
        Regex("""disqus_shortname\s*=\s*["']([\w-]+)["']"""),
        Regex(""""disqusShortname"\s*:\s*"([\w-]+)""""),
    )
    private val IDENTIFIER = listOf(
        Regex("""(?:page\.identifier|disqus_identifier)\s*=\s*["']([^"']+)["']"""),
        Regex(""""disqusIdentifier"\s*:\s*"([^"]+)""""),
    )
    private val THREAD_URL = listOf(
        Regex("""(?:page\.url|disqus_url)\s*=\s*["'](http[^"']+)["']"""),
        Regex(""""disqusUrl"\s*:\s*"(http[^"]+)""""),
    )

    /** Address of the thread's frame, null when the page doesn't use Disqus. */
    fun embedUrl(document: Document): String? {
        val scripts = document.select("script").joinToString("\n") { "${it.attr("src")}\n${it.data()}" }
        fun find(patterns: List<Regex>) =
            patterns.firstNotNullOfOrNull { it.find(scripts) }?.groupValues?.get(1)?.replace("\\/", "/")

        val shortname = find(SHORTNAME) ?: return null
        return "https://disqus.com/embed/comments/".toHttpUrl().newBuilder()
            .addQueryParameter("base", "default")
            .addQueryParameter("f", shortname)
            .apply { find(IDENTIFIER)?.let { addQueryParameter("t_i", it) } }
            .addQueryParameter("t_u", find(THREAD_URL) ?: document.location())
            .build()
            .toString()
    }

    /** Null when Disqus didn't return a thread. */
    fun parse(html: String): List<SComment>? {
        val data = Jsoup.parse(html).getElementById("disqus-threadData")?.data() ?: return null
        val response = (Json.parseToJsonElement(data) as? JsonObject)?.get("response") as? JsonObject
        val posts = (response?.get("posts") as? JsonArray ?: return null).filterIsInstance<JsonObject>()
        val ids = posts.mapTo(mutableSetOf()) { it.string("id") }
        val byParent = posts.groupBy { post -> post.string("parent").takeIf { it in ids } }
        return parseLevel(null, byParent)
    }

    private fun parseLevel(parent: String?, byParent: Map<String?, List<JsonObject>>): List<SComment> =
        byParent[parent].orEmpty().mapNotNull { post ->
            val id = post.string("id") ?: return@mapNotNull null
            val replies = parseLevel(id, byParent)
            val isDeleted = (post["isDeleted"] as? JsonPrimitive)?.booleanOrNull == true
            if (isDeleted && replies.isEmpty()) return@mapNotNull null
            val author = post["author"] as? JsonObject
            SComment(
                id = id,
                author = author?.string("name").orEmpty(),
                content = if (isDeleted) "" else post.string("message").orEmpty(),
                avatarUrl = (author?.get("avatar") as? JsonObject)?.string("permalink"),
                date = post.string("createdAt")?.let(::parseIsoDate) ?: 0L,
                likes = (post["likes"] as? JsonPrimitive)?.intOrNull,
                replies = replies,
            )
        }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}
