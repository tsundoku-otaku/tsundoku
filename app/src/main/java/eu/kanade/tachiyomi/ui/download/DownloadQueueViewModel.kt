package eu.kanade.tachiyomi.ui.download

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.presentation.util.chapterTitleOrNumber
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.isNovelSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.library.service.LibraryPreferences
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class NovelDownloadItem(
    val mangaId: Long,
    val mangaTitle: String,
    val sourceName: String,
    val subItems: List<Download>,
    val initialTotal: Int, // Total chapters when the download batch started
) {
    val remainingChapters: Int get() = subItems.size

    // Downloaded chapters = initial total - remaining (since completed are removed from queue)
    val downloadedChapters: Int get() = (initialTotal - remainingChapters).coerceAtLeast(0)
    val totalChapters: Int get() = initialTotal
    val currentDownload: Download? get() = subItems.find { it.status == Download.State.DOWNLOADING }

    // Chapter-based progress. Per-chapter page progress is meaningless for novels (a chapter is a
    // single text page that flips 0->100 instantly), so the bar tracks completed chapters only.
    val overallProgress: Float get() {
        if (totalChapters == 0) return 0f
        return downloadedChapters.toFloat() / totalChapters
    }

    val isActive: Boolean get() = currentDownload != null
    val erroredDownloads: List<Download> get() = subItems.filter { it.status == Download.State.ERROR }
    val hasError: Boolean get() = erroredDownloads.isNotEmpty()

    /** Per-chapter failure reason (first line of the stored error). */
    fun errorDetails(context: Context): List<Pair<String, String>> = erroredDownloads.map { dl ->
        val reason = dl.error?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "Unknown error"
        context.chapterTitleOrNumber(dl.chapterName, dl.chapterNumber) to reason
    }

    /** Full multi-line error report for copying. */
    fun fullErrorReport(context: Context): String = erroredDownloads.joinToString("\n\n") { dl ->
        "${context.chapterTitleOrNumber(dl.chapterName, dl.chapterNumber)}\n${dl.error ?: "Unknown error"}"
    }

    val statusText: String get() = when {
        hasError -> "Error"
        isActive -> "Downloading"
        subItems.all { it.status == Download.State.QUEUE } && subItems.isNotEmpty() -> "Queued"
        downloadedChapters == totalChapters -> "Completed"
        else -> "Pending"
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class DownloadQueueViewModel(
    private val downloadManager: DownloadManager,
    private val libraryPreferences: LibraryPreferences,
) : ViewModel() {

    val state: StateFlow<List<DownloadQueueSection>> = downloadManager.queueState
        .map { downloads ->
            downloads.filterNot { it.source.isNovelSource() }
                .groupBy { it.source }
                .map { (source, downloads) -> DownloadQueueSection(source.id, source.name, downloads) }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), emptyList())

    val novelState: StateFlow<List<NovelDownloadItem>>
        field = MutableStateFlow(emptyList<NovelDownloadItem>())

    // Track the initial total for each manga to show accurate progress
    private val initialTotals = mutableMapOf<Long, Int>()

    val titleMaxLines = libraryPreferences.titleMaxLines.changes()
        .stateIn(viewModelScope, SharingStarted.Lazily, libraryPreferences.titleMaxLines.get())

    init {
        // Novel groups: this is a Compose list, so it must also re-emit on per-download status
        // changes (e.g. -> ERROR, -> DOWNLOADED); queueState alone only changes on add/remove.
        viewModelScope.launch {
            downloadManager.queueState
                .map { downloads -> downloads.filter { it.source.isNovelSource() } }
                .flatMapLatest { novels ->
                    if (novels.isEmpty()) flowOf(emptyList()) else combine(novels.map { it.statusFlow }) { novels }
                }
                .map { novels ->
                    // Clean up initialTotals for manga no longer in queue
                    val currentMangaIds = novels.map { it.mangaId }.toSet()
                    initialTotals.keys.removeAll { it !in currentMangaIds }

                    novels.groupBy { it.mangaId }
                        .map { (mangaId, downloads) ->
                            // Track initial total - use max of current count and stored count
                            val currentCount = downloads.size
                            val storedTotal = initialTotals[mangaId] ?: 0
                            val initialTotal = if (currentCount > storedTotal) {
                                initialTotals[mangaId] = currentCount
                                currentCount
                            } else {
                                storedTotal
                            }

                            NovelDownloadItem(
                                mangaId = mangaId,
                                mangaTitle = downloads.first().mangaTitle,
                                sourceName = downloads.first().source.name,
                                subItems = downloads,
                                initialTotal = initialTotal,
                            )
                        }
                        .distinctBy { it.mangaId }
                }
                .debounce(80.milliseconds)
                .flowOn(Dispatchers.Default)
                .collect { novelItems -> novelState.update { novelItems } }
        }
    }

    val isDownloaderRunning = downloadManager.isDownloaderRunning
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), false)

    fun startDownloads() {
        downloadManager.startDownloads()
    }

    fun pauseDownloads() {
        viewModelScope.launch { downloadManager.pauseDownloads() }
    }

    val pausedNovelMangaIds = downloadManager.pausedNovelMangaIds

    fun pauseNovelGroup(mangaId: Long) {
        downloadManager.pauseNovelGroup(mangaId)
    }

    fun resumeNovelGroup(mangaId: Long) {
        downloadManager.resumeNovelGroup(mangaId)
    }

    fun clearQueue() {
        viewModelScope.launch { downloadManager.clearQueue() }
    }

    fun reorder(downloads: List<Download>) {
        reorderSubsetKeepingOthers(downloads)
    }

    fun reorderFullQueue(downloads: List<Download>) {
        viewModelScope.launch { downloadManager.reorderQueue(downloads) }
    }

    private fun reorderSubsetKeepingOthers(downloads: List<Download>) {
        if (downloads.isEmpty()) return

        // Reorder only the provided downloads, while keeping everything else in-place.
        // This prevents, for example, sorting the Manga tab from dropping Novel downloads.
        val current = downloadManager.queueState.value
        val chapterIds = downloads.asSequence().map { it.chapterId }.toSet()
        val iterator = downloads.iterator()

        val merged = current.map { existing ->
            if (chapterIds.contains(existing.chapterId) && iterator.hasNext()) {
                iterator.next()
            } else {
                existing
            }
        }

        viewModelScope.launch { downloadManager.reorderQueue(merged) }
    }

    fun cancel(downloads: List<Download>) {
        viewModelScope.launch { downloadManager.cancelQueuedDownloads(downloads) }
    }

    /**
     * Moves [download] to the top or bottom of its section.
     */
    fun move(download: Download, toTop: Boolean) {
        reorder(
            state.value.flatMap { section ->
                if (download in section.downloads) {
                    val others = section.downloads - download
                    if (toTop) listOf(download) + others else others + download
                } else {
                    section.downloads
                }
            },
        )
    }

    fun reorderNovelQueueByGroupOrder(groupOrder: List<Long>) {
        // Build a reordered list of novel downloads based on the desired series (mangaId) ordering.
        val groups = novelState.value.associateBy { it.mangaId }
        val newDownloads = groupOrder.flatMap { mangaId ->
            groups[mangaId]?.subItems.orEmpty()
        }
        reorderSubsetKeepingOthers(newDownloads)
    }

    /**
     * Moves all the downloads of the manga of [download] to the top or bottom of the queue.
     */
    fun moveSeries(download: Download, toTop: Boolean) {
        val (selectedSeries, otherSeries) = state.value
            .flatMap { it.downloads }
            .partition { it.mangaId == download.mangaId }
        reorder(if (toTop) selectedSeries + otherSeries else otherSeries + selectedSeries)
    }

    fun cancelSeries(download: Download) {
        val allDownloadsForSeries = state.value
            .flatMap { it.downloads }
            .filter { it.mangaId == download.mangaId }
        if (allDownloadsForSeries.isNotEmpty()) {
            cancel(allDownloadsForSeries)
        }
    }

    /**
     * Sorts the downloads of every section by [selector].
     */
    fun <R : Comparable<R>> reorderQueue(selector: (Download) -> R?, reverse: Boolean = false) {
        reorder(
            state.value.flatMap { section ->
                section.downloads.sortedBy(selector).let { if (reverse) it.reversed() else it }
            },
        )
    }
}

/**
 * Downloads of the queue from one source.
 */
@Immutable
data class DownloadQueueSection(
    val id: Long,
    val name: String,
    val downloads: List<Download>,
)
