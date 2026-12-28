package eu.kanade.tachiyomi.data.comments

import eu.kanade.tachiyomi.source.model.CommentsPage
import eu.kanade.tachiyomi.source.model.SComment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Loads comments from the wpDiscuz WordPress plugin, with the requests its own script makes. */
class WpDiscuzComments private constructor(
    private val ajaxUrl: String,
    private val postId: String,
    private val fetcher: WebPageFetcher,
) {
    private var nonce: String? = null
    private var offset = 0
    private var lastParentId = "0"

    suspend fun loadNext(): CommentsPage {
        val nonce = nonce ?: fetchNonce().also { nonce = it }
        val form = buildMap {
            put("action", "wpdLoadMoreComments")
            put("postId", postId)
            put("sorting", "newest")
            put("offset", offset.toString())
            put("lastParentId", lastParentId)
            put("isFirstLoad", if (offset == 0) "1" else "0")
            put("wpdType", "")
            if (nonce.isNotEmpty()) put("wpdiscuz_nonce", nonce)
        }
        val root = Json.parseToJsonElement(fetcher.fetch(ajaxUrl, form)) as? JsonObject
        // wpDiscuz answers success=false with an error message instead of a comment list;
        // treating that as an empty last page would silently end pagination
        if ((root?.get("success") as? JsonPrimitive)?.booleanOrNull == false) {
            throw IllegalStateException("wpDiscuz refused to load comments")
        }
        val data = root?.get("data") as? JsonObject
            ?: throw IllegalStateException("wpDiscuz returned no comment data")
        val html = data.string("comment_list").orEmpty()
        val nextParentId = data.string("last_parent_id")
        val hasMore = (data.get("is_show_load_more") as? JsonPrimitive)?.booleanOrNull != false

        offset++
        nextParentId?.let { lastParentId = it }
        return CommentsPage(
            comments = parseList(Jsoup.parseBodyFragment(html, ajaxUrl).body()),
            hasNextPage = hasMore && nextParentId != null,
        )
    }

    /** Every visitor gets a nonce this way. Older plugin versions don't use one. */
    private suspend fun fetchNonce(): String {
        val response = fetcher.fetch(ajaxUrl, mapOf("action" to "wpdGetNonce", "postId" to postId))
        val data = runCatching { (Json.parseToJsonElement(response) as JsonObject)["data"] as? JsonObject }.getOrNull()
        return data.string("wpdiscuz_nonce").orEmpty()
    }

    private fun parseList(parent: Element): List<SComment> =
        parent.children().filter { it.hasClass("wpd-comment") }.mapNotNull(::parseComment)

    private fun parseComment(item: Element): SComment? {
        val own = item.children().firstOrNull { it.hasClass("wpd-comment-wrap") } ?: return null
        return SComment(
            // wpd-comm-<id>_<parent>
            id = item.id().removePrefix("wpd-comm-").substringBefore('_'),
            author = own.selectFirst(".wpd-comment-author")?.text().orEmpty(),
            content = own.selectFirst(".wpd-comment-text")?.html().orEmpty(),
            avatarUrl = own.selectFirst(".wpd-avatar img")?.absUrl("src")?.takeIf { it.startsWith("http") },
            dateText = own.selectFirst(".wpd-comment-date")?.text()?.ifEmpty { null },
            likes = own.selectFirst(".wpd-vote-result")?.text()?.toIntOrNull(),
            replies = parseList(item),
        )
    }

    private fun JsonObject?.string(key: String) = (this?.get(key) as? JsonPrimitive)?.contentOrNull

    companion object {
        private val POST_ID = Regex(""""wc_post_id"\s*:\s*"?(\d+)""")
        private val AJAX_URL = Regex(""""customAjaxUrl"\s*:\s*"([^"]+)"""")

        /** Null when the page doesn't use wpDiscuz. */
        fun from(document: Document, fetcher: WebPageFetcher): WpDiscuzComments? {
            val script = document.select("script").map { it.data() }.find { "wpdiscuzAjaxObj" in it } ?: return null
            val postId = POST_ID.find(script)?.groupValues?.get(1) ?: return null
            val pageUrl = document.location().toHttpUrlOrNull() ?: return null
            val ajaxUrl = AJAX_URL.find(script)?.groupValues?.get(1)?.replace("\\/", "/")
                ?.toHttpUrlOrNull()
                ?.takeIf { it.host == pageUrl.host && !(pageUrl.isHttps && !it.isHttps) }
                ?: pageUrl.resolve("/wp-admin/admin-ajax.php")!!
            return WpDiscuzComments(ajaxUrl.toString(), postId, fetcher)
        }
    }
}
