package eu.kanade.tachiyomi.data.comments

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.CommentsPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SComment
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist

class CommentsUnsupportedException : Exception()

/**
 * Loads a chapter's comments one page at a time: from the source when it provides them, otherwise
 * from the chapter's web page, when that uses WordPress, wpDiscuz or Disqus comments. A failed load
 * can simply be repeated.
 *
 * @param chapterUrl address of the chapter on the website, null when it has none.
 * @param fetcher downloads web pages with the source's network client.
 */
class ChapterCommentsPager(
    private val source: Source,
    private val chapter: SChapter,
    private val chapterUrl: String?,
    private val fetcher: WebPageFetcher,
) {
    private var nextSourcePage = 1
    private var useWebPage = false
    private var wpDiscuz: WpDiscuzComments? = null

    private val pendingUrls = ArrayDeque(listOfNotNull(chapterUrl))
    private val visitedUrls = mutableSetOf<String>()
    private val seenIds = mutableSetOf<String>()
    private val nonReplyableIds = mutableSetOf<String>()

    suspend fun loadNext(): CommentsPage {
        if (!useWebPage) {
            try {
                val page = source.getChapterComments(chapter, nextSourcePage).withNewComments()
                nextSourcePage++
                // Some sites repeat the last page instead of returning an empty one
                return if (page.comments.isEmpty()) page.copy(hasNextPage = false) else page
            } catch (e: UnsupportedOperationException) {
                if (nextSourcePage > 1) throw e
            } catch (e: LinkageError) {
                // Extension built before the method existed
                if (nextSourcePage > 1) throw e
            }
            useWebPage = true
        }
        return loadFromWebPage()
    }

    suspend fun post(text: String, parentId: String?) =
        // An id invented by the app means nothing to the source; post at top level instead
        source.postChapterComment(chapter, text, parentId?.takeUnless { it in nonReplyableIds })

    private suspend fun loadFromWebPage(): CommentsPage {
        wpDiscuz?.let { return it.loadNext().withNewComments() }
        while (true) {
            val url = pendingUrls.firstOrNull()
                ?: if (visitedUrls.isEmpty()) {
                    throw CommentsUnsupportedException()
                } else {
                    return CommentsPage(emptyList(), false)
                }
            val document = Jsoup.parse(fetcher.fetch(url), url)
            val result = WordPressCommentsParser.parse(document)
            if (visitedUrls.isNotEmpty() && result == null) {
                // A later page without a comment section is a failed load, not the end:
                // throwing keeps the URL pending so retry can fetch it again
                throw IllegalStateException("Comment page had no comment section")
            }
            if (visitedUrls.isEmpty() && result?.comments.isNullOrEmpty()) {
                WpDiscuzComments.from(document, fetcher)?.let {
                    wpDiscuz = it
                    return it.loadNext().withNewComments()
                }
                DisqusComments.embedUrl(document)?.let { embedUrl ->
                    val comments = DisqusComments.parse(fetcher.fetch(embedUrl)) ?: throw CommentsUnsupportedException()
                    return CommentsPage(comments, false).withNewComments()
                }
                if (result == null) throw CommentsUnsupportedException()
            }

            visitedUrls += url.trimEnd('/')
            result?.selfUrls?.mapTo(visitedUrls) { it.trimEnd('/') }
            pendingUrls += result?.pageUrls.orEmpty()
            val remaining = pendingUrls.distinctBy { it.trimEnd('/') }.filter { it.trimEnd('/') !in visitedUrls }
            pendingUrls.clear()
            pendingUrls += remaining

            val page = CommentsPage(result?.comments.orEmpty(), pendingUrls.isNotEmpty()).withNewComments()
            if (page.comments.isNotEmpty() || !page.hasNextPage) return page
        }
    }

    private fun CommentsPage.withNewComments(): CommentsPage {
        fun track(comment: SComment) {
            if (!comment.canReply) nonReplyableIds += comment.id
            comment.replies.forEach(::track)
        }
        comments.forEach(::track)
        return copy(comments = comments.filter { seenIds.add(it.id) }.map { it.sanitized() })
    }

    private fun CommentsPage.copy(
        comments: List<SComment> = this.comments,
        hasNextPage: Boolean = this.hasNextPage,
    ) = CommentsPage(
        comments = comments,
        hasNextPage = hasNextPage,
        canPost = canPost,
        loginUrl = loginUrl,
    )

    private fun SComment.sanitized(): SComment = SComment(
        id = id,
        author = author.trim(),
        content = Jsoup.clean(escapeUnknownTags(content), chapterUrl.orEmpty(), Safelist.basic()),
        // Provider-controlled: HTTPS only, and the sheet loads avatars with a
        // credential-free client that refuses scheme-changing redirects
        avatarUrl = avatarUrl?.takeIf { it.startsWith("https://") },
        date = date,
        dateText = dateText,
        likes = likes,
        isSpoiler = isSpoiler,
        replies = replies.map { it.sanitized() },
        canReply = canReply,
    )
}

// Standard HTML elements: the sanitizer decides which of these survive, so they are
// never escaped into visible text. Anything else (like <T>) is plain text.
private val KNOWN_TAGS = setOf(
    "a", "abbr", "address", "area", "article", "aside", "audio", "b", "base", "bdi", "bdo",
    "blockquote", "body", "br", "button", "canvas", "caption", "cite", "code", "col", "colgroup",
    "data", "datalist", "dd", "del", "details", "dfn", "dialog", "div", "dl", "dt", "em", "embed",
    "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6",
    "head", "header", "hgroup", "hr", "html", "i", "iframe", "img", "input", "ins", "kbd",
    "label", "legend", "li", "link", "main", "map", "mark", "menu", "meta", "meter", "nav",
    "noscript", "object", "ol", "optgroup", "option", "output", "p", "picture", "pre", "progress",
    "q", "rp", "rt", "ruby", "s", "samp", "script", "search", "section", "select", "slot",
    "small", "source", "span", "strong", "style", "sub", "summary", "sup", "table", "tbody",
    "td", "template", "textarea", "tfoot", "th", "thead", "time", "title", "tr", "track", "u",
    "ul", "var", "video", "wbr",
)
private val TAG_LIKE = Regex("</?([a-zA-Z][a-zA-Z0-9]*)")

/** Plain text like "a <T> b" would lose the <T> to the HTML parser; keep unknown tags as text. */
private fun escapeUnknownTags(content: String): String =
    TAG_LIKE.replace(content) { match ->
        if (match.groupValues[1].lowercase() in KNOWN_TAGS) match.value else match.value.replace("<", "&lt;")
    }
