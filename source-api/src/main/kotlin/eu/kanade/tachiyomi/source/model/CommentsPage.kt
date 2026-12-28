package eu.kanade.tachiyomi.source.model

/**
 * A page of chapter comments.
 *
 * @since tachiyomix 1.6 (tsundoku fork only)
 */
class CommentsPage(
    val comments: List<SComment>,
    val hasNextPage: Boolean,
    /** Whether the user can post right now, for example because they are logged in. */
    val canPost: Boolean = false,
    /**
     * Where the user can log in to post. The app opens it in its WebView, whose cookies are
     * shared with the source's network client, and loads the comments again afterwards.
     */
    val loginUrl: String? = null,
)
