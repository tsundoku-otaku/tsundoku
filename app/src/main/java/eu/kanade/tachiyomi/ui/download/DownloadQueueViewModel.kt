package eu.kanade.tachiyomi.ui.download

import android.content.Context
import android.view.MenuItem
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.presentation.util.chapterTitleOrNumber
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.databinding.DownloadListBinding
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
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

    // Manga groups: structural changes only. Per-row status/progress is driven by the
    // RecyclerView via getDownloadStatusFlow()/getDownloadProgressFlow().
    val state: StateFlow<List<DownloadHeaderItem>> = downloadManager.queueState
        .map { downloads ->
            downloads.filterNot { it.source.isNovelSource() }
                .groupBy { it.source.id }
                .map { (sourceId, group) ->
                    val source = group.first().source
                    DownloadHeaderItem(sourceId, source.name, group.size).apply {
                        addSubItems(0, group.map { DownloadItem(it, this) })
                    }
                }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), emptyList())

    val novelState: StateFlow<List<NovelDownloadItem>>
        field = MutableStateFlow(emptyList<NovelDownloadItem>())

    // Track the initial total for each manga to show accurate progress
    private val initialTotals = mutableMapOf<Long, Int>()

    val titleMaxLines = libraryPreferences.titleMaxLines.changes()
        .stateIn(viewModelScope, SharingStarted.Lazily, libraryPreferences.titleMaxLines.get())

    lateinit var controllerBinding: DownloadListBinding

    /**
     * Adapter containing the active downloads.
     */
    var adapter: DownloadAdapter? = null

    /**
     * Map of jobs for active downloads.
     */
    private val progressJobs = mutableMapOf<Download, Job>()

    val listener = object : DownloadAdapter.DownloadItemListener {
        /**
         * Called when an item is released from a drag.
         *
         * @param position The position of the released item.
         */
        override fun onItemReleased(position: Int) {
            val adapter = adapter ?: return
            val downloads = adapter.headerItems.flatMap { header ->
                adapter.getSectionItems(header).map { item ->
                    (item as DownloadItem).download
                }
            }
            reorder(downloads)
        }

        /**
         * Called when the menu item of a download is pressed
         *
         * @param position The position of the item
         * @param menuItem The menu Item pressed
         */
        override fun onMenuItemClick(position: Int, menuItem: MenuItem) {
            val item = adapter?.getItem(position) ?: return
            if (item is DownloadItem) {
                when (menuItem.itemId) {
                    R.id.move_to_top, R.id.move_to_bottom -> {
                        val headerItems = adapter?.headerItems ?: return
                        val newDownloads = mutableListOf<Download>()
                        headerItems.forEach { headerItem ->
                            headerItem as DownloadHeaderItem
                            if (headerItem == item.header) {
                                headerItem.removeSubItem(item)
                                if (menuItem.itemId == R.id.move_to_top) {
                                    headerItem.addSubItem(0, item)
                                } else {
                                    headerItem.addSubItem(item)
                                }
                            }
                            newDownloads.addAll(headerItem.subItems.map { it.download })
                        }
                        reorder(newDownloads)
                    }
                    R.id.move_to_top_series, R.id.move_to_bottom_series -> {
                        val (selectedSeries, otherSeries) = adapter?.currentItems
                            ?.filterIsInstance<DownloadItem>()
                            ?.map(DownloadItem::download)
                            ?.partition { item.download.mangaId == it.mangaId }
                            ?: Pair(emptyList(), emptyList())
                        if (menuItem.itemId == R.id.move_to_top_series) {
                            reorder(selectedSeries + otherSeries)
                        } else {
                            reorder(otherSeries + selectedSeries)
                        }
                    }
                    R.id.cancel_download -> {
                        cancel(listOf(item.download))
                    }
                    R.id.cancel_series -> {
                        val allDownloadsForSeries = adapter?.currentItems
                            ?.filterIsInstance<DownloadItem>()
                            ?.filter { item.download.mangaId == it.download.mangaId }
                            ?.map(DownloadItem::download)
                        if (!allDownloadsForSeries.isNullOrEmpty()) {
                            cancel(allDownloadsForSeries)
                        }
                    }
                }
            }
        }
    }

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

    override fun onCleared() {
        for (job in progressJobs.values) {
            job.cancel()
        }
        progressJobs.clear()
        adapter = null
    }

    val isDownloaderRunning = downloadManager.isDownloaderRunning
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), false)

    fun getDownloadStatusFlow() = downloadManager.statusFlow()
    fun getDownloadProgressFlow() = downloadManager.progressFlow()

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

    fun <R : Comparable<R>> reorderQueue(selector: (DownloadItem) -> R?, reverse: Boolean = false) {
        val adapter = adapter ?: return
        val newDownloads = mutableListOf<Download>()
        adapter.headerItems.forEach { headerItem ->
            headerItem as DownloadHeaderItem
            headerItem.subItems = headerItem.subItems.sortedBy(selector).toMutableList().apply {
                if (reverse) {
                    reverse()
                }
            }
            newDownloads.addAll(headerItem.subItems.map { it.download })
        }
        reorderSubsetKeepingOthers(newDownloads)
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
     * Called when the status of a download changes.
     *
     * @param download the download whose status has changed.
     */
    fun onStatusChange(download: Download) {
        // Keep the row UI (e.g., error text) in sync with state changes.
        getHolder(download)?.notifyStatus()
        when (download.status) {
            Download.State.DOWNLOADING -> {
                launchProgressJob(download)
                // Initial update of the downloaded pages
                onUpdateDownloadedPages(download)
            }
            Download.State.DOWNLOADED -> {
                cancelProgressJob(download)
                onUpdateProgress(download)
                onUpdateDownloadedPages(download)
            }
            Download.State.ERROR -> cancelProgressJob(download)
            else -> {
                /* unused */
            }
        }
    }

    /**
     * Observe the progress of a download and notify the view.
     *
     * @param download the download to observe its progress.
     */
    private fun launchProgressJob(download: Download) {
        val job = viewModelScope.launch {
            val pages = download.pagesFlow.filterNotNull().first()
            val progressFlows = pages.map(Page::progressFlow)
            combine(progressFlows, Array<Int>::sum)
                .distinctUntilChanged()
                .debounce(50.milliseconds)
                .collectLatest {
                    onUpdateProgress(download)
                }
        }

        // Avoid leaking jobs
        progressJobs.remove(download)?.cancel()

        progressJobs[download] = job
    }

    /**
     * Unsubscribes the given download from the progress subscriptions.
     *
     * @param download the download to unsubscribe.
     */
    private fun cancelProgressJob(download: Download) {
        progressJobs.remove(download)?.cancel()
    }

    /**
     * Called when the progress of a download changes.
     *
     * @param download the download whose progress has changed.
     */
    private fun onUpdateProgress(download: Download) {
        getHolder(download)?.notifyProgress()
    }

    /**
     * Called when a page of a download is downloaded.
     *
     * @param download the download whose page has been downloaded.
     */
    fun onUpdateDownloadedPages(download: Download) {
        getHolder(download)?.notifyDownloadedPages()
    }

    /**
     * Returns the holder for the given download.
     *
     * @param download the download to find.
     * @return the holder of the download or null if it's not bound.
     */
    private fun getHolder(download: Download): DownloadHolder? {
        return controllerBinding.root.findViewHolderForItemId(download.chapterId) as? DownloadHolder
    }
}
