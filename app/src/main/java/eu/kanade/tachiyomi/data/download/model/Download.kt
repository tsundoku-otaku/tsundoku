package eu.kanade.tachiyomi.data.download.model

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY
import tachiyomi.domain.chapter.model.Chapter
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

data class Download(
    val source: CatalogueSource,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterId: Long,
    val chapterName: String,
    val chapterUrl: String,
    val chapterScanlator: String?,
    val chapterDateUpload: Instant?,
    val chapterNumber: Double,
    val chapterMemo: JsonObject = JsonObject.EMPTY,
) {
    @Transient
    private val _pagesFlow = MutableStateFlow<List<Page>?>(null)

    @Transient
    val pagesFlow = _pagesFlow.asStateFlow()
    var pages: List<Page>?
        get() = _pagesFlow.value
        set(pages) {
            _pagesFlow.value = pages
        }

    /**
     * Whether this specific chapter's download should bypass rate limiting, e.g. the
     * immediate-next chapter during reader download-ahead, which is as "wanted now" as the
     * chapter currently being read. Not persisted; only ever set true by a (re-)queue that wants
     * it, never cleared back to false by one that doesn't, so an unrelated caller can't silently
     * revoke a bypass another caller is still relying on for this chapter.
     */
    @Transient
    @Volatile
    var bypassRateLimit: Boolean = false

    /**
     * Optional error details for the most recent failure.
     * Not persisted; used for UI display/copy.
     */
    @Transient
    var error: String? = null

    fun setError(e: Throwable) {
        val message = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
        error = buildString {
            append(message)
            append('\n')
            append(e.stackTraceToString())
        }
    }

    fun clearError() {
        error = null
    }

    val totalProgress: Int
        get() = pages?.sumOf(Page::progress) ?: 0

    val downloadedImages: Int
        get() = pages?.count { it.status == Page.State.Ready } ?: 0

    @Transient
    private val _statusFlow = MutableStateFlow(State.NOT_DOWNLOADED)

    @Transient
    val statusFlow = _statusFlow.asStateFlow()
    var status: State
        get() = _statusFlow.value
        set(status) {
            _statusFlow.value = status
        }

    @Transient
    val progressFlow = _pagesFlow
        .flatMapLatest { pages ->
            if (pages == null) {
                flowOf(0)
            } else {
                combine(pages.map(Page::progressFlow)) { it.average().toInt() }
            }
        }
        .distinctUntilChanged()
        .debounce(50.milliseconds)

    val progress: Int
        get() {
            val pages = pages ?: return 0
            return pages.map(Page::progress).average().toInt()
        }

    enum class State(val value: Int) {
        NOT_DOWNLOADED(0),
        QUEUE(1),
        DOWNLOADING(2),
        DOWNLOADED(3),
        ERROR(4),
    }

    companion object {
        fun from(
            manga: tachiyomi.domain.manga.model.Manga,
            chapter: tachiyomi.domain.chapter.model.Chapter,
            source: CatalogueSource,
            bypassRateLimit: Boolean = false,
        ): Download {
            return Download(
                source = source,
                mangaId = manga.id,
                mangaTitle = manga.title,
                chapterId = chapter.id,
                chapterName = chapter.name,
                chapterUrl = chapter.url,
                chapterScanlator = chapter.scanlator,
                chapterDateUpload = chapter.dateUpload,
                chapterNumber = chapter.chapterNumber,
                chapterMemo = chapter.memo,
            ).apply { this.bypassRateLimit = bypassRateLimit }
        }
    }

    fun toDomainChapter(): Chapter {
        return Chapter(
            id = chapterId,
            mangaId = mangaId,
            read = false,
            bookmark = false,
            lastPageRead = 0,
            dateFetch = Instant.fromEpochMilliseconds(0),
            sourceOrder = 0,
            url = chapterUrl,
            name = chapterName,
            dateUpload = chapterDateUpload,
            chapterNumber = chapterNumber,
            scanlator = chapterScanlator,
            locked = false,
            memo = chapterMemo,
        )
    }
}
