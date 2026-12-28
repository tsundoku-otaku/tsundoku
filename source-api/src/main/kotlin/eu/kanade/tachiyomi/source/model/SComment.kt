package eu.kanade.tachiyomi.source.model

/**
 * A comment left by a reader on the source's website.
 *
 * @since tachiyomix 1.6 (tsundoku fork only)
 */
class SComment(
    /** Identifies the comment within its chapter; also handed back as the parent when replying. */
    val id: String,
    val author: String,
    /** Plain text or HTML. The app sanitizes it and drops images before showing it. */
    val content: String,
    val avatarUrl: String? = null,
    /** Unix timestamp in milliseconds, or 0 when unknown. */
    val date: Long = 0L,
    /** The date as the website words it, shown when [date] is unknown. */
    val dateText: String? = null,
    val likes: Int? = null,
    /** Hides the comment until the reader taps it. */
    val isSpoiler: Boolean = false,
    val replies: List<SComment> = emptyList(),
    /** False when [id] is only a display identity the provider never supplied. */
    val canReply: Boolean = true,
)
