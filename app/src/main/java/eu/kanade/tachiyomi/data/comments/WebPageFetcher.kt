package eu.kanade.tachiyomi.data.comments

/** Downloads text for [ChapterCommentsPager]: a GET, or a POST when [form] is given. */
fun interface WebPageFetcher {
    suspend fun fetch(url: String, form: Map<String, String>?): String

    suspend fun fetch(url: String): String = fetch(url, null)
}
