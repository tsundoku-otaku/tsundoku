package eu.kanade.tachiyomi.ui.library.duplicate

import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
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
import tachiyomi.source.local.isLocal
import tachiyomi.source.local.isLocalNovel
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class DuplicateDetectionViewModel(
    private val findDuplicateNovels: FindDuplicateNovels = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val libraryPreferences: tachiyomi.domain.library.service.LibraryPreferences = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val translatedChapterRepository: TranslatedChapterRepository = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
) : StateViewModel<DuplicateDetectionViewModel.State>(State()) {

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
        val title: String = "",
        val categoryIds: Set<Long> = emptySet(),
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
        /** Set when the last scan had a hidden tail it did not hydrate because library filters were on. */
        val hiddenTailSkipped: Boolean = false,
        /** (scanned, total) while the precise tag recheck is running over a large candidate set. */
        val precheckProgress: Pair<Int, Int>? = null,
    ) {

        /**
         * Whether a truncated group's hidden tail is hydrated and selectable. [SelItem] carries enough
         * to re-check search, content type and category per item, but not the genre/status/isLocal
         * data [matchesLibraryFilters] needs, so library filters still exclude the tail entirely.
         * Single source of truth shared by the selection logic and the "Showing X of Y" UI hint.
         */
        val canIncludeHiddenTail: Boolean
            get() = !applyLibraryFilters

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
                            novels.maxOfOrNull { it.manga.dateAdded } ?: 0L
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
            mutableState.update { state ->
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
            mutableState.update { state ->
                state.copy(specificSourcePriorities = specificMap)
            }
        }
    }

    private fun loadCategories() {
        viewModelScope.launch(Dispatchers.IO) {
            val categories = getCategories.await()
            mutableState.update { it.copy(categories = categories) }
        }
    }

    // Category filters bound the listing materialization, so a change must reload; duplicate mode has
    // everything in memory already and only needs to recompute.
    private fun refreshAfterCategoryChange() {
        if (state.value.listingMode) loadDuplicates() else recomputeFiltered()
    }

    private fun recomputeFiltered() {
        mutableState.update { it.copy(filteredDuplicateGroups = it.computeFilteredGroups()) }
    }

    fun setSearchQuery(query: String) {
        mutableState.update { it.copy(searchQuery = query) }
        recomputeFiltered()
    }

    fun loadDuplicates(preserveDismissed: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            // Release the previous result before loading a new one so a near-full heap can be reclaimed
            // first, instead of holding both the old and new data sets at once.
            mutableState.update {
                it.copy(
                    isLoading = true,
                    hasStartedAnalysis = true,
                    duplicateGroups = emptyMap(),
                    filteredDuplicateGroups = emptyMap(),
                    mangaCategories = emptyMap(),
                    mangaCategoryIdSets = emptyMap(),
                    mangaDownloadCounts = emptyMap(),
                    mangaReadCounts = emptyMap(),
                    selectionGroups = emptyList(),
                    allGroupIds = emptyMap(),
                    truncatedGroupExtraItems = emptyMap(),
                    hiddenTailSkipped = false,
                    precheckProgress = null,
                    scanGroupsTruncated = false,
                    scanTotalGroups = 0,
                )
            }
            try {
                var truncated = false
                var listingTotalMatches = 0
                var scanGroupsTruncated = false
                var scanTotalGroups = 0
                var selectionGroups = emptyList<List<SelItem>>()
                var allGroupIds: Map<String, List<Long>> = emptyMap()
                var listingHiddenMetrics: List<MangaSelectionMetric> = emptyList()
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
                            mutableState.update { it.copy(precheckProgress = scanned to total) }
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
                        val metricMangas = metrics.map { Manga.create().copy(id = it.id, source = it.source, title = it.title) }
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
                        .map { (_, items) -> items.map { SelItem(it.id, it.source, it.chapterCount, it.readCount, title = it.title) } }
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
                // selectable (see canIncludeHiddenTail), so skip the extra pass entirely otherwise.
                val hydrateTail = state.value.canIncludeHiddenTail
                val truncatedGroupExtraItems: Map<String, List<SelItem>> = if (!hydrateTail) {
                    emptyMap()
                } else {
                    try {
                        val materializedIds = allMangaItems.mapTo(HashSet()) { it.manga.id }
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
                                continue
                            }
                            cappedHiddenIdsByGroup[entry.key] = entry.value
                            hiddenRunningTotal += size
                        }
                        if (cappedHiddenIdsByGroup.size < hiddenIdsByGroup.size ||
                            perGroupCapped.any { (k, v) -> v.size < hiddenIdsByGroup[k]?.size ?: 0 }
                        ) {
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
                            val hiddenCategoryIdSets = categoryIdSets(
                                allHiddenIds,
                                getCategories.awaitForMangas(allHiddenIds),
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
                                            it.title,
                                            hiddenCategoryIdSets.getValue(it.id),
                                        )
                                    }
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The scanned groups stay usable; only the hidden tail drops out of bulk actions.
                        logcat(LogPriority.WARN, e) { "loadDuplicates: hidden tail hydration failed" }
                        emptyMap()
                    }
                }
                val hiddenTailItems = truncatedGroupExtraItems.values.flatten()

                val mangaCategoriesMap = getCategories.awaitForMangas(allMangaIds)
                val listingHiddenIds = listingHiddenMetrics.map { it.id }
                val listingHiddenCategoryIdSets = if (listingHiddenIds.isEmpty()) {
                    emptyMap()
                } else {
                    try {
                        categoryIdSets(listingHiddenIds, getCategories.awaitForMangas(listingHiddenIds))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.WARN, e) { "loadDuplicates: listing hidden category lookup failed" }
                        emptyMap()
                    }
                }
                val mangaCategoryIdSets = categoryIdSets(allMangaIds, mangaCategoriesMap) +
                    hiddenTailItems.associate { it.id to it.categoryIds } +
                    listingHiddenCategoryIdSets

                // Cover sources of the whole selection set, not just the displayed page, so content-type
                // and source-priority selection are correct beyond the materialized rows.
                val allSourceIds = (
                    allMangaItems.map { it.manga.source } +
                        selectionGroups.flatten().map { it.source } +
                        hiddenTailItems.map { it.source }
                    ).distinct()
                val novelSourceIds = allSourceIds.filter { sourceId ->
                    sourceManager.getOrStub(sourceId).isNovelSource()
                }.toSet()

                val sourceTypeMap = allSourceIds.associateWith { sourceId ->
                    classifySourceType(sourceId)
                }

                mutableState.update {
                    it.copy(
                        duplicateGroups = groups,
                        mangaCategories = mangaCategoriesMap,
                        mangaCategoryIdSets = mangaCategoryIdSets,
                        novelSourceIds = novelSourceIds,
                        sourceTypeMap = sourceTypeMap,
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
                        hiddenTailSkipped = !hydrateTail && !it.listingMode &&
                            allGroupIds.any { (key, ids) -> ids.size > (groups[key]?.size ?: 0) },
                        precheckProgress = null,
                    )
                }
                recomputeFiltered()
                // Library filters may have been turned off while this load skipped the hidden tail.
                reloadIfHiddenTailSkipped()
            } catch (e: Exception) {
                mutableState.update {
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
        return if (state.listingMode) {
            val novelIds = state.novelSourceIds
            val downloadCounts = state.mangaDownloadCounts
            val query = state.searchQuery.lowercase()
            state.selectionGroups.mapNotNull { group ->
                val filtered = when (state.contentType) {
                    ContentType.ALL -> group
                    ContentType.MANGA -> group.filter { it.source !in novelIds }
                    ContentType.NOVEL -> group.filter { it.source in novelIds }
                }
                    .filter { query.isBlank() || it.title.lowercase().contains(query) }
                    .map { item -> item.copy(downloadCount = downloadCounts[item.id] ?: item.downloadCount) }
                filtered.ifEmpty { null }
            }
        } else {
            if (!state.canIncludeHiddenTail) {
                return state.filteredDuplicateGroups.values.map { state.materialized(it) }
            }
            // A truncated group is judged on all its members, shown and hidden, the same way
            // computeFilteredGroups judges a fully shown one.
            val keys = (state.duplicateGroups.keys + state.truncatedGroupExtraItems.keys) - state.dismissedGroups
            keys.mapNotNull { key ->
                val shown = state.duplicateGroups[key]?.let { state.materialized(it) }.orEmpty()
                val hidden = state.truncatedGroupExtraItems[key].orEmpty()
                    .let { tail -> if (shown.isEmpty()) tail.sortedByDescending { it.chapterCount } else tail }
                (shown + hidden).takeIf { state.groupPassesFilters(key, it) }
                    ?.filter { state.passesContentType(it) }
                    ?.takeIf { it.size >= 2 }
            }
        }
    }

    private fun State.materialized(group: List<MangaWithChapterCount>) = group.map { entry ->
        SelItem(
            id = entry.manga.id,
            source = entry.manga.source,
            chapterCount = entry.chapterCount.toInt(),
            readCount = mangaReadCounts[entry.manga.id] ?: entry.readCount.toInt(),
            downloadCount = mangaDownloadCounts[entry.manga.id] ?: 0,
            title = entry.manga.title,
            categoryIds = mangaCategoryIdSets[entry.manga.id] ?: setOf(UNCATEGORIZED_ID),
        )
    }

    private fun State.passesContentType(item: SelItem): Boolean = when (contentType) {
        ContentType.ALL -> true
        ContentType.MANGA -> item.source !in novelSourceIds
        ContentType.NOVEL -> item.source in novelSourceIds
    }

    private fun State.groupPassesFilters(key: String, members: List<SelItem>): Boolean {
        if (searchQuery.isNotBlank()) {
            val query = searchQuery.lowercase()
            if (!key.lowercase().contains(query) && members.none { it.title.lowercase().contains(query) }) return false
        }
        val typed = members.filter { passesContentType(it) }
        if (typed.size < 2) return false
        if (selectedCategoryFilters.isEmpty() && excludedCategoryFilters.isEmpty()) return true
        // Members past the hydration cap were never checked, so an all-members test can't pass.
        if (!filterByGroupCategory) {
            val allIds = allGroupIds[key]
            if (allIds != null && allIds.size > members.size && allIds.toHashSet().size > members.size) return false
        }
        fun passes(item: SelItem): Boolean {
            val passesInclude = selectedCategoryFilters.isEmpty() || when (categoryIncludeMode) {
                CategoryIncludeMode.ANY -> item.categoryIds.any { it in selectedCategoryFilters }
                CategoryIncludeMode.ALL -> selectedCategoryFilters.all { it in item.categoryIds }
            }
            val passesExclude = excludedCategoryFilters.isEmpty() ||
                item.categoryIds.none { it in excludedCategoryFilters }
            return passesInclude && passesExclude
        }
        return if (filterByGroupCategory) typed.any(::passes) else typed.all(::passes)
    }

    fun setMatchMode(mode: DuplicateMatchMode) {
        if (mode != state.value.matchMode) {
            mutableState.update { it.copy(matchMode = mode, selection = emptySet()) }
            loadDuplicates()
        }
    }

    fun setContentType(contentType: ContentType) {
        mutableState.update { it.copy(contentType = contentType, selection = emptySet()) }
        recomputeFiltered()
    }

    fun setListingMode(enabled: Boolean) {
        if (enabled == state.value.listingMode) return
        mutableState.update { it.copy(listingMode = enabled, selection = emptySet()) }
        loadDuplicates()
    }

    fun setBlankTitleFilter(filter: BlankTitleFilter) {
        if (filter == state.value.blankTitleFilter) return
        mutableState.update { it.copy(blankTitleFilter = filter, selection = emptySet()) }
        loadDuplicates()
    }

    fun toggleCategoryFilter(categoryId: Long) {
        mutableState.update { state ->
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
        mutableState.update { it.copy(selectedCategoryFilters = emptySet(), excludedCategoryFilters = emptySet()) }
        refreshAfterCategoryChange()
    }

    fun setCategoryIncludeMode(mode: CategoryIncludeMode) {
        mutableState.update { it.copy(categoryIncludeMode = mode) }
        refreshAfterCategoryChange()
    }

    fun setFilterByGroupCategory(filter: Boolean) {
        mutableState.update { it.copy(filterByGroupCategory = filter) }
        refreshAfterCategoryChange()
    }

    fun setApplyLibraryFilters(enabled: Boolean) {
        mutableState.update { state ->
            state.copy(
                applyLibraryFilters = enabled,
                libraryFilterSnapshot = if (enabled) captureLibraryFilterSnapshot() else state.libraryFilterSnapshot,
                selection = emptySet(),
            )
        }
        // Library filters bound the listing materialization and selectionGroups the same way
        // category filters do, so a change must reload rather than just recompute in-memory.
        if (state.value.listingMode) {
            loadDuplicates()
        } else {
            recomputeFiltered()
            reloadIfHiddenTailSkipped()
        }
    }

    // The setter and the finishing scan both call this after their own state update, so whichever runs
    // second sees both changes, and clearing the flag atomically keeps it to one reload.
    private fun reloadIfHiddenTailSkipped() {
        var reload = false
        mutableState.update { state ->
            reload = state.hiddenTailSkipped && state.canIncludeHiddenTail && !state.listingMode
            if (reload) state.copy(hiddenTailSkipped = false) else state
        }
        if (reload) loadDuplicates(preserveDismissed = true)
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
        mutableState.update { it.copy(sortMode = mode) }
        recomputeFiltered()
    }

    fun toggleShowFullUrls() {
        mutableState.update { it.copy(showFullUrls = !it.showFullUrls) }
    }

    fun toggleSelection(mangaId: Long) {
        mutableState.update { state ->
            val newSelection = if (mangaId in state.selection) {
                state.selection - mangaId
            } else {
                state.selection + mangaId
            }
            state.copy(selection = newSelection)
        }
    }

    fun clearSelection() {
        mutableState.update { it.copy(selection = emptySet()) }
    }

    fun invertSelection() {
        mutableState.update { state ->
            val allIds = selectionItemGroups(state).flatMapTo(HashSet()) { group -> group.map { it.id } }
            state.copy(selection = allIds - state.selection)
        }
    }

    fun selectAllDuplicates() {
        mutableState.update { state ->
            val allIds = selectionItemGroups(state).flatMapTo(HashSet()) { group -> group.map { it.id } }
            state.copy(selection = allIds)
        }
    }

    fun selectAllExceptFirst() {
        mutableState.update { state ->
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
        mutableState.update { state ->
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
        mutableState.update { state ->
            val ids = selectionItemGroups(state)
                .flatMapTo(HashSet()) { group -> group.filter { it.source !in pinned }.map { it.id } }
            state.copy(selection = ids)
        }
    }

    fun selectLowestChapterCount() {
        mutableState.update { state ->
            val ids = selectionItemGroups(state)
                .mapNotNullTo(HashSet()) { group -> group.minByOrNull { it.chapterCount }?.id }
            state.copy(selection = ids)
        }
    }

    fun selectHighestChapterCount() {
        mutableState.update { state ->
            val ids = selectionItemGroups(state)
                .mapNotNullTo(HashSet()) { group -> group.maxByOrNull { it.chapterCount }?.id }
            state.copy(selection = ids)
        }
    }

    fun selectLowestDownloadCount() {
        mutableState.update { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.downloadCount > 0 }.minByOrNull { it.downloadCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectHighestDownloadCount() {
        mutableState.update { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.downloadCount > 0 }.maxByOrNull { it.downloadCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectLowestReadCount() {
        mutableState.update { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.readCount > 0 }.minByOrNull { it.readCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectHighestReadCount() {
        mutableState.update { state ->
            val ids = selectionItemGroups(state).mapNotNullTo(HashSet()) { group ->
                group.filter { it.readCount > 0 }.maxByOrNull { it.readCount }?.id
            }
            state.copy(selection = ids)
        }
    }

    fun selectGroup(groupTitle: String) {
        val snapshot = state.value
        val group = snapshot.filteredDuplicateGroups[groupTitle] ?: return
        val hiddenTail = snapshot.truncatedGroupExtraItems[groupTitle].orEmpty()
        val fullGroup = snapshot.materialized(snapshot.duplicateGroups[groupTitle].orEmpty()) + hiddenTail
        val hiddenTailIds = if (
            snapshot.canIncludeHiddenTail &&
            hiddenTail.isNotEmpty() &&
            snapshot.groupPassesFilters(groupTitle, fullGroup)
        ) {
            hiddenTail.filter { snapshot.passesContentType(it) }.map { it.id }
        } else {
            emptyList()
        }
        val groupIds = (group.map { it.manga.id } + hiddenTailIds).toSet()
        mutableState.update { state ->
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
        mutableState.update { state ->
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
    private fun classifySourceType(sourceId: Long): SourceType {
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
        mutableState.update { state ->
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
        mutableState.update { state ->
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
        mutableState.update { state ->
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
        mutableState.update { it.copy(showDeleteDialog = true) }
    }

    fun closeDeleteDialog() {
        mutableState.update { it.copy(showDeleteDialog = false) }
    }

    fun openMoveToCategoryDialog() {
        mutableState.update { it.copy(showMoveToCategoryDialog = true) }
    }

    fun closeMoveToCategoryDialog() {
        mutableState.update { it.copy(showMoveToCategoryDialog = false) }
    }

    fun selectionContainsLocalManga(): Boolean {
        val state = state.value
        val selectedIds = state.selection
        if (selectedIds.isEmpty()) return false
        val sources = HashSet<Long>()
        state.duplicateGroups.values.forEach { group ->
            group.forEach { if (it.manga.id in selectedIds) sources += it.manga.source }
        }
        (state.truncatedGroupExtraItems.values + state.selectionGroups).forEach { group ->
            group.forEach { if (it.id in selectedIds) sources += it.source }
        }
        return sources.any { sourceManager.getOrStub(it).isLocal() }
    }

    suspend fun deleteSelected(
        removeFromLibrary: Boolean,
        deleteDownloads: Boolean,
        clearChaptersFromDb: Boolean,
        deleteTranslations: Boolean,
        clearCovers: Boolean,
        clearDescriptions: Boolean,
        clearTags: Boolean,
    ) {
        val selectedIdList = state.value.selection.toList()
        withContext(Dispatchers.IO) {
            val selectedManga = mangaRepository.getMangaWithCountsLight(selectedIdList).map { it.manga }
            if (deleteDownloads) {
                selectedManga.forEach { manga ->
                    try {
                        val source = sourceManager.get(manga.source) ?: return@forEach
                        downloadManager.deleteManga(manga, source)
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR) { "Error deleting downloads for manga ${manga.id}: ${e.message}" }
                    }
                }
            }

            if (removeFromLibrary) {
                selectedManga.forEach { it.removeCovers(coverCache) }
                selectedIdList.chunked(100).forEach { batch ->
                    try {
                        mangaRepository.updateAll(
                            batch.map { tachiyomi.domain.manga.model.MangaUpdate(id = it, favorite = false) },
                        )
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR) { "Error batch updating manga favorites: ${e.message}" }
                    }
                }
            }

            if (deleteTranslations) {
                selectedManga.forEach { manga ->
                    translatedChapterRepository.deleteAllForManga(
                        sourceManager.getOrStub(manga.source).toString(),
                        manga.title,
                    )
                }
            }

            val clearOperations = buildList {
                if (clearChaptersFromDb) add(LibraryClearJob.OP_CLEAR_CHAPTERS)
                if (clearCovers) add(LibraryClearJob.OP_CLEAR_COVERS)
                if (clearDescriptions) add(LibraryClearJob.OP_CLEAR_DESCRIPTIONS)
                if (clearTags) add(LibraryClearJob.OP_CLEAR_TAGS)
            }
            if (clearOperations.isNotEmpty()) {
                LibraryClearJob.start(Injekt.get<android.app.Application>(), selectedIdList, clearOperations)
            }

            mutableState.update { it.copy(selection = emptySet()) }
            loadDuplicates()
        }
    }

    /** @return true if every requested category change persisted. */
    suspend fun moveSelectedToCategories(addCategories: List<Long>, removeCategories: List<Long>): Boolean {
        val selectedIds = state.value.selection.toList()
        return withContext(Dispatchers.IO) {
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
            mutableState.update { it.copy(selection = emptySet()) }
            loadDuplicates()
            addOk && removeOk
        }
    }

    companion object {
        private const val LISTING_MAX = 2000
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
