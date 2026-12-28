package eu.kanade.tachiyomi.data.comments

import eu.kanade.tachiyomi.source.model.SComment
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Reads the comment list WordPress themes render into a post's page. */
object WordPressCommentsParser {

    class Result(
        val comments: List<SComment>,
        /** Other comment pages this page links to. */
        val pageUrls: List<String>,
        /** Addresses of this same page, taken from its comments' permalinks. */
        val selfUrls: Set<String>,
    )

    private const val LISTS = ".comment-list, .commentlist, #comments ol"
    private const val SECTION = "#comments, #respond, .comments-area"
    private const val NOT_CONTENT =
        ".comment-author, .comment-meta, .commentmetadata, .comment-metadata, .reply, " +
            ".comment-reply-link, .comment-edit-link, .comment-awaiting-moderation"

    /** Null when the page has no WordPress comment section, or hands it to another service. */
    fun parse(document: Document): Result? {
        val list = document.selectFirst(LISTS)
        val comments = list?.let(::parseList).orEmpty()
        if (comments.isEmpty()) {
            if (document.selectFirst("#disqus_thread") != null) return null
            if (list == null && document.selectFirst(SECTION) == null) return null
        }

        // Commenters can write links too, and only this site should get the source's headers
        val pageUrl = document.location().toHttpUrlOrNull()
        val links = document.select("a[href*=comment-page-], a[href*=cpage=]")
            .filter {
                it.closest(".comment-content, .comment-text, .comment-body > p, .comment-author") == null
            }
            .map { it.absUrl("href") }
            .filter {
                val url = it.toHttpUrlOrNull()
                // Same host only, and never downgrade: the fetch carries the source's headers
                url != null && url.host == pageUrl?.host &&
                    !(pageUrl.isHttps && !url.isHttps) && "replytocom=" !in it
            }
        val (permalinks, pages) = links.partition { "#comment-" in it }
        val selfUrls = permalinks.mapTo(mutableSetOf()) { it.substringBefore('#') }
        return Result(
            comments = comments,
            pageUrls = pages.map { it.substringBefore('#') }.distinct() - selfUrls,
            selfUrls = selfUrls,
        )
    }

    private fun parseList(list: Element): List<SComment> =
        list.children().filter { it.hasClass("comment") }.mapNotNull(::parseComment)

    private fun parseComment(item: Element): SComment? {
        val replies = item.children()
            .filter { it.hasClass("children") }
            .flatMap(::parseList)
        val own = item.clone().apply { select(".children").remove() }

        val content = own.selectFirst(".comment-content, .comment-text")
            ?: (own.selectFirst(".comment-body") ?: own).clone().apply { select(NOT_CONTENT).remove() }
        val html = content.html().trim()
        if (html.isEmpty() && replies.isEmpty()) return null

        val time = own.selectFirst("time[datetime]")
        return SComment(
            id = item.id().ifEmpty { own.selectFirst("[id*=comment-]")?.id().orEmpty() }
                .substringAfterLast("comment-")
                .ifEmpty { html.hashCode().toString() },
            author = (own.selectFirst(".fn") ?: own.selectFirst(".comment-author"))?.text().orEmpty(),
            content = html,
            avatarUrl = own.selectFirst("img.avatar")?.let { img ->
                listOf("data-src", "data-lazy-src", "src").map(img::absUrl).firstOrNull { it.startsWith("http") }
            },
            date = time?.attr("datetime")?.let(::parseIsoDate) ?: 0L,
            dateText = (time ?: own.selectFirst(".comment-metadata a, .commentmetadata a, .comment-date"))
                ?.text()?.ifEmpty { null },
            replies = replies,
        )
    }
}

/** Epoch milliseconds of an ISO 8601 date and time, read as UTC when it has no offset. */
internal fun parseIsoDate(value: String): Long? =
    runCatching { OffsetDateTime.parse(value.trim()).toInstant().toEpochMilli() }
        .recoverCatching { LocalDateTime.parse(value.trim()).toInstant(ZoneOffset.UTC).toEpochMilli() }
        .getOrNull()
