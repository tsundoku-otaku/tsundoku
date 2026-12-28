package eu.kanade.tachiyomi.jsplugin.source

import eu.kanade.tachiyomi.data.comments.parseIsoDate
import eu.kanade.tachiyomi.source.model.CommentsPage
import eu.kanade.tachiyomi.source.model.SComment
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Reads what a plugin's `parseComments(chapterPath, page)` returns: an object with the fields of
 * [CommentsPage], or just the list of comments.
 */
internal object JsCommentsParser {

    // Smaller numbers are timestamps in seconds
    private const val MIN_MILLIS = 100_000_000_000L

    /** Prefix of ids invented here for comments the plugin gave no id. */
    const val GENERATED_ID_PREFIX = "generated:"

    fun parse(result: JsonElement, page: Int): CommentsPage {
        val root = result as? JsonObject
        val comments = root?.get("comments") ?: result
        return CommentsPage(
            comments = parseComments(comments, "p$page", mutableSetOf()),
            hasNextPage = root.boolean("hasNextPage"),
            canPost = root.boolean("canPost"),
            loginUrl = root.string("loginUrl"),
        )
    }

    private fun parseComments(
        element: JsonElement?,
        idPrefix: String,
        usedIds: MutableSet<String>,
    ): List<SComment> =
        (element as? JsonArray).orEmpty().mapIndexedNotNull { index, item ->
            val comment = item as? JsonObject ?: return@mapIndexedNotNull null
            // Generated ids are marked, so they are never handed back as a reply parent,
            // and every id is made unique so pages/replies cannot collide with provided ones
            val providedId = comment.string("id")
            var id = providedId ?: "$GENERATED_ID_PREFIX$idPrefix-$index"
            // Only an id the plugin supplied, first seen, may be handed back as a
            // reply parent; invented ids are display identity only. Tracked on the
            // comment itself, so a supplied id that merely looks generated works.
            var replyable = providedId != null
            var suffix = 2
            while (!usedIds.add(id)) {
                // Stable across pages (no page/index), so a plugin repeating the
                // same page is deduplicated and pagination ends
                id = "$GENERATED_ID_PREFIX$providedId-${suffix++}"
                replyable = false
            }
            val date = comment.string("date")
            val millis = date?.let(::parseDate)
            val replies = parseComments(comment["replies"], id, usedIds)
            val content = comment.string("content")
            // An empty parent stays as a placeholder when it has replies, like WordPress
            if (content == null && replies.isEmpty()) {
                usedIds.remove(id)
                return@mapIndexedNotNull null
            }
            SComment(
                id = id,
                author = comment.string("author").orEmpty(),
                content = content.orEmpty(),
                avatarUrl = comment.string("avatarUrl"),
                date = millis ?: 0L,
                dateText = comment.string("dateText") ?: date.takeIf { millis == null },
                likes = (comment["likes"] as? JsonPrimitive)?.doubleOrNull?.toInt(),
                isSpoiler = comment.boolean("isSpoiler"),
                replies = replies,
                canReply = replyable,
            )
        }

    private fun parseDate(value: String): Long? {
        val number = value.toDoubleOrNull()?.toLong() ?: return parseIsoDate(value)
        return if (number < MIN_MILLIS) number * 1000 else number
    }

    private fun JsonObject?.string(key: String): String? =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull?.ifBlank { null }

    private fun JsonObject?.boolean(key: String): Boolean =
        (this?.get(key) as? JsonPrimitive)?.booleanOrNull == true
}
