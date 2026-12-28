package eu.kanade.tachiyomi.ui.reader.comments

import eu.kanade.tachiyomi.data.comments.ChapterCommentsPager
import eu.kanade.tachiyomi.source.model.SComment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Comments of the chapters opened in the reader, kept until the reader closes.
 * Call from a single thread; [scope] must run on that same thread.
 */
class ReaderComments(
    private val scope: CoroutineScope,
    private val createPager: (chapterId: Long) -> ChapterCommentsPager?,
) {
    data class State(
        val comments: List<SComment> = emptyList(),
        val isLoading: Boolean = false,
        val error: Throwable? = null,
        val hasNextPage: Boolean = true,
        val canPost: Boolean = false,
        val loginUrl: String? = null,
        val isPosting: Boolean = false,
        val postError: Throwable? = null,
        /** Goes up with every comment sent, so the text field knows when to clear. */
        val postedCount: Int = 0,
    )

    private class Entry(val chapterId: Long, var pager: ChapterCommentsPager) {
        var state = State()

        // Set until a refresh succeeds, so retrying a failed one doesn't add its comments twice
        var replaceOnLoad = false
    }

    private val entries = mutableMapOf<Long, Entry>()
    private var current: Entry? = null

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    fun open(chapterId: Long) {
        val entry = entries[chapterId]
            ?: Entry(chapterId, createPager(chapterId) ?: return).also { entries[chapterId] = it }
        current = entry
        mutableState.value = entry.state
        if (entry.state.comments.isEmpty()) loadMore()
    }

    fun loadMore() {
        val entry = current ?: return
        // An error can be retried even when the list was exhausted before it happened
        if (entry.state.isLoading || (!entry.state.hasNextPage && entry.state.error == null)) return
        load(entry)
    }

    /** Loads the comments again from the first page, for example after logging in. */
    fun refresh() {
        val entry = current ?: return
        refresh(entry)
    }

    private fun refresh(entry: Entry) {
        entry.pager = createPager(entry.chapterId) ?: return
        entry.replaceOnLoad = true
        load(entry)
    }

    fun post(text: String, parentId: String?) {
        val entry = current ?: return
        if (entry.state.isPosting || text.isBlank()) return
        update(entry) { it.copy(isPosting = true, postError = null) }
        scope.launch {
            try {
                entry.pager.post(text.trim(), parentId)
                update(entry) { it.copy(isPosting = false, postedCount = it.postedCount + 1) }
                // Reload even when another chapter is open, so its cache is not stale
                refresh(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                update(entry) { it.copy(isPosting = false, postError = e) }
            }
        }
    }

    private fun load(entry: Entry) {
        val pager = entry.pager
        update(entry) { it.copy(isLoading = true, error = null) }
        scope.launch {
            try {
                val page = pager.loadNext()
                // A refresh replaced the pager while this page was loading
                if (pager !== entry.pager) return@launch
                val replace = entry.replaceOnLoad
                entry.replaceOnLoad = false
                update(entry) {
                    it.copy(
                        comments = if (replace) page.comments else it.comments + page.comments,
                        isLoading = false,
                        hasNextPage = page.hasNextPage,
                        canPost = if (replace) page.canPost else page.canPost || it.canPost,
                        loginUrl = if (replace) page.loginUrl else page.loginUrl ?: it.loginUrl,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (pager === entry.pager) update(entry) { it.copy(isLoading = false, error = e) }
            }
        }
    }

    private fun update(entry: Entry, transform: (State) -> State) {
        entry.state = transform(entry.state)
        if (entry === current) mutableState.value = entry.state
    }
}
