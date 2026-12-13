package eu.kanade.tachiyomi.ui.browse.source.browse

import android.content.res.Configuration
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.preference.asState
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.interactor.ManageFilterPresets
import eu.kanade.domain.source.model.FilterPreset
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.translation.TranslationEngineManager
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import logcat.logcat
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.model.TranslationResult
import tachiyomi.domain.translation.service.TranslationPreferences
import tachiyomi.source.local.LocalNovelDeleteTarget
import tachiyomi.source.local.LocalNovelListingRecord
import tachiyomi.source.local.LocalNovelSource
import tachiyomi.source.local.deleteLocalNovelEntries
import tachiyomi.source.local.resolveLocalNovelDeleteTargets
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import eu.kanade.tachiyomi.source.model.Filter as SourceModelFilter

@AssistedInject
class BrowseSourceViewModel(
    @Assisted private val sourceId: Long,
    @Assisted listingQuery: String?,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val sourceManager: SourceManager,
    private val sourcePreferences: SourcePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val coverCache: CoverCache,
    private val getRemoteManga: GetRemoteManga,
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    private val getManga: GetManga,
    private val mangaRepository: MangaRepository,
    private val getLibraryManga: GetLibraryManga,
    private val updateManga: UpdateManga,
    private val addTracks: AddTracks,
    getIncognitoState: GetIncognitoState,
    private val manageFilterPresets: ManageFilterPresets,
    private val translationEngineManager: TranslationEngineManager,
    private val translationPreferences: TranslationPreferences,
) : ViewModel() {

    val state: StateFlow<BrowseSourceViewModel.State>
        field = MutableStateFlow<BrowseSourceViewModel.State>(State(Listing.valueOf(listingQuery)))

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(sourceId: Long, listingQuery: String?): BrowseSourceViewModel
    }

    var displayMode by sourcePreferences.sourceDisplayMode.asState(viewModelScope)

    val titleMaxLines by libraryPreferences.titleMaxLines.asState(viewModelScope)

    /** Loaded asynchronously in [init]; null until the source manager has it. */
    val source: Source? get() = state.value.source

    // Every Local novels entry listed while this screen has been alive, which the Delete action resolves rows
    // against. Declared here so that it is registered before the pager can load anything.
    private val localNovelListings = if (sourceId == LocalNovelSource.ID) {
        LocalNovelListingRecord().also(LocalNovelSource::registerListingRecord)
    } else {
        null
    }

    // Current page number from paging source
    val currentPage: StateFlow<Int> = tachiyomi.data.source.BaseSourcePagingSource.currentPage

    // Initial page for jump-to-page feature - triggers pager recreation when changed
    private val _initialPage = MutableStateFlow(1L)
    val initialPage: StateFlow<Long> = _initialPage.asStateFlow()

    // Target end page for page range loading - when set, pages will auto-load until this page is reached
    private val _targetEndPage = MutableStateFlow<Int?>(null)
    val targetEndPage: StateFlow<Int?> = _targetEndPage.asStateFlow()

    // Forces the browse pager to recreate after file-system updates like delete/refresh.
    private val refreshGeneration = MutableStateFlow(0L)

    /**
     * Jump to a specific page. This recreates the pager starting from that page.
     * Note: Previous pages won't be loaded, so scrolling up will stop at the jump point.
     */
    fun jumpToPage(page: Int) {
        if (page > 0) {
            _initialPage.value = page.toLong()
        }
    }

    /**
     * Load a range of pages from startPage to endPage.
     * This sets the initial page and a target end page which signals the UI to continue loading.
     */
    fun loadPageRange(startPage: Int, endPage: Int) {
        if (startPage > 0 && endPage >= startPage) {
            _targetEndPage.value = endPage
            jumpToPage(startPage)
        }
    }

    /**
     * Clear the target end page (called when range loading is complete or cancelled).
     */
    fun clearTargetEndPage() {
        _targetEndPage.value = null
    }

    val filterPresets: StateFlow<List<FilterPreset>> = manageFilterPresets.getPresetsFlow(sourceId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, manageFilterPresets.getPresets(sourceId).presets)

    // Cached categories for fast access - loaded once and kept in memory
    private val cachedCategories = MutableStateFlow<List<Category>>(emptyList())

    // Remember last selected category IDs for re-use
    private var lastSelectedCategoryIds: List<Long> = emptyList()

    init {
        // Preload categories in background for fast access when adding favorites
        viewModelScope.launch {
            cachedCategories.value = getCategories.subscribe()
                .firstOrNull()
                ?.filterNot { it.isSystemCategory }
                .orEmpty()
        }

        // Sync page load delay preference with paging source
        viewModelScope.launch {
            sourcePreferences.pageLoadDelay.changes().collect { delaySeconds ->
                tachiyomi.data.source.BaseSourcePagingSource.pageLoadDelayMs = delaySeconds * 1000L
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            val source = sourceManager.getOrStub(sourceId)

            // Get initial filters from source, with the default preset applied before the first search
            val initialFilters = if (source is CatalogueSource) source.getFilterList() else FilterList()
            val defaultPreset = filterPresets.value.find { it.isDefault }.takeIf { source is CatalogueSource }
            defaultPreset?.let { ManageFilterPresets.applyPresetState(initialFilters, it.filterState) }

            state.update {
                var query: String? = null
                var listing = it.listing

                if (listing is Listing.Search) {
                    query = listing.query
                    listing = Listing.Search(query, initialFilters)
                }

                it.copy(
                    source = source,
                    listing = listing,
                    filters = initialFilters,
                    pendingFilters = initialFilters, // Initialize pending with same filters
                    toolbarQuery = query,
                    activePresetId = defaultPreset?.id?.takeIf { listing is Listing.Search && query == null },
                )
            }

            if (!getIncognitoState.await(source.id)) {
                sourcePreferences.lastUsedSource.set(source.id)
            }
        }
    }

    /**
     * Flow of Pager flow tied to [State.listing] and [State.filters].
     *
     * Filters are stored in [State.filters] (the single source of truth). Historically,
     * [Listing.Search.filters] could get out of sync, causing default presets to not apply
     * until the user performed a new search.
     *
     * Note: We use hashCode for comparison because FilterList.equals() always returns false
     * to force recomposition, but we only want new Pagers when filters actually change.
     */
    private val hideInLibraryItems = sourcePreferences.hideInLibraryItems.get()
    private fun normalizeUrlForLookup(url: String): String {
        val source = source ?: return url
        return eu.kanade.tachiyomi.util.source.normalizeSourcePath(source, url)
    }

    val mangaPagerFlowFlow = kotlinx.coroutines.flow.combine(
        // No pager until the source has loaded
        state.filter { it.source != null }
            .map { Triple(it.listing.query, it.filters, it.filters.hashCode()) }
            .distinctUntilChanged { old, new -> old.first == new.first && old.third == new.third },
        _initialPage,
        refreshGeneration,
    ) { (query, filters, _), startPage, _ ->
        logcat(LogPriority.DEBUG) {
            "Creating new Pager for query='$query', filters=${filters.hashCode()}, startPage=$startPage"
        }
        // Set both generation and displayed current page to this pager's start page.
        tachiyomi.data.source.BaseSourcePagingSource.setInitialPage(startPage.toInt())
        Pager(
            PagingConfig(pageSize = 25),
            initialKey = startPage,
        ) {
            getRemoteManga(sourceId, query ?: "", filters)
        }.flow.map { pagingData ->
            pagingData.map { manga ->
                val normalizedUrl = normalizeUrlForLookup(manga.url)
                val normalizedManga = if (normalizedUrl != manga.url) {
                    manga.copy(url = normalizedUrl)
                } else {
                    manga
                }
                getManga.subscribe(normalizedUrl, sourceId)
                    .map { it ?: normalizedManga }
                    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), normalizedManga)
            }
                .filter { !hideInLibraryItems || !it.value.favorite }
        }
            .cachedIn(viewModelScope)
    }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyFlow())

    fun getColumnsPreference(orientation: Int): GridCells {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val columns = if (isLandscape) {
            libraryPreferences.landscapeColumns
        } else {
            libraryPreferences.portraitColumns
        }.get()
        return if (columns == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(columns)
    }

    fun resetFilters() {
        val source = source as? CatalogueSource ?: return

        // Get fresh filter list from source
        val freshFilters = source.getFilterList()

        // Reset pendingFilters to the source's own defaults. A loaded preset's
        // search text goes with the rest of it, and so does search text an applied preset set
        state.update {
            val previous = it.pendingPreset
            val previousToolbarQuery = if (previous != null) previous.previousToolbarQuery else it.toolbarQuery
            if (it.searchesAppliedPresetQuery) {
                it.copy(
                    pendingFilters = freshFilters,
                    toolbarQuery = null,
                    pendingPreset = PendingPreset(
                        presetId = null,
                        query = null,
                        previousToolbarQuery = previousToolbarQuery,
                        previousFilters = previous?.previousFilters ?: it.pendingFilters,
                        dropsQuery = true,
                    ),
                )
            } else {
                it.copy(
                    pendingFilters = freshFilters,
                    toolbarQuery = previousToolbarQuery,
                    pendingPreset = null,
                )
            }
        }
    }

    fun setListing(listing: Listing) {
        // Reset initial page to 1 when listing changes (e.g., switching between Popular, Latest, Search)
        _initialPage.value = 1L
        _targetEndPage.value = null
        state.update {
            it.copy(
                listing = listing,
                toolbarQuery = null,
                pendingPreset = null,
                appliedPresetQuery = null,
                activePresetId = null,
            )
        }
    }

    fun setFilters(filters: FilterList) {
        if (source !is CatalogueSource) return
        logcat(LogPriority.DEBUG) {
            "setFilters called (updating pendingFilters), filters hashCode: ${filters.hashCode()}"
        }

        // Update only pendingFilters - this doesn't trigger search
        state.update {
            it.copy(pendingFilters = filters, pendingPreset = it.pendingPreset?.copy(presetId = null))
        }
    }

    /**
     * Open the filter dialog and copy current applied filters to pendingFilters for editing.
     * Creates a fresh FilterList with copied state to avoid reference sharing issues.
     */
    fun openFilterDialog() {
        val source = source as? CatalogueSource ?: return
        // Get fresh filters to avoid reference sharing
        val freshFilters = source.getFilterList()
        ManageFilterPresets.applyPresetState(freshFilters, ManageFilterPresets.serializeFilters(state.value.filters))

        state.update {
            it.copy(
                pendingFilters = freshFilters, // Use fresh filters with copied state
                dialog = Dialog.Filter,
            )
        }
    }

    fun search(query: String? = null, filters: FilterList? = null) {
        val source = source as? CatalogueSource ?: return
        logcat(LogPriority.DEBUG) { "search called: query='$query', filters=${filters?.hashCode()}" }

        val input = state.value.listing as? Listing.Search
            ?: Listing.Search(query = null, filters = source.getFilterList())

        val newFilters = filters ?: input.filters
        val newQuery = query ?: input.query

        // Reset initial page to 1 when search/filters change
        _initialPage.value = 1L
        _targetEndPage.value = null

        state.update {
            it.copy(
                listing = input.copy(
                    query = newQuery,
                    filters = newFilters,
                ),
                filters = newFilters, // Ensure state.filters is also updated
                toolbarQuery = newQuery,
                pendingPreset = null,
                // Submitted text, even the same text, is the user's; only a filter-only apply keeps the preset's
                appliedPresetQuery = it.appliedPresetQuery.takeIf { _ -> query == null },
                activePresetId = null,
            )
        }
    }

    private fun filterState(filter: Any?): Any? = when (filter) {
        is SourceModelFilter.Group<*> -> filter.state.map(::filterState)
        is SourceModelFilter.Sort -> filter.state?.let { it.index to it.ascending }
        is SourceModelFilter<*> -> filter.state
        else -> null
    }

    fun applyFilters() {
        // Unsubmitted toolbar text is ignored like a plain filter apply, except a loaded preset's query
        val preset = state.value.pendingPreset
        val query = preset?.query ?: "".takeIf { preset?.dropsQuery == true }
        val unchangedPresetId = state.value.activePresetId.takeIf {
            preset == null && state.value.pendingFilters.map(::filterState) == state.value.filters.map(::filterState)
        }
        search(query = query, filters = state.value.pendingFilters)
        if (preset != null) {
            state.update { it.copy(appliedPresetQuery = preset.query, activePresetId = preset.presetId) }
        } else if (unchangedPresetId != null) {
            state.update { it.copy(activePresetId = unchangedPresetId) }
        }
    }

    fun applyFilterPreset(presetId: Long) {
        val source = source as? CatalogueSource ?: return
        val preset = manageFilterPresets.getPreset(sourceId, presetId) ?: return
        val filters = source.getFilterList()
        ManageFilterPresets.applyPresetState(filters, preset.filterState)
        search(query = preset.searchQuery.orEmpty(), filters = filters)
        state.update {
            it.copy(
                pendingFilters = filters,
                toolbarQuery = preset.searchQuery,
                appliedPresetQuery = preset.searchQuery,
                activePresetId = presetId,
            )
        }
    }

    fun dismissFilterDialog() {
        state.update {
            val preset = it.pendingPreset ?: return@update it.copy(dialog = null)
            it.copy(
                dialog = null,
                toolbarQuery = preset.previousToolbarQuery,
                pendingFilters = preset.previousFilters,
                pendingPreset = null,
            )
        }
    }

    fun searchGenre(genreName: String) {
        val defaultFilters = source?.getFilterList() ?: return
        var genreExists = false

        filter@ for (sourceFilter in defaultFilters) {
            if (sourceFilter is SourceModelFilter.Group<*>) {
                for (filter in sourceFilter.state) {
                    if (filter is SourceModelFilter<*> && filter.name.equals(genreName, true)) {
                        when (filter) {
                            is SourceModelFilter.TriState -> filter.state = 1
                            is SourceModelFilter.CheckBox -> filter.state = true
                            else -> {}
                        }
                        genreExists = true
                        break@filter
                    }
                }
            } else if (sourceFilter is SourceModelFilter.Select<*>) {
                val index = sourceFilter.values.filterIsInstance<String>()
                    .indexOfFirst { it.equals(genreName, true) }

                if (index != -1) {
                    sourceFilter.state = index
                    genreExists = true
                    break
                }
            }
        }

        // Reset initial page to 1 when genre search changes
        _initialPage.value = 1L
        _targetEndPage.value = null

        state.update {
            val listing = if (genreExists) {
                Listing.Search(query = null, filters = defaultFilters)
            } else {
                Listing.Search(query = genreName, filters = defaultFilters)
            }
            it.copy(
                filters = defaultFilters,
                listing = listing,
                toolbarQuery = listing.query,
                pendingPreset = null,
                activePresetId = null,
            )
        }
    }

    /**
     * Adds or removes a manga from the library.
     *
     * @param manga the manga to update.
     */
    fun changeMangaFavorite(manga: Manga) {
        appScope.launch {
            val update = if (manga.favorite) {
                manga.removeCovers(coverCache)
                MangaUpdate(manga.id) { favoriteAt = null }
            } else {
                setMangaDefaultChapterFlags.await(manga)
                addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source))
                MangaUpdate(manga.id) { favoriteAt = Clock.System.now() }
            }

            updateManga.await(update)

            if (manga.favorite) {
                getLibraryManga.removeFromLibrary(manga.id)
            } else {
                getLibraryManga.addToLibrary(manga.id)
            }
        }
    }

    fun addFavorite(manga: Manga) {
        viewModelScope.launch {
            // Determine the appropriate content type based on source
            val isNovel = source?.isNovelSource() == true
            val contentType = if (isNovel) Category.CONTENT_TYPE_NOVEL else Category.CONTENT_TYPE_MANGA

            // Use cached categories for instant response, filtered by content type
            val allCategories = cachedCategories.value.ifEmpty { getCategories() }
            // Filter categories: show content-type specific + universal (CONTENT_TYPE_ALL) categories
            val categories = allCategories.filter {
                it.contentType == contentType || it.contentType == Category.CONTENT_TYPE_ALL
            }

            val defaultCategoryId = libraryPreferences.defaultCategory.get()
            val defaultCategory = categories.find { it.id == defaultCategoryId.toLong() }

            when {
                // Default category set and matches content type
                defaultCategory != null -> {
                    moveMangaToCategories(manga, defaultCategory)

                    changeMangaFavorite(manga)
                }

                // Automatic 'Default' or no matching categories
                defaultCategoryId == 0 || categories.isEmpty() -> {
                    moveMangaToCategories(manga)

                    changeMangaFavorite(manga)
                }

                // Choose a category - show only matching content type categories
                else -> {
                    // Use last selected categories if available, otherwise fetch from DB
                    val preselectedIds = if (lastSelectedCategoryIds.isNotEmpty()) {
                        lastSelectedCategoryIds
                    } else {
                        getCategories.await(manga.id).map { it.id }
                    }
                    setDialog(
                        Dialog.ChangeMangaCategory(
                            manga,
                            categories.mapAsCheckboxState { it.id in preselectedIds },
                        ),
                    )
                }
            }
        }
    }

    /**
     * Save selected category IDs for re-use in subsequent category selections.
     */
    fun rememberCategorySelection(categoryIds: List<Long>) {
        lastSelectedCategoryIds = categoryIds
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        // Use cached categories for fast access - they're preloaded in init
        val cached = cachedCategories.value
        return if (cached.isNotEmpty()) {
            cached
        } else {
            // Fallback to fresh query if cache not yet populated
            getCategories.subscribe()
                .firstOrNull()
                ?.filterNot { it.isSystemCategory }
                .orEmpty()
        }
    }

    suspend fun getDuplicateLibraryManga(manga: Manga): List<MangaWithChapterCount> {
        return getDuplicateLibraryManga.invoke(manga)
    }

    private fun moveMangaToCategories(manga: Manga, vararg categories: Category) {
        moveMangaToCategories(manga, categories.filter { it.id != 0L }.map { it.id })
    }

    fun moveMangaToCategories(manga: Manga, categoryIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            setMangaCategories.await(
                mangaId = manga.id,
                categoryIds = categoryIds.toList(),
            )
        }
    }

    fun openFilterSheet() {
        openFilterDialog()
    }

    fun openPresetSheet() {
        setDialog(Dialog.FilterPresets)
    }

    // The presets list is opened from the filter sheet, so closing it goes back there with any loaded
    // preset still pending.
    fun closePresetSheet() {
        setDialog(Dialog.Filter)
    }

    fun saveFilterPreset(name: String, setAsDefault: Boolean, includeSearchText: Boolean, favorite: Boolean) {
        if (source !is CatalogueSource) return

        logcat(LogPriority.DEBUG) {
            "BrowseSource: saveFilterPreset name=$name, setAsDefault=$setAsDefault, " +
                "includeSearchText=$includeSearchText, sourceId=$sourceId"
        }
        manageFilterPresets.savePreset(
            sourceId = sourceId,
            name = name,
            filters = state.value.pendingFilters, // Save pendingFilters (what user is editing)
            setAsDefault = setAsDefault,
            searchQuery = presetQuery(setAsDefault, includeSearchText),
            favorite = favorite,
        )
        logcat(LogPriority.INFO) { "BrowseSource: Preset '$name' saved" }
    }

    fun findDuplicateFilterPreset(name: String, setAsDefault: Boolean, includeSearchText: Boolean): FilterPreset? {
        return manageFilterPresets.findDuplicate(
            sourceId = sourceId,
            name = name,
            filters = state.value.pendingFilters,
            searchQuery = presetQuery(setAsDefault, includeSearchText),
        )
    }

    private fun presetQuery(setAsDefault: Boolean, includeSearchText: Boolean): String? =
        state.value.pendingQuery?.takeIf { includeSearchText && !setAsDefault && it.isNotBlank() }

    fun loadFilterPreset(presetId: Long) {
        val source = source as? CatalogueSource ?: return

        logcat(LogPriority.DEBUG) { "BrowseSource: loadFilterPreset presetId=$presetId, sourceId=$sourceId" }
        val preset = manageFilterPresets.getPreset(sourceId, presetId)
        if (preset != null) {
            logcat(LogPriority.DEBUG) { "BrowseSource: Loaded preset state, applying..." }
            val filters = source.getFilterList()
            ManageFilterPresets.applyPresetState(filters, preset.filterState)
            // Update pendingFilters directly and open filter dialog
            state.update {
                // Loading another preset on top keeps what was there before the first one
                val previous = it.pendingPreset
                // An empty toolbar before the first preset is a saved state too, not a missing one
                val previousToolbarQuery = if (previous != null) previous.previousToolbarQuery else it.toolbarQuery
                // A preset without search text drops the text an earlier applied preset searched with
                val dropsQuery = preset.searchQuery == null && it.searchesAppliedPresetQuery
                it.copy(
                    pendingFilters = filters,
                    toolbarQuery = preset.searchQuery ?: previousToolbarQuery.takeIf { !dropsQuery },
                    pendingPreset = PendingPreset(
                        presetId = preset.id,
                        query = preset.searchQuery,
                        previousToolbarQuery = previousToolbarQuery,
                        previousFilters = previous?.previousFilters ?: it.pendingFilters,
                        dropsQuery = dropsQuery,
                    ),
                    dialog = Dialog.Filter,
                )
            }
            logcat(LogPriority.INFO) { "BrowseSource: Preset applied successfully" }
        } else {
            logcat(LogPriority.WARN) { "BrowseSource: Preset not found for presetId=$presetId" }
        }
    }

    fun deleteFilterPreset(presetId: Long) {
        logcat(LogPriority.DEBUG) { "BrowseSource: deleteFilterPreset presetId=$presetId" }
        manageFilterPresets.deletePreset(sourceId, presetId)
        state.update { if (it.activePresetId == presetId) it.copy(activePresetId = null) else it }
        logcat(LogPriority.INFO) { "BrowseSource: Preset deleted" }
    }

    fun setDefaultFilterPreset(presetId: Long?) {
        logcat(LogPriority.DEBUG) { "BrowseSource: setDefaultFilterPreset presetId=$presetId" }
        manageFilterPresets.setDefaultPreset(sourceId, presetId)
        logcat(LogPriority.INFO) { "BrowseSource: Default preset set" }
    }

    fun setFavoriteFilterPreset(presetId: Long, favorite: Boolean) {
        manageFilterPresets.setFavorite(sourceId, presetId, favorite)
    }

    fun moveFilterPreset(presetId: Long, toIndex: Int) {
        manageFilterPresets.movePreset(sourceId, presetId, toIndex)
    }

    fun setDialog(dialog: Dialog?) {
        logcat(LogPriority.DEBUG) { "setDialog: $dialog" }
        state.update { it.copy(dialog = dialog) }
    }

    fun setToolbarQuery(query: String?) {
        state.update { it.copy(toolbarQuery = query, pendingPreset = null) }
    }

    sealed class Listing(open val query: String?, open val filters: FilterList) {
        data object Popular : Listing(query = GetRemoteManga.QUERY_POPULAR, filters = FilterList())
        data object Latest : Listing(query = GetRemoteManga.QUERY_LATEST, filters = FilterList())
        data class Search(
            override val query: String?,
            override val filters: FilterList,
        ) : Listing(query = query, filters = filters)

        companion object {
            fun valueOf(query: String?): Listing {
                return when (query) {
                    GetRemoteManga.QUERY_POPULAR -> Popular
                    GetRemoteManga.QUERY_LATEST -> Latest
                    else -> Search(query = query, filters = FilterList()) // filters are filled in later
                }
            }
        }
    }

    sealed interface Dialog {
        data object Filter : Dialog
        data object FilterPresets : Dialog
        data class RemoveManga(val manga: Manga) : Dialog
        data class AddDuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class ChangeMangaCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState.State<Category>>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
        data class BulkAddLocalNovels(val categories: List<Category>) : Dialog
        data class ConfirmDeleteLocalNovels(val targets: List<LocalNovelDeleteTarget<Manga>>) : Dialog
    }

    // Translation
    private var translationJob: kotlinx.coroutines.Job? = null

    fun toggleTranslateTitles() {
        val newState = !state.value.translateTitles
        logcat(LogPriority.DEBUG) { "toggleTranslateTitles: $newState" }
        state.update { it.copy(translateTitles = newState) }

        if (newState) {
            // Start translating titles when enabled
            translateCurrentTitles()
        } else {
            // Cancel any ongoing translation
            translationJob?.cancel()
        }
    }

    /**
     * Called when translate titles is toggled on.
     * Actual translation is UI-driven: when translateTitles=true, grid items call
     * onMangaVisible(manga) on recomposition, which feeds the translation channel.
     * This method clears any stale translations and validates engine readiness.
     */
    private fun translateCurrentTitles() {
        translationJob?.cancel()
        translationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val engine = translationEngineManager.getSelectedEngine()
                val targetLang = translationPreferences.targetLanguage().get()
                logcat { "Translation enabled: engine=${engine.name}, target=$targetLang" }

                // Clear stale translations so items get re-translated with current settings
                state.update { it.copy(translatedTitles = emptyMap()) }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "Failed to initialize translation: ${e.message}" }
                // Disable translate titles if engine init fails
                state.update { it.copy(translateTitles = false) }
            }
        }
    }

    private val translationChannel = Channel<Manga>(Channel.UNLIMITED)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                val batch = mutableListOf<Manga>()
                try {
                    // Wait for first item
                    val first = translationChannel.receive()
                    batch.add(first)

                    // Wait a bit to collect more items for the batch
                    delay(500)

                    // Drain channel up to batch size
                    while (batch.size < 10) {
                        val next = translationChannel.tryReceive().getOrNull()
                        if (next != null) {
                            batch.add(next)
                        } else {
                            break
                        }
                    }

                    if (!state.value.translateTitles) continue

                    try {
                        val engine = translationEngineManager.getSelectedEngine()
                        val targetLang = translationPreferences.targetLanguage().get()
                        val sourceLang = translationPreferences.sourceLanguage().get()

                        // Filter out already translated titles
                        val toTranslate = batch.filter { manga ->
                            !state.value.translatedTitles.containsKey(manga.id)
                        }.distinctBy { it.id }

                        if (toTranslate.isNotEmpty()) {
                            val titles = toTranslate.map { it.title }
                            val result = engine.translate(titles, sourceLang, targetLang)

                            when (result) {
                                is TranslationResult.Success -> {
                                    val newTranslations = toTranslate.mapIndexed { index, manga ->
                                        manga.id to result.translatedTexts.getOrNull(index).orEmpty()
                                    }.toMap()

                                    state.update { state ->
                                        state.copy(
                                            translatedTitles = state.translatedTitles + newTranslations,
                                        )
                                    }
                                }
                                is TranslationResult.Error -> {
                                    logcat(LogPriority.ERROR) { "Translation failed: ${result.message}" }
                                }
                            }

                            // Rate limiting delay
                            if (engine.isRateLimited) {
                                delay(translationPreferences.rateLimitDelayMs().get().toLong())
                            }
                        }
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR) { "Failed to translate titles: ${e.message}" }
                    }
                } catch (e: Exception) {
                    // Ignore channel closed or other errors
                }
            }
        }
    }

    /**
     * Translate a single manga title
     */
    fun translateManga(manga: Manga) {
        if (!state.value.translateTitles) return
        if (state.value.translatedTitles.containsKey(manga.id)) return
        translationChannel.trySend(manga)
    }

    /**
     * Translate a batch of manga titles (Deprecated, use translateManga)
     */
    fun translateTitles(mangaList: List<Manga>) {
        mangaList.forEach { translateManga(it) }
    }

    /**
     * Get the display title for a manga (translated if available and enabled)
     */
    fun getDisplayTitle(manga: Manga): String {
        if (!state.value.translateTitles) return manga.title
        return state.value.translatedTitles[manga.id] ?: manga.title
    }

    // Mass Import / Selection Mode
    fun toggleSelectionMode() {
        state.update { it.copy(selectionMode = !it.selectionMode, selection = emptySet()) }
    }

    fun toggleSelection(manga: Manga) {
        state.update { state ->
            val newSelection = state.selection.toMutableSet()
            if (manga in newSelection) {
                newSelection.remove(manga)
            } else {
                newSelection.add(manga)
            }
            state.copy(selection = newSelection)
        }
    }

    fun selectAll(mangaList: List<Manga>) {
        updateSelection(mangaList) { selection, candidates -> selection + candidates }
    }

    fun invertSelection(mangaList: List<Manga>) {
        updateSelection(mangaList) { selection, candidates ->
            val inverted = candidates.toSet() - selection
            selection.filterNot { it in candidates }.toSet() + inverted
        }
    }

    private fun updateSelection(
        mangaList: List<Manga>,
        transform: (selection: Set<Manga>, candidates: List<Manga>) -> Set<Manga>,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            // For local novel source include all items (favorites too, for delete/refresh operations).
            val candidates = if (source is LocalNovelSource) {
                mangaList
            } else {
                // Off-screen rows stop updating, so their favorite state can be out of date
                val favoriteIds = mangaRepository.getMangasByIds(mangaList.map { it.id })
                    .filter { it.favorite }
                    .map { it.id }
                    .toSet()
                mangaList.filter { it.id !in favoriteIds }
            }
            state.update {
                if (it.selectionMode) it.copy(selection = transform(it.selection, candidates)) else it
            }
        }
    }

    fun clearSelection() {
        state.update { it.copy(selection = emptySet()) }
    }

    fun openMassImportDialog() {
        state.update { it.copy(selection = emptySet(), selectionMode = false) }
        setDialog(null)
    }

    fun showBulkAddLocalNovelsDialog() {
        viewModelScope.launch(Dispatchers.IO) {
            val cats = getCategories.await().filter {
                it.contentType == Category.CONTENT_TYPE_ALL || it.contentType == Category.CONTENT_TYPE_NOVEL
            }
            setDialog(Dialog.BulkAddLocalNovels(cats.toList()))
        }
    }

    /**
     * Works out which folder or file each selected row stands for, then asks the user to confirm deleting those.
     */
    fun showDeleteLocalNovelsDialog() {
        val listings = localNovelListings ?: return
        val targets = resolveLocalNovelDeleteTargets(
            items = state.value.selection,
            urlOf = { it.url },
            browsableEntries = listings.snapshot(),
            rewrite = ::normalizeUrlForLookup,
        )
        setDialog(Dialog.ConfirmDeleteLocalNovels(targets))
    }

    override fun onCleared() {
        localNovelListings?.let(LocalNovelSource::unregisterListingRecord)
        super.onCleared()
    }

    fun deleteLocalNovels(
        targets: List<LocalNovelDeleteTarget<Manga>>,
        onComplete: (deleted: Int, failed: Int) -> Unit = { _, _ -> },
    ) {
        val localSource = source as? LocalNovelSource ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = deleteLocalNovelEntries(
                items = targets,
                delete = { target -> target.entry?.let(localSource::deleteNovelEntry) == true },
                cleanUp = { target ->
                    val updated = updateManga.await(MangaUpdate(target.item.id) { favoriteAt = null })
                    if (updated) getLibraryManga.removeFromLibrary(target.item.id)
                    target.item.removeCovers(coverCache)
                    updated
                },
                onCleanUpFailure = { target, e ->
                    logcat(LogPriority.WARN) {
                        "Failed to update library entry for deleted novel ${target.entry?.name}: " +
                            (e?.message ?: "update was not applied")
                    }
                },
            )
            clearSelection()
            setDialog(null)
            refreshBrowseResults()
            onComplete(result.deleted.size, result.failed.size)
        }
    }

    fun refreshLocalNovelCovers(mangas: Set<Manga>, onComplete: (Int) -> Unit) {
        val localSource = source as? LocalNovelSource ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var refreshed = 0
            mangas.forEach { manga ->
                val coverUri = localSource.refreshCover(manga.toSManga())
                if (coverUri != null) {
                    updateManga.await(
                        MangaUpdate(manga.id) {
                            thumbnailUrl = coverUri
                            coverLastModified = Clock.System.now()
                        },
                    )
                    refreshed++
                }
            }
            clearSelection()
            refreshBrowseResults()
            onComplete(refreshed)
        }
    }

    fun refreshBrowseResults() {
        refreshGeneration.update { it + 1 }
    }

    fun massImportToCategory(categoryId: Long?) {
        viewModelScope.launch(Dispatchers.IO) {
            val selection = state.value.selection
            selection.forEach { manga ->
                // Add to favorites
                updateManga.await(
                    MangaUpdate(manga.id) { favoriteAt = Clock.System.now() },
                )
                setMangaDefaultChapterFlags.await(manga)
                source?.let { addTracks.bindEnhancedTrackers(manga, it) }

                // Set category if specified
                if (categoryId != null && categoryId != 0L) {
                    setMangaCategories.await(manga.id, listOf(categoryId))
                }
            }
            // Clear selection and exit selection mode
            state.update { it.copy(selection = emptySet(), selectionMode = false) }
            setDialog(null)
        }
    }

    @Immutable
    data class State(
        val listing: Listing,
        val source: Source? = null,
        val filters: FilterList = FilterList(),
        val pendingFilters: FilterList = FilterList(), // Filters being edited in dialog
        val toolbarQuery: String? = null,
        val pendingPreset: PendingPreset? = null,
        // Search text the last applied preset set; a later preset without text or a reset clears it.
        val appliedPresetQuery: String? = null,
        val activePresetId: Long? = null,
        val dialog: Dialog? = null,
        val selectionMode: Boolean = false,
        val selection: Set<Manga> = emptySet(),
        val translateTitles: Boolean = false,
        val translatedTitles: Map<Long, String> = emptyMap(),
    ) {
        val isUserQuery get() = listing is Listing.Search && !listing.query.isNullOrEmpty()

        /** The query applying the filter sheet would search with; unsubmitted toolbar text isn't it. */
        val pendingQuery get() = when {
            pendingPreset?.dropsQuery == true -> null
            else -> pendingPreset?.query ?: (listing as? Listing.Search)?.query
        }

        val searchesAppliedPresetQuery get() =
            appliedPresetQuery != null && (listing as? Listing.Search)?.query == appliedPresetQuery
    }

    /** A preset loaded into the filter sheet but not applied yet, with what dismissing it puts back. */
    @Immutable
    data class PendingPreset(
        val presetId: Long?,
        val query: String?,
        val previousToolbarQuery: String?,
        val previousFilters: FilterList,
        val dropsQuery: Boolean = false,
    )
}
