package eu.kanade.tachiyomi.ui.library.duplicate

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.LibraryClearJob
import eu.kanade.tachiyomi.jsplugin.source.JsSource
import eu.kanade.tachiyomi.source.custom.CustomNovelSource
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.BlankTitleFilter
import tachiyomi.domain.manga.interactor.DuplicateMatchMode
import tachiyomi.domain.manga.interactor.DuplicateScanResult
import tachiyomi.domain.manga.interactor.FindDuplicateNovels
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaSelectionMetric
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.repository.TranslatedChapterRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal
import tachiyomi.source.local.isLocalNovel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class DuplicateDetectionViewModel(
    private val appContext: Context,
    private val findDuplicateNovels: FindDuplicateNovels,
    private val mangaRepository: MangaRepository,
    private val getCategories: GetCategories,
    private val downloadManager: DownloadManager,
    private val sourcePreferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val libraryPreferences: tachiyomi.domain.library.service.LibraryPreferences,
    private val coverCache: CoverCache,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val translatedChapterRepository: TranslatedChapterRepository,
    private val setMangaCategories: SetMangaCategories,
) : ViewModel() {

    val state: StateFlow<DuplicateDetectionViewModel.State>
        field = MutableStateFlow<DuplicateDetectionViewModel.State>(State())

    private val pinnedSourceIds: Set<Long> by lazy {
        sourcePreferences.pinnedSources.get().mapNotNull { it.toLongOrNull() }.toSet()
    }

    enum class ContentType {
        ALL,
        MANGA,
        NOVEL,
    }

    enum class SourceType {
        JS,
        KT,
        CUSTOM,
        LOCAL,
        STUB,
    }

    enum class CategoryIncludeMode {
        ANY,
        ALL,
    }

    /** Snapshot of the Library screen's active filter preferences, captured when the checkbox is enabled. */
    data class LibraryFilterSnapshot(
        val filterDownloaded: TriState = TriState.DISABLED,
        val filterUnread: TriState = TriState.DISABLED,
        val filterStarted: TriState = TriState.DISABLED,
        val filterCompleted: TriState = TriState.DISABLED,
        val filterNovel: TriState = TriState.DISABLED,
        val filterChapterCount: TriState = TriState.DISABLED,
        val filterChapterCountThreshold: Int = 0,
        val includedTags: Set<String> = emptySet(),
        val excludedTags: Set<String> = emptySet(),
        val filterNoTags: TriState = TriState.DISABLED,
        val tagIncludeModeAnd: Boolean = false,
        val tagExcludeModeAnd: Boolean = false,
        val tagCaseSensitive: Boolean = false,
        val excludedExtensions: Set<Long> = emptySet(),
    )

    /** Primitive per-entry data for bulk selection over the full matching set (no materialized Manga). */
    data class SelItem(
        val id: Long,
        val source: Long,
        val chapterCount: Int,
        val readCount: Int,
        val downloadCount: Int = 0,
    )

    data class State(
        val isLoading: Boolean = false,
        val hasStartedAnalysis: Boolean = false,
        val matchMode: DuplicateMatchMode = DuplicateMatchMode.EXACT,
        val contentType: ContentType = ContentType.ALL,
        val duplicateGroups: Map<String, List<MangaWithChapterCount>> = emptyMap(),
        val selection: Set<Long> = emptySet(),
        val showDeleteDialog: Boolean = false,
        val showMoveToCategoryDialog: Boolean = false,
        val categories: List<Category> = emptyList(),
        val selectedCategoryFilters: Set<Long> = emptySet(),
        val categoryIncludeMode: CategoryIncludeMode = CategoryIncludeMode.ANY,
        val searchQuery: String = "",
        val excludedCategoryFilters: Set<Long> = emptySet(),
        val filterByGroupCategory: Boolean = false,
        val applyLibraryFilters: Boolean = false,
        val libraryFilterSnapshot: LibraryFilterSnapshot = LibraryFilterSnapshot(),
        val sortMode: SortMode = SortMode.NAME,
        val mangaCategories: Map<Long, List<Category>> = emptyMap(),
        val mangaCategoryIdSets: Map<Long, Set<Long>> = emptyMap(),
        val showFullUrls: Boolean = false,
        val mangaDownloadCounts: Map<Long, Int> = emptyMap(),
        val mangaReadCounts: Map<Long, Int> = emptyMap(),
        val pinnedSourceIds: Set<Long> = emptySet(),
        val novelSourceIds: Set<Long> = emptySet(),
        val sourcePriorities: Map<SourceType, Int> = SourceType.entries.associateWith { 0 },
        val specificSourcePriorities: Map<Long, Int> = emptyMap(),
        val sourceTypeMap: Map<Long, SourceType> = emptyMap(),
        val dismissedGroups: Set<String> = emptySet(),
        val filteredDuplicateGroups: Map<String, List<MangaWithChapterCount>> = emptyMap(),
        val listingMode: Boolean = false,
        val listingTruncated: Boolean = false,
        val listingTotalMatches: Int = 0,
        /** Non-listing mode only: set when there were more duplicate groups than could be materialized. */
        val scanGroupsTruncated: Boolean = false,
        val scanTotalGroups: Int = 0,
        val blankTitleFilter: BlankTitleFilter = BlankTitleFilter.EXCLUDE,
        val selectionGroups: List<List<SelItem>> = emptyList(),
        /** Non-listing mode only: every id in every duplicate group, uncapped (see [DuplicateScanResult]). */
        val allGroupIds: Map<String, List<Long>> = emptyMap(),
        /**
         * Members not covered by [duplicateGroups], keyed by group: either the tail of a group
         * truncated past the per-group materialization cap, or (for a group dropped entirely by
         * the total-group cap) every one of its members. Empty when nothing was capped.
         */
        val truncatedGroupExtraItems: Map<String, List<SelItem>> = emptyMap(),
        /** (scanned, total) while the precise tag recheck is running over a large candidate set. */
        val precheckProgress: Pair<Int, Int>? = null,
        val hiddenTailCapped: Boolean = false,
        val hiddenTailSkipped: Boolean = false,
        /** The automatic hidden-tail reload failed; it is not retried until the next explicit analysis. */
        val hiddenTailLoadFailed: Boolean = false,
    ) {

        /**
         * Safe to include a truncated group's hidden tail (in selection/select-all) only when no
         * filter needs per-manga data (genre/category/download/etc.) to decide whether it matches,
         * since full rows were never fetched for it. Single source of truth shared by the
         * selection logic and the "Showing X of Y" UI hint so they can't silently desync.
         *
         * These mirror the top-level gates [computeFilteredGroups] applies before any per-manga
         * check (search, content type, category filters, and the `applyLibraryFilters` flag that
         * gates every sub-filter in [matchesLibraryFilters]): if that function grows a new
         * top-level gate, add it here too, or a filtered selection could silently include ids that
         * were never checked against it.
         */
        val canIncludeHiddenTail: Boolean
            get() = searchQuery.isBlank() &&
                contentType == ContentType.ALL &&
                selectedCategoryFilters.isEmpty() &&
                excludedCategoryFilters.isEmpty() &&
                !applyLibraryFilters

        fun computeFilteredGroups(): Map<String, List<MangaWithChapterCount>> {
            val visibleGroups = duplicateGroups.filterKeys { it !in dismissedGroups }
            val searchFiltered = if (searchQuery.isBlank()) {
                visibleGroups
            } else {
                val query = searchQuery.lowercase()
                visibleGroups.filter { (key, items) ->
                    key.lowercase().contains(query) ||
                        items.any { it.manga.title.lowercase().contains(query) }
                }
            }

            val minGroupSize = if (listingMode) 1 else 2
            val contentFiltered = when (contentType) {
                ContentType.ALL -> searchFiltered
                ContentType.MANGA -> searchFiltered.mapValues { (_, items) ->
                    items.filter { it.manga.source !in novelSourceIds }
                }.filter { it.value.size >= minGroupSize }
                ContentType.NOVEL -> searchFiltered.mapValues { (_, items) ->
                    items.filter { it.manga.source in novelSourceIds }
                }.filter { it.value.size >= minGroupSize }
            }

            val filtered = if (selectedCategoryFilters.isEmpty() && excludedCategoryFilters.isEmpty()) {
                contentFiltered
            } else {
                if (filterByGroupCategory) {
                    contentFiltered.filter { (_, novels) ->
                        val groupMatches = novels.any { novel ->
                            val categoryIds = mangaCategoryIdSets[novel.manga.id] ?: setOf(0L)
                            val passesInclude =
                                selectedCategoryFilters.isEmpty() || when (categoryIncludeMode) {
                                    CategoryIncludeMode.ANY -> categoryIds.any { it in selectedCategoryFilters }
                                    CategoryIncludeMode.ALL -> selectedCategoryFilters.all { it in categoryIds }
                                }
                            val passesExclude = excludedCategoryFilters.isEmpty() ||
                                categoryIds.none { it in excludedCategoryFilters }
                            passesInclude && passesExclude
                        }
                        groupMatches
                    }
                } else {
                    contentFiltered.filter { (_, novels) ->
                        novels.all { novel ->
                            val categoryIds = mangaCategoryIdSets[novel.manga.id] ?: setOf(0L)
                            val passesInclude = selectedCategoryFilters.isEmpty() || when (categoryIncludeMode) {
                                CategoryIncludeMode.ANY -> categoryIds.any { it in selectedCategoryFilters }
                                CategoryIncludeMode.ALL -> selectedCategoryFilters.all { it in categoryIds }
                            }
                            val passesExclude = excludedCategoryFilters.isEmpty() ||
                                categoryIds.none { it in excludedCategoryFilters }
                            passesInclude && passesExclude
                        }
                    }
                }
            }

            val libraryFiltered = if (!applyLibraryFilters) {
                filtered
            } else {
                filtered.mapValues { (_, novels) ->
                    novels.filter { matchesLibraryFilters(it, libraryFilterSnapshot, mangaDownloadCounts) }
                }.filter { it.value.size >= minGroupSize }
            }

            return when (sortMode) {
                SortMode.NAME -> libraryFiltered.toSortedMap()
                SortMode.LATEST_ADDED ->
                    libraryFiltered.entries
                        .sortedByDescending { (_, novels) ->
                            novels.maxOfOrNull { it.manga.favoriteAt ?: 0L } ?: 0L
                        }
                        .associate { it.key to it.value }
                SortMode.CHAPTER_COUNT_DESC ->
                    libraryFiltered.entries
                        .sortedByDescending { (_, novels) ->
                            novels.sumOf { it.chapterCount }
                        }
                        .associate { it.key to it.value }
                SortMode.CHAPTER_COUNT_ASC ->
                    libraryFiltered.entries
                        .sortedBy { (_, novels) ->
                            novels.sumOf { it.chapterCount }
                        }
                        .associate { it.key to it.value }
                SortMode.DOWNLOAD_COUNT_DESC ->
                    libraryFiltered.entries
                        .sortedByDescending { (_, novels) ->
                            novels.sumOf { mangaDownloadCounts[it.manga.id] ?: 0 }
                        }
                        .associate { it.key to it.value }
                SortMode.DOWNLOAD_COUNT_ASC ->
                    libraryFiltered.entries
                        .sortedBy { (_, novels) ->
                            novels.sumOf { mangaDownloadCounts[it.manga.id] ?: 0 }
                        }
                        .associate { it.key to it.value }
                SortMode.READ_COUNT_DESC ->
                    libraryFiltered.entries
                        .sortedByDescending { (_, novels) ->
                            novels.sumOf { mangaReadCounts[it.manga.id] ?: 0 }
                        }
                        .associate { it.key to it.value }
                SortMode.READ_COUNT_ASC ->
                    libraryFiltered.entries
                        .sortedBy { (_, novels) ->
                            novels.sumOf { mangaReadCounts[it.manga.id] ?: 0 }
                        }
                        .associate { it.key to it.value }
                SortMode.PINNED_SOURCE ->
                    libraryFiltered.entries
                        .sortedByDescending { (_, novels) ->
                            novels.count { it.manga.source in pinnedSourceIds }
                        }
                        .associate { it.key to it.value }
                SortMode.SOURCE_PRIORITY ->
                    libraryFiltered.entries
                        .sortedByDescending { (_, novels) ->
                            novels.maxOfOrNull { getSourcePriority(it.manga.source) } ?: 0
                        }
                        .associate { it.key to it.value }
            }
        }

        fun getSourcePriority(sourceId: Long): Int {
            val specificPriority = specificSourcePriorities[sourceId]
            if (specificPriority != null && specificPriority != 0) return specificPriority
            val type = sourceTypeMap[sourceId] ?: SourceType.STUB
            return sourcePriorities[type] ?: 0
        }

        /** Mirrors LibraryScreenModel.applyFilters, using the fields available on a duplicate entry. */
        private fun matchesLibraryFilters(
            item: MangaWithChapterCount,
            snapshot: LibraryFilterSnapshot,
            downloadCounts: Map<Long, Int>,
        ): Boolean {
            val manga = item.manga

            val downloadPasses = applyFilter(snapshot.filterDownloaded) {
                manga.isLocal() || manga.isLocalNovel() || (downloadCounts[manga.id] ?: 0) > 0
            }
            if (!downloadPasses) return false

            val unreadPasses = applyFilter(snapshot.filterUnread) { item.chapterCount - item.readCount > 0 }
            if (!unreadPasses) return false

            val startedPasses = applyFilter(snapshot.filterStarted) { item.readCount > 0 }
            if (!startedPasses) return false

            val completedPasses = applyFilter(snapshot.filterCompleted) {
                manga.status.toInt() == SManga.COMPLETED
            }
            if (!completedPasses) return false

            val novelPasses = applyFilter(snapshot.filterNovel) { manga.isNovel }
            if (!novelPasses) return false

            val extensionPasses = snapshot.excludedExtensions.isEmpty() || manga.source !in snapshot.excludedExtensions
            if (!extensionPasses) return false

            val chapterCountPasses = applyFilter(snapshot.filterChapterCount) {
                item.chapterCount >= snapshot.filterChapterCountThreshold
            }
            if (!chapterCountPasses) return false

            return matchesTagFilter(manga.genre, snapshot)
        }

        // Helper to check if a manga is from a pinned source
        // Maybe prioritize pinned sources in the future
        // fun isMangaPinned(manga: Manga): Boolean = manga.source in pinnedSourceIds
    }

    enum class SortMode {
        NAME,
        LATEST_ADDED,
        CHAPTER_COUNT_DESC,
        CHAPTER_COUNT_ASC,
        DOWNLOAD_COUNT_DESC,
        DOWNLOAD_COUNT_ASC,
        READ_COUNT_DESC,
        READ_COUNT_ASC,
        PINNED_SOURCE,
        SOURCE_PRIORITY,
    }

    init {
        loadCategories()
        loadPrioritiesFromPreferences()
    }

    private fun loadPrioritiesFromPreferences() {
        // Load source type priorities
        val typeRaw = libraryPreferences.sourceTypePriorities.get()
        if (typeRaw.isNotBlank()) {
            val typeMap = typeRaw.split(";").filter { it.isNotBlank() }.mapNotNull { entry ->
                val parts = entry.split(":")
                if (parts.size == 2) {
                    try {
                        SourceType.valueOf(parts[0]) to parts[1].toInt()
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
            }.toMap()
            updateState { state ->
                state.copy(
                    sourcePriorities = SourceType.entries.associateWith { typeMap[it] ?: 0 },
                )
            }
        }

        // Load specific source priorities
        val specificRaw = libraryPreferences.specificSourcePriorities.get()
        if (specificRaw.isNotBlank()) {
            val specificMap = specificRaw.split(";").filter { it.isNotBlank() }.mapNotNull { entry ->
                val parts = entry.split(":")
                if (parts.size == 2) {
                    try {
                        parts[0].toLong() to parts[1].toInt()
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
            }.toMap()
            updateState { state ->
                state.copy(specificSourcePriorities = specificMap)
            }
        }
    }

    private fun loadCategories() {
        viewModelScope.launch(Dispatchers.IO) {
            val categories = getCategories.await()
            updateState { it.copy(categories = categories) }
        }
    }

    // Category filters bound the listing materialization, so a change must reload; duplicate mode has
    // everything in memory already and only needs to recompute.
    private fun refreshAfterCategoryChange() {
        if (!state.value.hasStartedAnalysis) return
        if (state.value.listingMode) loadDuplicates() else recomputeFiltered()
    }

    private fun recomputeFiltered() {
        updateState { state ->
            val updated = state.copy(filteredDuplicateGroups = state.computeFilteredGroups())
            // Entries the current filters exclude drop out of the selection, so bulk actions match the notice.
            if (updated.isLoading || updated.selection.isEmpty()) {
                updated
            } else {
                val eligible = selectionItemGroups(updated).flatten().mapTo(HashSet()) { it.id }
                updated.copy(selection = updated.selection.filterTo(HashSet()) { it in eligible })
            }
        }
        // The hidden tail is only hydrated while filters allow selecting it; a load that ran under a
        // filter skipped it, so re-run the load once the filter clears.
        val current = state.value
        if (current.hiddenTailSkipped && current.canIncludeHiddenTail && !current.hiddenTailLoadFailed &&
            !current.isLoading
        ) {
            loadDuplicates(preserveDismissed = true)
        }
    }

    fun setSearchQuery(query: String) {
        updateState { it.copy(searchQuery = query) }
        recomputeFiltered()
    }

    private val loadLock = Any()
    private var loadJob: Job? = null
    private var loadGeneration = 0L

    /**
     * [preserveDismissed] reloads to hydrate the hidden tail: the current result and its metadata stay
     * in place until the new one is ready, and stay if the reload fails.
     */
    fun loadDuplicates(preserveDismissed: Boolean = false): Unit = synchronized(loadLock) {
        val generation = ++loadGeneration
        val previous = loadJob
        previous?.cancel()
        // Set before the coroutine starts so a second request sees the load in flight.
        state.update {
            it.copy(
                isLoading = true,
                hasStartedAnalysis = true,
                hiddenTailLoadFailed = if (preserveDismissed) it.hiddenTailLoadFailed else false,
            )
        }
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            // A superseded scan may be inside non-cancellable work; let it stop before starting another.
            withContext(NonCancellable) { previous?.join() }
            fun isCurrent() = synchronized(loadLock) { generation == loadGeneration }

            fun publishIfCurrent(transform: (State) -> State): Boolean = synchronized(loadLock) {
                if (generation != loadGeneration) return false
                state.update(transform)
                true
            }
            // Release the previous result before loading a new one so a near-full heap can be reclaimed
            // first, instead of holding both the old and new data sets at once.
            if (!preserveDismissed) {
                publishIfCurrent {
                    it.copy(
                        duplicateGroups = emptyMap(),
                        filteredDuplicateGroups = emptyMap(),
                        mangaCategories = emptyMap(),
                        mangaCategoryIdSets = emptyMap(),
                        mangaDownloadCounts = emptyMap(),
                        mangaReadCounts = emptyMap(),
                        selectionGroups = emptyList(),
                        allGroupIds = emptyMap(),
                        truncatedGroupExtraItems = emptyMap(),
                        precheckProgress = null,
                        scanGroupsTruncated = false,
                        scanTotalGroups = 0,
                        hiddenTailCapped = false,
                    )
                }
            }
            try {
                var truncated = false
                var listingTotalMatches = 0
                var scanGroupsTruncated = false
                var scanTotalGroups = 0
                var selectionGroups = emptyList<List<SelItem>>()
                var allGroupIds: Map<String, List<Long>> = emptyMap()
                var listingHiddenMetrics: List<MangaSelectionMetric> = emptyList()
                var hiddenTailCapped = false
                val groups = if (state.value.listingMode) {
                    val restriction = resolveListingCategoryRestriction(state.value)
                    val rawMetrics = mangaRepository.getFavoriteSelectionMetrics(restriction.dbCategoryIds)

                    // Resolve the DB-expressible half of the filter before truncating.
                    val libraryFilterIds = if (state.value.applyLibraryFilters) {
                        val snapshot = state.value.libraryFilterSnapshot
                        mangaRepository.getFavoriteIdsMatchingLibraryFilter(
                            excludedSourceIds = snapshot.excludedExtensions.toList(),
                            filterUnread = snapshot.filterUnread.toDbInt(),
                            filterStarted = snapshot.filterStarted.toDbInt(),
                            filterCompleted = snapshot.filterCompleted.toDbInt(),
                            filterNovel = snapshot.filterNovel.toDbInt(),
                            filterChapterCount = snapshot.filterChapterCount.toDbInt(),
                            chapterCountThreshold = snapshot.filterChapterCountThreshold.toLong(),
                            includedTagsCsv = buildIncludedTagsCsv(snapshot),
                        ).toHashSet()
                    } else {
                        null
                    }

                    // Restrict before truncating to LISTING_MAX, not after.
                    val restrictedMetrics = rawMetrics.filter { metric ->
                        (restriction.includedIds == null || metric.id in restriction.includedIds) &&
                            metric.id !in restriction.excludedIds &&
                            (libraryFilterIds == null || metric.id in libraryFilterIds)
                    }

                    // SQL tag check is a superset only; recheck precisely before truncation.
                    val needsTagRecheck = state.value.applyLibraryFilters &&
                        (
                            state.value.libraryFilterSnapshot.includedTags.isNotEmpty() ||
                                state.value.libraryFilterSnapshot.excludedTags.isNotEmpty() ||
                                state.value.libraryFilterSnapshot.filterNoTags != TriState.DISABLED
                            )
                    val metrics = if (needsTagRecheck && restrictedMetrics.size <= TAG_PRECISE_RECHECK_MAX) {
                        val snapshot = state.value.libraryFilterSnapshot
                        val total = restrictedMetrics.size
                        val precise = ArrayList<MangaSelectionMetric>(total)
                        var scanned = 0
                        restrictedMetrics.chunked(TAG_PRECHECK_CHUNK).forEach { chunk ->
                            val genreMap = mangaRepository.getGenresForIds(chunk.map { it.id })
                            chunk.forEach { metric ->
                                if (matchesTagFilter(genreMap[metric.id], snapshot)) precise.add(metric)
                            }
                            scanned += chunk.size
                            publishIfCurrent { it.copy(precheckProgress = scanned to total) }
                        }
                        precise
                    } else {
                        if (needsTagRecheck) {
                            logcat(LogPriority.WARN) {
                                "loadDuplicates: skipping precise tag recheck, " +
                                    "${restrictedMetrics.size} candidates exceeds $TAG_PRECISE_RECHECK_MAX"
                            }
                        }
                        restrictedMetrics
                    }
                    // filterDownloaded has no DB column to prefilter on; it isn't covered by
                    // getFavoriteIdsMatchingLibraryFilter, so it must be rechecked here against the
                    // rest of the filters, same as the tag recheck above.
                    val filterDownloaded = state.value.libraryFilterSnapshot.filterDownloaded
                    val downloadFilteredMetrics = if (state.value.applyLibraryFilters &&
                        filterDownloaded != TriState.DISABLED
                    ) {
                        val metricMangas = metrics.map {
                            Manga.create().copy(id = it.id, source = it.source, title = it.title)
                        }
                        val downloadCounts = downloadManager.getDownloadCounts(metricMangas)
                        metrics.filterIndexed { index, metric ->
                            val manga = metricMangas[index]
                            applyFilter(filterDownloaded) {
                                manga.isLocal() || manga.isLocalNovel() || (downloadCounts[metric.id] ?: 0) > 0
                            }
                        }
                    } else {
                        metrics
                    }
                    truncated = downloadFilteredMetrics.size > LISTING_MAX
                    listingTotalMatches = downloadFilteredMetrics.size
                    // groupKey is plain-title only (getFavoriteSelectionMetrics deliberately skips the
                    // alternative_titles column to stay primitive-only across a whole library); a manga
                    // matched only via an alt title, per findGroupedByIds's union-find, groups differently
                    // here than in the displayed groups. Accepted tradeoff: rare edge case vs. decoding a
                    // heavy text column for every favorite in listing mode.
                    selectionGroups = downloadFilteredMetrics.groupBy { it.groupKey }
                        .map { (_, items) -> items.map { SelItem(it.id, it.source, it.chapterCount, it.readCount) } }
                    val hiddenMetrics = downloadFilteredMetrics.drop(LISTING_MAX)
                    if (hiddenMetrics.size > LISTING_HIDDEN_METRICS_MAX) {
                        logcat(LogPriority.WARN) {
                            "loadDuplicates: listing hidden tail (${hiddenMetrics.size}) exceeds " +
                                "$LISTING_HIDDEN_METRICS_MAX, some entries won't have real download counts"
                        }
                    }
                    listingHiddenMetrics = hiddenMetrics.take(LISTING_HIDDEN_METRICS_MAX)
                    findDuplicateNovels.findGroupedByIds(downloadFilteredMetrics.take(LISTING_MAX).map { it.id })
                } else {
                    val scanResult: DuplicateScanResult = findDuplicateNovels.findDuplicatesGrouped(
                        state.value.matchMode,
                        state.value.blankTitleFilter,
                    )
                    allGroupIds = scanResult.allGroupIds
                    scanGroupsTruncated = scanResult.truncated
                    scanTotalGroups = scanResult.totalGroups
                    scanResult.displayGroups
                }

                val allMangaItems = groups.values.flatten()
                val allMangaIds = allMangaItems.map { it.manga.id }.distinct()

                val mangaCategoriesMap = getCategories.awaitForMangas(allMangaIds)
                val mangaCategoryIdSets = categoryIdSets(allMangaIds, mangaCategoriesMap)

                // Cover sources of the whole selection set, not just the displayed page, so content-type
                // and source-priority selection are correct beyond the materialized rows.
                val allSourceIds = (allMangaItems.map { it.manga.source } + selectionGroups.flatten().map { it.source })
                    .distinct()
                val novelSourceIds = allSourceIds.filter { sourceId ->
                    sourceManager.getOrStub(sourceId).isNovelSource()
                }.toSet()

                val sourceTypeMap = allSourceIds.associateWith { sourceId ->
                    classifySourceType(sourceId)
                }

                // Listing mode's selection set reaches past the materialized LISTING_MAX rows (see
                // selectionItemGroups), so highest/lowest-download selection needs real counts for the
                // hidden tail too, not just the materialized page.
                val downloadCounts = if (listingHiddenMetrics.isEmpty()) {
                    downloadManager.getDownloadCounts(allMangaItems.map { it.manga })
                } else {
                    val hiddenStubs = listingHiddenMetrics.map {
                        Manga.create().copy(id = it.id, source = it.source, title = it.title)
                    }
                    downloadManager.getDownloadCounts(allMangaItems.map { it.manga } + hiddenStubs)
                }

                val readCounts = allMangaItems.associate { it.manga.id to it.readCount.toInt() }

                // Nothing in this hydration feeds anywhere unless the hidden tail is actually
                // selectable (see canIncludeHiddenTail); skip the extra pass entirely otherwise,
                // since a filtered/search view re-runs loadDuplicates on every toggle.
                val materializedIds = allMangaItems.mapTo(HashSet()) { it.manga.id }
                val canIncludeHidden = state.value.canIncludeHiddenTail
                val hiddenTailSkipped = !canIncludeHidden &&
                    allGroupIds.values.any { ids -> ids.any { it !in materializedIds } }
                val truncatedGroupExtraItems = if (!canIncludeHidden) {
                    emptyMap()
                } else {
                    // A group either has a materialized tail beyond the per-group display cap, or
                    // (if the total-group cap dropped it entirely) every one of its members is "hidden".
                    val hiddenIdsByGroup = allGroupIds.mapValues { (_, ids) ->
                        ids.filterNot { it in materializedIds }.distinct()
                    }.filterValues { it.isNotEmpty() }
                    val perGroupCapped = hiddenIdsByGroup.mapValues { (_, ids) ->
                        if (ids.size > HIDDEN_TAIL_METRICS_MAX) ids.take(HIDDEN_TAIL_METRICS_MAX) else ids
                    }
                    // Many small dropped groups can sum to as many ids as one big one; cap the total
                    // hydrated too, biggest tails first (same "worst offenders first" as the scan cap).
                    var hiddenRunningTotal = 0
                    val cappedHiddenIdsByGroup = LinkedHashMap<String, List<Long>>()
                    for (entry in perGroupCapped.entries.sortedByDescending { it.value.size }) {
                        val size = entry.value.size
                        if (cappedHiddenIdsByGroup.isNotEmpty() && hiddenRunningTotal + size > HIDDEN_TAIL_TOTAL_MAX) {
                            break
                        }
                        cappedHiddenIdsByGroup[entry.key] = entry.value
                        hiddenRunningTotal += size
                    }
                    if (cappedHiddenIdsByGroup.size < hiddenIdsByGroup.size ||
                        perGroupCapped.any { (k, v) -> v.size < hiddenIdsByGroup[k]?.size ?: 0 }
                    ) {
                        hiddenTailCapped = true
                        logcat(LogPriority.WARN) {
                            "loadDuplicates: hidden tail exceeds caps ($HIDDEN_TAIL_METRICS_MAX/group, " +
                                "$HIDDEN_TAIL_TOTAL_MAX total), some entries won't be selectable"
                        }
                    }
                    if (cappedHiddenIdsByGroup.isEmpty()) {
                        emptyMap()
                    } else {
                        val allHiddenIds = cappedHiddenIdsByGroup.values.flatten().distinct()
                        val metrics = mangaRepository.getSelectionMetricsForIds(allHiddenIds)
                        val hiddenDownloadCounts = downloadManager.getDownloadCounts(
                            metrics.map { Manga.create().copy(id = it.id, source = it.source, title = it.title) },
                        )
                        val metricsById = metrics.associateBy { it.id }
                        cappedHiddenIdsByGroup.mapValues { (_, ids) ->
                            ids.mapNotNull { id ->
                                metricsById[id]?.let {
                                    SelItem(
                                        it.id,
                                        it.source,
                                        it.chapterCount,
                                        it.readCount,
                                        hiddenDownloadCounts[it.id] ?: 0,
                                    )
                                }
                            }
                        }
                    }
                }

                val hiddenTailIds = truncatedGroupExtraItems.values.flatten().map { it.id }.distinct()
                val hiddenTailCategoryIdSets = if (hiddenTailIds.isEmpty()) {
                    emptyMap()
                } else {
                    try {
                        categoryIdSets(hiddenTailIds, getCategories.awaitForMangas(hiddenTailIds))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.WARN, e) { "Hidden-tail category lookup failed" }
                        emptyMap()
                    }
                }
                val published = publishIfCurrent {
                    it.copy(
                        duplicateGroups = groups,
                        mangaCategories = mangaCategoriesMap,
                        mangaCategoryIdSets = mangaCategoryIdSets + hiddenTailCategoryIdSets,
                        novelSourceIds = novelSourceIds,
                        sourceTypeMap = sourceTypeMap,
                        hiddenTailCapped = hiddenTailCapped,
                        hiddenTailSkipped = hiddenTailSkipped,
                        mangaDownloadCounts = downloadCounts,
                        mangaReadCounts = readCounts,
                        pinnedSourceIds = pinnedSourceIds,
                        dismissedGroups = if (preserveDismissed) it.dismissedGroups else emptySet(),
                        isLoading = false,
                        listingTruncated = truncated,
                        listingTotalMatches = listingTotalMatches,
                        scanGroupsTruncated = scanGroupsTruncated,
                        scanTotalGroups = scanTotalGroups,
                        selectionGroups = selectionGroups,
                        allGroupIds = allGroupIds,
                        truncatedGroupExtraItems = truncatedGroupExtraItems,
                        precheckProgress = null,
                    )
                }
                if (published) recomputeFiltered()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isCurrent()) return@launch
                logcat(LogPriority.ERROR, e) { "loadDuplicates failed" }
                if (preserveDismissed) {
                    if (publishIfCurrent { it.copy(isLoading = false, hiddenTailLoadFailed = true) }) {
                        recomputeFiltered()
                    }
                    return@launch
                }
                publishIfCurrent {
                    it.copy(
                        duplicateGroups = emptyMap(),
                        filteredDuplicateGroups = emptyMap(),
                        isLoading = false,
                        precheckProgress = null,
                        listingTruncated = false,
                        listingTotalMatches = 0,
                        scanGroupsTruncated = false,
                        scanTotalGroups = 0,
                        selectionGroups = emptyList(),
                        allGroupIds = emptyMap(),
                        truncatedGroupExtraItems = emptyMap(),
                    )
                }
            }
        }
    }

    /** Listing-mode category restriction, resolved before truncation. */
    private data class ListingCategoryRestriction(
        val dbCategoryIds: List<Long> = emptyList(),
        val includedIds: Set<Long>? = null,
        val excludedIds: Set<Long> = emptySet(),
    )

    private suspend fun resolveListingCategoryRestriction(state: State): ListingCategoryRestriction {
        val hasInclude = state.selectedCategoryFilters.isNotEmpty()
        val hasExclude = state.excludedCategoryFilters.isNotEmpty()
        if (!hasInclude && !hasExclude) return ListingCategoryRestriction()

        val hasUncategorized = UNCATEGORIZED_ID in state.selectedCategoryFilters
        val simpleInclude = state.selectedCategoryFilters.filter { it != UNCATEGORIZED_ID }

        // Fast path: the existing DB-side join already covers this exactly.
        if (!hasUncategorized && !hasExclude && state.categoryIncludeMode == CategoryIncludeMode.ANY) {
            return ListingCategoryRestriction(dbCategoryIds = simpleInclude)
        }

        var includedIds: Set<Long>? = null
        if (hasInclude) {
            val sets = state.selectedCategoryFilters.map { mangaRepository.getFavoriteIdsForCategory(it).toHashSet() }
            includedIds = when (state.categoryIncludeMode) {
                CategoryIncludeMode.ANY -> sets.fold(HashSet()) { acc, s -> acc.apply { addAll(s) } }
                CategoryIncludeMode.ALL -> sets.reduceOrNull { a, b -> (a intersect b).toHashSet() } ?: emptySet()
            }
        }
        val excludedIds = if (hasExclude) {
            state.excludedCategoryFilters.flatMapTo(HashSet()) { mangaRepository.getFavoriteIdsForCategory(it) }
        } else {
            emptySet()
        }
        return ListingCategoryRestriction(includedIds = includedIds, excludedIds = excludedIds)
    }

    private fun selectionItemGroups(state: State): List<List<SelItem>> {
        // A reload replaces the groups and hidden tail; selecting from the old ones could miss entries.
        if (state.isLoading) return emptyList()
        return if (state.listingMode) {
            val novelIds = state.novelSourceIds
            val downloadCounts = state.mangaDownloadCounts
            // Selection items carry no title, so a search limits selection to the matching loaded rows.
            val searchMatchIds = if (state.searchQuery.isBlank()) {
                null
            } else {
                state.filteredDuplicateGroups.values.flatMapTo(HashSet()) { group -> group.map { it.manga.id } }
            }
            state.selectionGroups.mapNotNull { group ->
                val filtered = when (state.contentType) {
                    ContentType.ALL -> group
                    ContentType.MANGA -> group.filter { it.source !in novelIds }
                    ContentType.NOVEL -> group.filter { it.source in novelIds }
                }
                    .filter { searchMatchIds == null || it.id in searchMatchIds }
                    .map { item -> item.copy(downloadCount = downloadCounts[item.id] ?: item.downloadCount) }
                filtered.ifEmpty { null }
            }
        } else {
            val readCounts = state.mangaReadCounts
            val downloadCounts = state.mangaDownloadCounts
            val canIncludeHiddenTail = state.canIncludeHiddenTail
            val visible = state.filteredDuplicateGroups.map { (key, group) ->
                val materialized = group.map { entry ->
                    SelItem(
                        id = entry.manga.id,
                        source = entry.manga.source,
                        chapterCount = entry.chapterCount.toInt(),
                        readCount = readCounts[entry.manga.id] ?: entry.readCount.toInt(),
                        downloadCount = downloadCounts[entry.manga.id] ?: 0,
                    )
                }
                if (canIncludeHiddenTail) {
                    materialized + (state.truncatedGroupExtraItems[key] ?: emptyList())
                } else {
                    materialized
                }
            }
            if (!canIncludeHiddenTail) {
                visible
            } else {
                // Groups dropped entirely by the total-group cap have no materialized rows at all,
                // so they never show up in filteredDuplicateGroups above; their hidden tail IS the
                // whole group.
                val whollyHidden = state.truncatedGroupExtraItems
                    .filterKeys { it !in state.filteredDuplicateGroups && it !in state.dismissedGroups }
                    .values
                visible + whollyHidden
            }
        }
    }

    // Selection changes made while a bulk action runs; the action leaves those IDs as the user set them.
    private val bulkActionMutex = Mutex()
    private val touchedDuringBulk: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val pendingBulkActions = AtomicInteger(0)

    private inline fun updateState(transform: (State) -> State) {
        state.update { old ->
            transform(old).also { new ->
                if (pendingBulkActions.get() > 0 && new.selection !== old.selection) {
                    touchedDuringBulk += (old.selection - new.selection) + (new.selection - old.selection)
                }
            }
        }
    }

    /** [ids] is read before waiting for a running action, so a queued action keeps the confirmed selection. */
    private suspend fun <T> runBulkAction(
        ids: List<Long>,
        block: suspend (List<Long>) -> Pair<T, Set<Long>>,
    ): T {
        // Tracking spans queued actions too, so a change made while one waits is not undone by it.
        if (pendingBulkActions.getAndIncrement() == 0) touchedDuringBulk.clear()
        try {
            return bulkActionMutex.withLock {
                val (result, done) = block(ids)
                state.update { it.copy(selection = it.selection - (done - touchedDuringBulk)) }
                result
            }
        } finally {
            pendingBulkActions.decrementAndGet()
        }
    }

    fun setMatchMode(mode: DuplicateMatchMode) {
        if (mode != state.value.matchMode) {
            updateState { it.copy(matchMode = mode, selection = emptySet()) }
            if (state.value.hasStartedAnalysis) loadDuplicates()
        }
    }

    fun setContentType(contentType: ContentType) {
        updateState { it.copy(contentType = contentType, selection = emptySet()) }
        recomputeFiltered()
    }

    fun setListingMode(enabled: Boolean) {
        if (enabled == state.value.listingMode) return
        updateState { it.copy(listingMode = enabled, selection = emptySet()) }
        if (state.value.hasStartedAnalysis) loadDuplicates()
    }

    fun setBlankTitleFilter(filter: BlankTitleFilter) {
        if (filter == state.value.blankTitleFilter) return
        updateState { it.copy(blankTitleFilter = filter, selection = emptySet()) }
        if (state.value.hasStartedAnalysis) loadDuplicates()
    }

    fun toggleCategoryFilter(categoryId: Long) {
        updateState { state ->
            when {
                // Currently included → move to excluded
                categoryId in state.selectedCategoryFilters -> state.copy(
                    selectedCategoryFilters = state.selectedCategoryFilters - categoryId,
                    excludedCategoryFilters = state.excludedCategoryFilters + categoryId,
                )
                // Currently excluded → remove filter
                categoryId in state.excludedCategoryFilters -> state.copy(
                    excludedCategoryFilters = state.excludedCategoryFilters - categoryId,
                )
                // Not filtered → include
                else -> state.copy(
                    selectedCategoryFilters = state.selectedCategoryFilters + categoryId,
                )
            }
        }
        refreshAfterCategoryChange()
    }

    fun clearCategoryFilters() {
        updateState { it.copy(selectedCategoryFilters = emptySet(), excludedCategoryFilters = emptySet()) }
        refreshAfterCategoryChange()
    }

    fun setCategoryIncludeMode(mode: CategoryIncludeMode) {
        updateState { it.copy(categoryIncludeMode = mode) }
        refreshAfterCategoryChange()
    }

    fun setFilterByGroupCategory(filter: Boolean) {
        updateState { it.copy(filterByGroupCategory = filter) }
        refreshAfterCategoryChange()
    }

    fun setApplyLibraryFilters(enabled: Boolean) {
        updateState { state ->
            state.copy(
                applyLibraryFilters = enabled,
                libraryFilterSnapshot = if (enabled) captureLibraryFilterSnapshot() else state.libraryFilterSnapshot,
                selection = emptySet(),
            )
        }
        if (!state.value.hasStartedAnalysis) return
        // Library filters bound the listing materialization and selectionGroups the same way
        // category filters do, so a change must reload rather than just recompute in-memory.
        if (state.value.listingMode) loadDuplicates() else recomputeFiltered()
    }

    private fun TriState.toDbInt(): Long = when (this) {
        TriState.DISABLED -> 0L
        TriState.ENABLED_IS -> 1L
        TriState.ENABLED_NOT -> 2L
    }

    /** U+001F-joined lowercased included tags, ASCII-only, for the DB superset prefilter. */
    private fun buildIncludedTagsCsv(snapshot: LibraryFilterSnapshot): String {
        val incTags = snapshot.includedTags.map { it.trim() }.filter { it.isNotEmpty() }
        val allAscii = incTags.all { tag -> tag.all { it.code < 128 } }
        return if (incTags.isNotEmpty() && allAscii) incTags.joinToString("\u001F") { it.lowercase() } else ""
    }

    private fun captureLibraryFilterSnapshot(): LibraryFilterSnapshot {
        val snapshot = LibraryFilterSnapshot(
            filterDownloaded = libraryPreferences.filterDownloaded.get(),
            filterUnread = libraryPreferences.filterUnread.get(),
            filterStarted = libraryPreferences.filterStarted.get(),
            filterCompleted = libraryPreferences.filterCompleted.get(),
            filterNovel = libraryPreferences.filterNovel().get(),
            filterChapterCount = libraryPreferences.filterChapterCount().get(),
            filterChapterCountThreshold = libraryPreferences.filterChapterCountThreshold.get(),
            includedTags = libraryPreferences.includedTags.get(),
            excludedTags = libraryPreferences.excludedTags.get(),
            filterNoTags = libraryPreferences.filterNoTags().get(),
            tagIncludeModeAnd = libraryPreferences.tagIncludeMode.get(),
            tagExcludeModeAnd = libraryPreferences.tagExcludeMode.get(),
            tagCaseSensitive = libraryPreferences.tagCaseSensitive.get(),
            excludedExtensions = libraryPreferences.excludedExtensions.get().mapNotNullTo(HashSet()) {
                it.toLongOrNull()
            },
        )
        return snapshot
    }

    fun setSortMode(mode: SortMode) {
        updateState { it.copy(sortMode = mode) }
        recomputeFiltered()
    }

    fun toggleShowFullUrls() {
        updateState { it.copy(showFullUrls = !it.showFullUrls) }
    }

    fun toggleSelection(mangaId: Long) {
        updateState { state ->
            val newSelection = if (mangaId in state.selection) {
                state.selection - mangaId
            } else {
                state.selection + mangaId
            }
            state.copy(selection = newSelection)
        }
    }

    fun clearSelection() {
        updateState { it.copy(selection = emptySet()) }
    }

    fun invertSelection() {
        updateState { state ->
            val allIds = selectionItemGroups(state).flatMapTo(HashSet()) { group -> group.map { it.id } }
            state.copy(selection = allIds - state.selection)
        }
    }

    fun selectAllDuplicates() {
        updateState { state ->
            val allIds = selectionItemGroups(state).flatMapTo(HashSet()) { group -> group.map { it.id } }
            state.copy(selection = allIds)
        }
    }

    fun selectAllExceptFirst() {
        updateState { state ->
            val ids = selectionItemGroups(state).flatMapTo(HashSet()) { group -> group.drop(1).map { it.id } }
            state.copy(selection = ids)
        }
    }

    /**
     * Select the pinned source novel in each group (the one from a pinned source).
     * If no pinned source in a group, selects the first novel.
     */
    fun selectPinnedInGroups() {
        val pinned = pinnedSourceIds
        updateState { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                (group.firstOrNull { it.source in pinned } ?: group.firstOrNull())?.id
            }
            state.copy(selection = ids)
        }
    }

    /**
     * Select all novels except those from pinned sources in each group.
     * Useful to keep pinned sources and delete the rest.
     */
    fun selectNonPinnedInGroups() {
        val pinned = pinnedSourceIds
        updateState { state ->
            val ids = selectionItemGroups(state)
                .flatMapTo(HashSet()) { group -> group.filter { it.source !in pinned }.map { it.id } }
            state.copy(selection = ids)
        }
    }

    fun selectLowestChapterCount() {
        updateState { state ->
            val ids = selectionItemGroups(state)
                .mapNotNullTo(HashSet()) { group -> group.minByOrNull { it.chapterCount }?.id }
            state.copy(selection = ids)
        }
    }

    fun selectHighestChapterCount() {
        updateState { state ->
            val ids = selectionItemGroups(state)
                .mapNotNullTo(HashSet()) { group -> group.maxByOrNull { it.chapterCount }?.id }
            state.copy(selection = ids)
        }
    }

    fun selectLowestDownloadCount() {
        updateState { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.downloadCount > 0 }.minByOrNull { it.downloadCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectHighestDownloadCount() {
        updateState { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.downloadCount > 0 }.maxByOrNull { it.downloadCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectLowestReadCount() {
        updateState { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.readCount > 0 }.minByOrNull { it.readCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectHighestReadCount() {
        updateState { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.readCount > 0 }.maxByOrNull { it.readCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectGroup(groupTitle: String) {
        val snapshot = state.value
        val group = snapshot.filteredDuplicateGroups[groupTitle] ?: return
        val hiddenTailIds = if (snapshot.canIncludeHiddenTail) {
            snapshot.truncatedGroupExtraItems[groupTitle]?.map { it.id } ?: emptyList()
        } else {
            emptyList()
        }
        val groupIds = (group.map { it.manga.id } + hiddenTailIds).toSet()
        updateState { state ->
            val allSelected = groupIds.isNotEmpty() && state.selection.containsAll(groupIds)
            val newSelection = if (allSelected) state.selection - groupIds else state.selection + groupIds
            state.copy(selection = newSelection)
        }
    }

    fun dismissGroup(groupTitle: String) {
        val snapshot = state.value
        val group = snapshot.duplicateGroups[groupTitle]
        val hiddenTailIds = snapshot.truncatedGroupExtraItems[groupTitle]?.map { it.id } ?: emptyList()
        val groupIds = (group?.map { it.manga.id }.orEmpty() + hiddenTailIds).toSet()
        updateState { state ->
            state.copy(
                dismissedGroups = state.dismissedGroups + groupTitle,
                selection = state.selection - groupIds,
            )
        }
        recomputeFiltered()
    }

    /**
     * Classify a source by type: JS, KT, CUSTOM, LOCAL, or STUB.
     */
    private suspend fun classifySourceType(sourceId: Long): SourceType {
        val source = sourceManager.get(sourceId) ?: return SourceType.STUB
        return when {
            source.isLocal() -> SourceType.LOCAL
            source is CustomNovelSource -> SourceType.CUSTOM
            source is JsSource -> SourceType.JS
            else -> SourceType.KT
        }
    }

    fun setSourcePriority(type: SourceType, priority: Int) {
        val newMap = state.value.sourcePriorities + (type to priority)
        updateState { state ->
            state.copy(sourcePriorities = newMap)
        }
        // Persist to preferences
        val serialized = newMap.entries
            .filter { it.value != 0 }
            .joinToString(";") { "${it.key.name}:${it.value}" }
        libraryPreferences.sourceTypePriorities.set(serialized)
        recomputeFiltered()
    }

    /**
     * Select the lowest-priority source entry in each duplicate group.
     * This keeps the highest-priority entry and marks the rest for deletion.
     */
    fun selectLowestSourcePriority() {
        updateState { state ->
            val ids = selectionItemGroups(state).flatMapTo(HashSet()) { group ->
                if (group.size < 2) {
                    emptyList()
                } else {
                    group.sortedByDescending { state.getSourcePriority(it.source) }.drop(1).map { it.id }
                }
            }
            state.copy(selection = ids)
        }
    }

    /**
     * Select the highest-priority source entry in each duplicate group.
     */
    fun selectHighestSourcePriority() {
        updateState { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.maxByOrNull { state.getSourcePriority(it.source) }?.id
            }
            state.copy(selection = ids)
        }
    }

    suspend fun getSelectedUrls(): List<String> {
        val selectedIds = state.value.selection.toList()
        if (selectedIds.isEmpty()) return emptyList()
        return mangaRepository.getMangaWithCountsLight(selectedIds)
            .map { mangaWithCount ->
                val manga = mangaWithCount.manga
                val url = manga.url
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    url
                } else {
                    when (val source = sourceManager.getOrStub(manga.source)) {
                        is HttpSource -> try {
                            source.getMangaUrl(manga.toSManga())
                        } catch (_: Exception) {
                            source.baseUrl + url
                        }
                        else -> url
                    }
                }
            }
    }

    fun openDeleteDialog() {
        updateState { it.copy(showDeleteDialog = true) }
    }

    fun closeDeleteDialog() {
        updateState { it.copy(showDeleteDialog = false) }
    }

    fun openMoveToCategoryDialog() {
        updateState { it.copy(showMoveToCategoryDialog = true) }
    }

    fun closeMoveToCategoryDialog() {
        updateState { it.copy(showMoveToCategoryDialog = false) }
    }

    fun selectionContainsLocalManga(): Boolean {
        // The groups are unavailable mid-reload; assume local entries so downloads are never offered for them.
        if (state.value.isLoading) return true
        val selectedIds = state.value.selection
        return selectionItemGroups(state.value).any { group ->
            group.any { it.id in selectedIds && it.source == LocalSource.ID }
        }
    }

    suspend fun deleteSelected(
        removeFromLibrary: Boolean,
        deleteDownloads: Boolean,
        clearChaptersFromDb: Boolean,
        deleteTranslations: Boolean,
        clearCovers: Boolean,
        clearDescriptions: Boolean,
        clearTags: Boolean,
    ): Boolean = runBulkAction(state.value.selection.toList()) { selectedIdList ->
        withContext(Dispatchers.IO) {
            val failedIds = mutableSetOf<Long>()
            val selectedManga = mangaRepository.getMangaWithCountsLight(selectedIdList).map { it.manga }
            if (deleteDownloads) {
                selectedManga.forEach { manga ->
                    try {
                        val source = sourceManager.get(manga.source) ?: run {
                            if (!downloadManager.awaitDownloadCacheReady() ||
                                downloadManager.getDownloadCount(manga) > 0
                            ) {
                                failedIds += manga.id
                            }
                            return@forEach
                        }
                        if (!downloadManager.deleteMangas(listOf(manga), source)) failedIds += manga.id
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failedIds += manga.id
                        logcat(LogPriority.ERROR) { "Error deleting downloads for manga ${manga.id}: ${e.message}" }
                    }
                }
            }

            if (deleteTranslations) {
                selectedManga.forEach { manga ->
                    try {
                        translatedChapterRepository.deleteAllForManga(
                            sourceManager.getOrStub(manga.source).toString(),
                            manga.title,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failedIds += manga.id
                        logcat(LogPriority.ERROR) { "Error deleting translations for manga ${manga.id}: ${e.message}" }
                    }
                }
            }

            val clearOperations = buildList {
                if (clearChaptersFromDb) add(LibraryClearJob.OP_CLEAR_CHAPTERS)
                if (clearCovers) add(LibraryClearJob.OP_CLEAR_COVERS)
                if (clearDescriptions) add(LibraryClearJob.OP_CLEAR_DESCRIPTIONS)
                if (clearTags) add(LibraryClearJob.OP_CLEAR_TAGS)
            }
            val app = appContext
            LibraryClearJob.start(app, selectedIdList, clearOperations)?.let { workId ->
                // Selection is only released once the cleanup it asked for has actually run.
                if (!LibraryClearJob.awaitResult(app, workId)) failedIds += selectedIdList
            }

            if (removeFromLibrary) {
                // A manga whose cleanup failed stays in the library so it can be retried here.
                val removable = selectedIdList.filterNot { it in failedIds }
                val unfavorited = mutableSetOf<Long>()
                removable.chunked(100).forEach { batch ->
                    try {
                        val ok = mangaRepository.updateAll(
                            batch.map { tachiyomi.domain.manga.model.MangaUpdate(it) { favoriteAt = null } },
                        )
                        if (ok) unfavorited += batch else failedIds += batch
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failedIds += batch
                        logcat(LogPriority.ERROR) { "Error batch updating manga favorites: ${e.message}" }
                    }
                }
                selectedManga.filter { it.id in unfavorited }.forEach { it.removeCovers(coverCache) }
            }

            loadDuplicates()
            failedIds.isEmpty() to selectedIdList.filterNot { it in failedIds }.toSet()
        }
    }

    /** @return true if every requested category change persisted. */
    suspend fun moveSelectedToCategories(addCategories: List<Long>, removeCategories: List<Long>): Boolean =
        runBulkAction(state.value.selection.toList()) { selectedIds ->
            withContext(Dispatchers.IO) {
                val addOk = if (addCategories.isNotEmpty()) {
                    setMangaCategories.add(selectedIds, addCategories, skipRefresh = true)
                } else {
                    true
                }
                val removeOk = if (removeCategories.isNotEmpty()) {
                    setMangaCategories.remove(selectedIds, removeCategories, skipRefresh = true)
                } else {
                    true
                }
                setMangaCategories.refreshLibrary()
                loadDuplicates()
                val ok = addOk && removeOk
                ok to if (ok) selectedIds.toSet() else emptySet()
            }
        }

    companion object {
        const val LISTING_MAX = 2000
        private const val LISTING_HIDDEN_METRICS_MAX = 20_000
        private const val UNCATEGORIZED_ID = 0L
        private const val TAG_PRECISE_RECHECK_MAX = 200_000
        private const val TAG_PRECHECK_CHUNK = 2000
        private const val HIDDEN_TAIL_METRICS_MAX = 20_000
        private const val HIDDEN_TAIL_TOTAL_MAX = 200_000

        internal fun categoryIdSets(
            mangaIds: Collection<Long>,
            categories: Map<Long, List<Category>>,
        ): Map<Long, Set<Long>> =
            mangaIds.associateWith { id ->
                categories[id].orEmpty().map { it.id }.toSet().ifEmpty { setOf(UNCATEGORIZED_ID) }
            }

        fun matchesTagFilter(genre: List<String>?, snapshot: LibraryFilterSnapshot): Boolean {
            if (snapshot.includedTags.isEmpty() &&
                snapshot.excludedTags.isEmpty() &&
                snapshot.filterNoTags == TriState.DISABLED
            ) {
                return true
            }

            val mangaTags = genre.orEmpty()

            if (snapshot.filterNoTags != TriState.DISABLED) {
                val hasNoTags = mangaTags.none { it.isNotBlank() }
                when (snapshot.filterNoTags) {
                    TriState.ENABLED_IS -> if (!hasNoTags) return false
                    TriState.ENABLED_NOT -> if (hasNoTags) return false
                    TriState.DISABLED -> {}
                }
            }

            fun normalize(tag: String) = tag.trim().let { if (snapshot.tagCaseSensitive) it else it.lowercase() }
            val normalizedIncluded = snapshot.includedTags.mapTo(HashSet()) { normalize(it) }
            val normalizedExcluded = snapshot.excludedTags.mapTo(HashSet()) { normalize(it) }

            if (normalizedExcluded.isNotEmpty()) {
                val hasExcludedTag = if (snapshot.tagExcludeModeAnd) {
                    normalizedExcluded.all { excludedTag -> mangaTags.any { normalize(it) == excludedTag } }
                } else {
                    mangaTags.any { normalize(it) in normalizedExcluded }
                }
                if (hasExcludedTag) return false
            }

            if (normalizedIncluded.isNotEmpty()) {
                val hasIncludedTag = if (snapshot.tagIncludeModeAnd) {
                    normalizedIncluded.all { includedTag -> mangaTags.any { normalize(it) == includedTag } }
                } else {
                    mangaTags.any { normalize(it) in normalizedIncluded }
                }
                if (!hasIncludedTag) return false
            }

            return true
        }
    }
}
