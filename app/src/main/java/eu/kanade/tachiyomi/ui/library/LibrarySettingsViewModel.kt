package eu.kanade.tachiyomi.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.data.cache.LibrarySettingsCache
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.custom.CustomNovelSource
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.nameWithTypeTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.SetDisplayMode
import tachiyomi.domain.category.interactor.SetSortModeForCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/**
 * Data class representing extension info in the library settings
 */
data class ExtensionInfo(
    val sourceId: Long,
    val sourceName: String,
    val isStub: Boolean = false,
    val isNovel: Boolean = false,
    val isCustom: Boolean = false,
)

@AssistedInject
class LibrarySettingsViewModel(
    @Assisted val type: LibraryViewModel.LibraryType,
    val preferences: BasePreferences,
    val libraryPreferences: LibraryPreferences,
    private val setDisplayMode: SetDisplayMode,
    private val setSortModeForCategory: SetSortModeForCategory,
    trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val getLibraryManga: GetLibraryManga,
    private val librarySettingsCache: LibrarySettingsCache,
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(type: LibraryViewModel.LibraryType): LibrarySettingsViewModel
    }

    val trackersFlow = trackerManager.loggedInTrackersFlow()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5.seconds.inWholeMilliseconds),
            initialValue = trackerManager.loggedInTrackers(),
        )

    private val _extensionsFlow = MutableStateFlow<List<ExtensionInfo>>(emptyList())
    val extensionsFlow = _extensionsFlow.asStateFlow()

    private val _tagsFlow = MutableStateFlow<List<Pair<String, Int>>>(emptyList())
    val tagsFlow = _tagsFlow.asStateFlow()

    private val _noTagsCountFlow = MutableStateFlow(0)
    val noTagsCountFlow = _noTagsCountFlow.asStateFlow()

    // Loading state. Extensions and tags load independently, so they need separate flags:
    // a shared flag let one loader's in-flight state disable/short-circuit the other page's
    // refresh (and the init-time extensions load could swallow the first tags load).
    private val _extensionsLoading = MutableStateFlow(false)
    val extensionsLoading = _extensionsLoading.asStateFlow()

    private val _tagsLoading = MutableStateFlow(false)
    val tagsLoading = _tagsLoading.asStateFlow()

    // Tag search query state
    private val _tagSearchQuery = MutableStateFlow("")
    val tagSearchQuery = _tagSearchQuery.asStateFlow()

    // Committed tag search query
    private val _committedTagQuery = MutableStateFlow("")
    val committedTagQuery = _committedTagQuery.asStateFlow()

    // Tag options expanded state
    private val _tagOptionsExpanded = MutableStateFlow(false)
    val tagOptionsExpanded = _tagOptionsExpanded.asStateFlow()

    // Flags to track if we've attempted to load from disk cache
    private val extensionsLoaded = AtomicBoolean(false)
    private val tagsLoaded = AtomicBoolean(false)

    init {
        // Auto-load extensions on initialization to fix first-time loading issue
        // This ensures data is ready when the UI is displayed
        refreshExtensions()
    }

    fun toggleFilter(preference: (LibraryPreferences) -> Preference<TriState>) {
        preference(libraryPreferences).getAndSet {
            it.next()
        }
    }

    fun toggleTracker(id: Int) {
        toggleFilter { libraryPreferences.filterTracking(id) }
    }

    fun setDisplayMode(mode: LibraryDisplayMode) {
        setDisplayMode.await(mode)
    }

    fun setSort(category: Category?, mode: LibrarySort.Type, direction: LibrarySort.Direction) {
        viewModelScope.launch {
            setSortModeForCategory.await(category, mode, direction)
        }
    }

    /**
     * Toggle extension filter.
     * When checked = true, the extension is included (remove from excluded set)
     * When checked = false, the extension is excluded (add to excluded set)
     */
    fun toggleExtensionFilter(sourceId: String, checked: Boolean) {
        val current = libraryPreferences.excludedExtensions.get()
        libraryPreferences.excludedExtensions.set(
            if (checked) {
                // Checked = include = remove from excluded
                current - sourceId
            } else {
                // Unchecked = exclude = add to excluded
                current + sourceId
            },
        )
    }

    /**
     * Check all extensions (include all - clear the excluded set for available extensions)
     */
    fun checkAllExtensions() {
        val availableSourceIds = extensionsFlow.value.map { it.sourceId.toString() }.toSet()
        val current = libraryPreferences.excludedExtensions.get()
        // Remove all available extensions from excluded set
        libraryPreferences.excludedExtensions.set(current - availableSourceIds)
    }

    /**
     * Uncheck all extensions (exclude all - add all available extensions to excluded set)
     */
    fun uncheckAllExtensions() {
        val availableSourceIds = extensionsFlow.value.map { it.sourceId.toString() }.toSet()
        val current = libraryPreferences.excludedExtensions.get()
        // Add all available extensions to excluded set
        libraryPreferences.excludedExtensions.set(current + availableSourceIds)
    }

    // Tag filtering methods
    fun toggleTagIncluded(tag: String) {
        val included = libraryPreferences.includedTags.get()
        val excluded = libraryPreferences.excludedTags.get()

        when {
            tag in included -> {
                // Currently included -> move to excluded
                libraryPreferences.includedTags.set(included - tag)
                libraryPreferences.excludedTags.set(excluded + tag)
            }
            tag in excluded -> {
                // Currently excluded -> remove filter
                libraryPreferences.excludedTags.set(excluded - tag)
            }
            else -> {
                // Not filtered -> include
                libraryPreferences.includedTags.set(included + tag)
            }
        }
    }

    fun clearAllTagFilters() {
        libraryPreferences.includedTags.set(emptySet())
        libraryPreferences.excludedTags.set(emptySet())
        libraryPreferences.filterNoTags().set(TriState.DISABLED)
    }

    fun toggleNoTagsFilter() {
        toggleFilter { libraryPreferences.filterNoTags() }
    }

    fun setTagSearchQuery(query: String) {
        _tagSearchQuery.value = query
    }

    fun commitTagSearch() {
        _committedTagQuery.value = _tagSearchQuery.value
    }

    fun clearTagSearch() {
        _tagSearchQuery.value = ""
        _committedTagQuery.value = ""
    }

    fun toggleTagOptions() {
        _tagOptionsExpanded.value = !_tagOptionsExpanded.value
    }

    /**
     * Refresh extensions list from database or cache.
     * This is the ONLY way to load extension data - no auto-subscription.
     */
    fun refreshExtensions(forceRefresh: Boolean = false) {
        if (_extensionsLoading.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _extensionsLoading.value = true
            try {
                // Try loading from disk cache first if not forced and not loaded yet
                if (!forceRefresh && !extensionsLoaded.get()) {
                    val cached = librarySettingsCache.loadExtensions(type.name)
                    if (cached != null && cached.isNotEmpty()) {
                        _extensionsFlow.value = cached
                        extensionsLoaded.set(true)
                        _extensionsLoading.value = false
                        return@launch
                    }
                }

                val sourceIds = getLibraryManga.awaitSourceIds()
                val extensions = sourceIds.mapNotNull { sourceId ->
                    val source = sourceManager.getOrStub(sourceId)
                    val isNovel = source.isNovelSource()
                    val isStub = source is StubSource
                    val isCustom = source is CustomNovelSource
                    val shouldInclude = when (type) {
                        LibraryViewModel.LibraryType.All -> true
                        LibraryViewModel.LibraryType.Manga -> !isNovel
                        LibraryViewModel.LibraryType.Novel -> isNovel
                    }
                    if (shouldInclude) {
                        ExtensionInfo(sourceId, source.nameWithTypeTag(), isStub, isNovel, isCustom)
                    } else {
                        null
                    }
                }.sortedWith(
                    compareBy<ExtensionInfo> { it.sourceId != 0L && it.sourceId != 1L }
                        .thenBy { !it.isStub }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.sourceName },
                )

                _extensionsFlow.value = extensions
                librarySettingsCache.saveExtensions(type.name, extensions)
                extensionsLoaded.set(true)
            } catch (e: Exception) {
                // Ignore error, keep empty list
            } finally {
                _extensionsLoading.value = false
            }
        }
    }

    /**
     * Refresh tags list and counts from database or cache.
     * This is the ONLY way to load tag data - no auto-subscription.
     * Tags are filtered by content type (manga/novel) based on the library type.
     */
    fun refreshTags(forceRefresh: Boolean = false) {
        if (_tagsLoading.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _tagsLoading.value = true
            try {
                logcat(LogPriority.INFO) {
                    "LibrarySettingsViewModel: refreshTags(forceRefresh=$forceRefresh, type=$type)"
                }

                // Skip cache when filtering by type - we need fresh filtered data
                // Cache is only useful for All type
                if (!forceRefresh && !tagsLoaded.get() && type == LibraryViewModel.LibraryType.All) {
                    val cached = librarySettingsCache.loadTags()
                    if (cached != null) {
                        logcat(LogPriority.DEBUG) {
                            "LibrarySettingsViewModel: Loaded ${cached.first.size} tags from cache"
                        }
                        _tagsFlow.value = cached.first
                        _noTagsCountFlow.value = cached.second
                        tagsLoaded.set(true)
                        _tagsLoading.value = false
                        return@launch
                    }
                }

                // Aggregate tag counts in the DB layer (folds the cursor) instead of loading every
                // favorite's genres into memory at once — the old full-list load could OOM a large
                // library, especially while a mass import already had the heap under pressure.
                logcat(LogPriority.INFO) {
                    "LibrarySettingsViewModel: Loading tags from database (streaming aggregation)..."
                }
                // Classify via getOrStub so favorites from uninstalled extensions keep their DB
                // is_novel flag; getCatalogueSources() only sees loaded sources.
                val novelSourceIds = getLibraryManga.awaitSourceIds()
                    .filter { sourceManager.getOrStub(it).isNovelSource() }
                    .toSet()
                val wantNovel = when (type) {
                    LibraryViewModel.LibraryType.All -> null
                    LibraryViewModel.LibraryType.Manga -> false
                    LibraryViewModel.LibraryType.Novel -> true
                }
                val (rawCounts, noTagsCount) = getLibraryManga.awaitGenreTagCounts(novelSourceIds, wantNovel)

                // Merge raw tags into their normalized (title-cased) form. Operates on the small
                // distinct-tag map, not the full library.
                val tagCounts = mutableMapOf<String, Int>()
                val tagCache = mutableMapOf<String, String>()
                for ((rawTag, count) in rawCounts) {
                    val normalizedTag = tagCache.getOrPut(rawTag) { normalizeTag(rawTag) }
                    if (normalizedTag.isNotBlank()) {
                        tagCounts[normalizedTag] = (tagCounts[normalizedTag] ?: 0) + count
                    }
                }

                logcat(LogPriority.INFO) {
                    "LibrarySettingsViewModel: Found ${tagCounts.size} unique tags, $noTagsCount items without tags (type=$type)"
                }

                val tagsList = tagCounts.entries
                    .sortedByDescending { it.value }
                    .map { it.key to it.value }

                _tagsFlow.value = tagsList
                _noTagsCountFlow.value = noTagsCount

                // Only cache for All type
                if (type == LibraryViewModel.LibraryType.All) {
                    librarySettingsCache.saveTags(tagsList, noTagsCount)
                }
                tagsLoaded.set(true)
                logcat(LogPriority.INFO) { "LibrarySettingsViewModel: refreshTags completed" }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "LibrarySettingsViewModel: Error refreshing tags" }
            } finally {
                _tagsLoading.value = false
            }
        }
    }

    /** Title-case a raw genre tag for display ("dark fantasy" -> "Dark Fantasy"). */
    private fun normalizeTag(tag: String): String {
        val lowered = tag.lowercase()
        val result = StringBuilder(lowered.length)
        var capitalizeNext = true
        for (c in lowered) {
            if (c.isWhitespace()) {
                capitalizeNext = true
                result.append(c)
            } else if (capitalizeNext) {
                result.append(c.titlecaseChar())
                capitalizeNext = false
            } else {
                result.append(c)
            }
        }
        return result.toString()
    }
}
