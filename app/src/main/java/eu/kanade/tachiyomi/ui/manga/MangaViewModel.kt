package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.preference.asState
import eu.kanade.core.util.addOrRemove
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.SetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.WordDensity
import eu.kanade.domain.manga.model.chaptersFiltered
import eu.kanade.domain.manga.model.downloadedFilter
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.ChapterContentReader
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.epub.EpubExportJob
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.translation.TranslationJob
import eu.kanade.tachiyomi.data.translation.TranslationService
import eu.kanade.tachiyomi.network.interceptor.InteractiveRateLimitBypass
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.rateLimitHost
import eu.kanade.tachiyomi.ui.category.failureMessage
import eu.kanade.tachiyomi.ui.reader.quote.QuoteManager
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.preference.toCommonCheckboxState
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.RemoveChapters
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.service.calculateChapterGap
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.chapter.service.missingChaptersCount
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FindDuplicateNovels
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.interactor.UpdateMangaNotes
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.translation.model.ChapterRef
import tachiyomi.domain.translation.repository.TranslatedChapterRepository
import tachiyomi.domain.translation.service.TranslationPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.source.local.isLocal
import tachiyomi.source.local.isLocalNovel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.floor
import kotlin.time.Clock

@AssistedInject
class MangaViewModel(
    @Assisted private val mangaId: Long,
    @Assisted private val isFromSource: Boolean,
    private val context: Context,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val libraryPreferences: LibraryPreferences,
    trackPreferences: TrackPreferences,
    readerPreferences: ReaderPreferences,
    private val trackerManager: TrackerManager,
    private val trackChapter: TrackChapter,
    private val downloadManager: DownloadManager,
    private val downloadCache: DownloadCache,
    private val getMangaAndChapters: GetMangaWithChapters,
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga,
    private val findDuplicateNovels: FindDuplicateNovels,
    private val getAvailableScanlators: GetAvailableScanlators,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val setExcludedScanlators: SetExcludedScanlators,
    private val setMangaChapterFlags: SetMangaChapterFlags,
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    private val setReadStatus: SetReadStatus,
    private val updateChapter: UpdateChapter,
    private val removeChapters: RemoveChapters,
    private val updateManga: UpdateManga,
    private val setCustomMangaInfo: SetCustomMangaInfo,
    private val updateMangaNotes: UpdateMangaNotes,
    private val getCategories: GetCategories,
    private val getTracks: GetTracks,
    private val addTracks: AddTracks,
    private val setMangaCategories: SetMangaCategories,
    private val storageManager: StorageManager,
    private val mangaRepository: MangaRepository,
    private val filterChaptersForDownload: FilterChaptersForDownload,
    private val translatedChapterRepository: TranslatedChapterRepository,
    private val translationService: TranslationService,
    private val translationPreferences: TranslationPreferences,
    private val getLibraryManga: GetLibraryManga,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val sourceManager: SourceManager,
    private val refreshTracks: RefreshTracks,
    private val coverCache: CoverCache,
    private val downloadProvider: DownloadProvider,
) : ViewModel() {

    val state: StateFlow<MangaViewModel.State>
        field = MutableStateFlow<MangaViewModel.State>(State.Loading)

    companion object {
        private const val WORD_COUNT_PARALLELISM = 4
        private const val WORD_COUNT_PROGRESS_STEP = 8
    }

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaId: Long, isFromSource: Boolean): MangaViewModel
    }

    val snackbarHostState: SnackbarHostState = SnackbarHostState()

    private val successState: State.Success?
        get() = state.value as? State.Success

    val manga: Manga?
        get() = successState?.manga

    val source: Source?
        get() = successState?.source

    private val quoteManager by lazy { QuoteManager(context) }

    private val isFavorited: Boolean
        get() = manga?.favorite ?: false

    private val allChapters: List<ChapterList.Item>?
        get() = successState?.chapters

    private val filteredChapters: List<ChapterList.Item>?
        get() = successState?.processedChapters

    val chapterSwipeStartAction = libraryPreferences.swipeToEndAction.get()
    val chapterSwipeEndAction = libraryPreferences.swipeToStartAction.get()
    var autoTrackState = trackPreferences.autoUpdateTrackOnMarkRead.get()

    private val skipFiltered by readerPreferences.skipFiltered.asState(viewModelScope)

    val isUpdateIntervalEnabled =
        LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in libraryPreferences.autoUpdateMangaRestrictions.get()

    private val selectedPositions: Array<Int> = arrayOf(-1, -1) // first and last selected index in list
    private val downloadProgress = mutableStateMapOf<Long, Int>()

    private val selectedChapterIds: HashSet<Long> = HashSet()

    override fun onCleared() {
        val currentManga = manga
        if (currentManga != null && currentManga.favorite) {
            getLibraryManga.applyMangaDetailUpdateSync(currentManga.id) { currentManga }
        }
        super.onCleared()
    }

    /**
     * Helper function to update the UI state only if it's currently in success state
     */
    private inline fun updateSuccessState(func: (State.Success) -> State.Success) {
        state.update {
            when (it) {
                State.Loading -> it
                is State.Success -> func(it)
            }
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            combine(
                getMangaAndChapters.subscribe(mangaId, applyScanlatorFilter = true).distinctUntilChanged(),
                downloadCache.changes,
                downloadManager.queueState,
                // Re-evaluate when translation progress changes (e.g. a chapter finishes translating)
                translationService.progressState,
            ) { mangaAndChapters, _, _, _ -> mangaAndChapters }
                .collectLatest { (manga, chapters) ->
                    val translatedChapterIds = translatedChapterIdsFor(manga, chapters)
                    updateSuccessState {
                        it.copy(
                            manga = manga,
                            chapters = chapters.toChapterListItems(manga, translatedChapterIds),
                        )
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO) {
            getExcludedScanlators.subscribe(mangaId)
                .distinctUntilChanged()
                .collectLatest { excludedScanlators ->
                    updateSuccessState {
                        it.copy(excludedScanlators = excludedScanlators)
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO) {
            getAvailableScanlators.subscribe(mangaId)
                .distinctUntilChanged()
                .collectLatest { availableScanlators ->
                    updateSuccessState {
                        it.copy(availableScanlators = availableScanlators)
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO) {
            getCategories.subscribe(mangaId)
                .distinctUntilChanged()
                .collectLatest { categories ->
                    updateSuccessState { it.copy(categories = categories) }
                }
        }

        observeDownloads()

        viewModelScope.launch(Dispatchers.IO) {
            val mangaDeferred = async { getMangaAndChapters.awaitManga(mangaId) }
            val chaptersDeferred = async { getMangaAndChapters.awaitChapters(mangaId, applyScanlatorFilter = true) }
            val availableScanlatorsDeferred = async { getAvailableScanlators.await(mangaId) }
            val excludedScanlatorsDeferred = async { getExcludedScanlators.await(mangaId) }
            val categoriesDeferred = async { getCategories.await(mangaId) }

            val manga = mangaDeferred.await()
            val chapters = chaptersDeferred.await()
            val translatedChapterIds = translatedChapterIdsFor(manga, chapters)
            val chapterListItems = chapters.toChapterListItems(manga, translatedChapterIds)

            if (!manga.favorite) {
                setMangaDefaultChapterFlags.await(manga)
            }

            val needRefreshInfo = !manga.initialized
            val needRefreshChapter = chapterListItems.isEmpty()

            // Show what we have earlier
            val source = sourceManager.getOrStub(manga.source)
            state.update {
                State.Success(
                    manga = manga,
                    source = source,
                    isFromSource = isFromSource,
                    chapters = chapterListItems,
                    availableScanlators = availableScanlatorsDeferred.await(),
                    excludedScanlators = excludedScanlatorsDeferred.await(),
                    // Read here as well as subscribed: the subscription's first emission lands
                    // before this state exists, and updateSuccessState drops it.
                    categories = categoriesDeferred.await(),
                    isRefreshingData = needRefreshInfo || needRefreshChapter,
                    dialog = null,
                    hideMissingChapters = libraryPreferences.hideMissingChapters.get(),
                    isNovel = manga.isNovel,
                    showSourceName = libraryPreferences.showMangaSourceName.get(),
                )
            }

            // Start observe tracking since it only needs mangaId
            observeTrackers()

            // Fetch info-chapters when needed
            if ((needRefreshInfo || needRefreshChapter) && viewModelScope.isActive) {
                fetchAllFromSource(
                    manualFetch = false,
                    fetchDetails = needRefreshInfo,
                    fetchChapters = needRefreshChapter,
                )
            }

            // Initial loading finished
            updateSuccessState { it.copy(isRefreshingData = false) }
        }
    }

    fun toggleSourceNameVisibility() {
        updateSuccessState {
            it.copy(showSourceName = !it.showSourceName)
        }
    }

    fun fetchAllFromSource(manualFetch: Boolean = true, forceRefresh: Boolean = false) {
        viewModelScope.launch {
            updateSuccessState { it.copy(isRefreshingData = true) }
            try {
                fetchAllFromSource(
                    manualFetch = manualFetch,
                    fetchDetails = true,
                    fetchChapters = true,
                    forceRefresh = forceRefresh,
                )
            } finally {
                updateSuccessState { it.copy(isRefreshingData = false) }
            }
        }
    }

    private suspend fun fetchAllFromSource(
        manualFetch: Boolean,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
        forceRefresh: Boolean = false,
    ) {
        val state = successState ?: return
        try {
            withContext(Dispatchers.IO) {
                val host = state.source.rateLimitHost()
                // The user is actively looking at this screen waiting on the result - don't
                // make them sit through the same pacing meant for large unattended batch jobs.
                val update = InteractiveRateLimitBypass.bypassing(host) {
                    updateMangaFromRemote(
                        source = state.source,
                        manga = state.manga,
                        fetchDetails = fetchDetails,
                        fetchChapters = fetchChapters,
                        manualFetch = manualFetch,
                        forceRefresh = forceRefresh,
                    )
                }
                    .getOrThrow()

                if (manualFetch) {
                    downloadNewChapters(update.newChapters)
                }

                if (fetchChapters) {
                    updateLibraryChapterCounts()
                }
            }
        } catch (_: CancellationException) {
            // ignore
        } catch (e: Exception) {
            val message = if (e is NoChaptersException) {
                context.stringResource(MR.strings.no_chapters_error)
            } else {
                logcat(LogPriority.ERROR, e)
                with(context) { e.formattedMessage }
            }

            viewModelScope.launch {
                snackbarHostState.showSnackbar(message = message)
            }
        }
    }

    // Manga info - start

    fun toggleFavorite() {
        toggleFavorite(
            onRemoved = {
                viewModelScope.launch {
                    val hasDownloads = hasDownloads()
                    val hasLocalNovelFiles = hasLocalNovelFiles()

                    if (!hasDownloads && !hasLocalNovelFiles) return@launch

                    val message = when {
                        hasDownloads && hasLocalNovelFiles -> {
                            context.stringResource(TDMR.strings.delete_downloads_and_local_novel_files_for_manga)
                        }

                        hasDownloads -> {
                            context.stringResource(MR.strings.delete_downloads_for_manga)
                        }

                        else -> {
                            context.stringResource(TDMR.strings.delete_local_novel_files)
                        }
                    }

                    val result = snackbarHostState.showSnackbar(
                        message = message,
                        actionLabel = context.stringResource(MR.strings.action_delete),
                        withDismissAction = true,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        if (hasDownloads) {
                            deleteDownloads()
                        }
                        if (hasLocalNovelFiles) {
                            deleteLocalNovelFiles()
                        }
                    }
                }
            },
        )
    }

    /**
     * Update favorite status of manga, (removes / adds) manga (to / from) library.
     */
    fun toggleFavorite(
        onRemoved: () -> Unit,
        skipDuplicateCheck: Boolean = false,
    ) {
        val state = successState ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val manga = state.manga

            if (isFavorited) {
                // Remove from library
                if (updateManga.awaitUpdateFavorite(manga.id, false)) {
                    manga.removeCovers(coverCache)
                    withContext(Dispatchers.Main) { onRemoved() }
                }
            } else {
                // Add to library
                if (!skipDuplicateCheck) {
                    val duplicates = getDuplicateLibraryManga(manga)

                    if (duplicates.isNotEmpty()) {
                        updateSuccessState {
                            it.copy(dialog = Dialog.DuplicateManga(manga, duplicates, canAddAnyway = true))
                        }
                        return@launch
                    }
                }

                // Now check if user previously set categories, when available
                // Filter categories based on content type (manga vs novel)
                val categories = getCategoriesFor(setOf(state.manga.categoryContentType))
                // Normalize URL to ensure leading slash for JsSource/CustomNovelSource path convention
                state.source?.let { src ->
                    val normalizedUrl = eu.kanade.tachiyomi.util.source.normalizeSourcePath(src, manga.url)
                    if (normalizedUrl != manga.url) {
                        updateManga.awaitUpdateUrl(manga.id, normalizedUrl)
                    }
                }

                val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
                val defaultCategory = categories.find { it.id == defaultCategoryId }
                when {
                    // Default category set
                    defaultCategory != null -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launch
                        moveMangaToCategory(defaultCategory)
                    }

                    // Automatic 'Default' or no categories
                    defaultCategoryId == 0L || categories.isEmpty() -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launch
                        moveMangaToCategory(null)
                    }

                    // Choose a category
                    else -> showChangeCategoryDialog()
                }

                // Finally match with enhanced tracking when available
                appScope.launch(Dispatchers.IO) { addTracks.bindEnhancedTrackers(manga, state.source) }
            }
        }
    }

    fun showRemoveFromLibraryDialog() {
        if (successState?.manga?.favorite == true) updateSuccessState { it.copy(dialog = Dialog.RemoveFromLibrary) }
    }

    fun showChangeCategoryDialog() {
        val manga = successState?.manga ?: return
        val source = successState?.source ?: return
        viewModelScope.launch {
            val categories = getCategoriesFor(setOf(manga.categoryContentType))
            val selection = getMangaCategoryIds(manga)
            updateSuccessState { successState ->
                successState.copy(
                    dialog = Dialog.ChangeCategory(
                        manga = manga,
                        initialSelection = categories.mapAsCheckboxState { it.id in selection },
                    ),
                )
            }
        }
    }

    private var duplicatesCategoryWrite: Job? = null
    private var duplicatesCategoryLoad: Job? = null

    fun showChangeDuplicatesCategoryDialog(mangas: List<Manga>) {
        val duplicatesDialog = successState?.dialog as? Dialog.DuplicateManga ?: return
        val returnTo = duplicatesDialog.copy(selectedIds = mangas.mapTo(HashSet()) { it.id })
        val pendingWrite = duplicatesCategoryWrite
        // Only the latest selection may open the dialog
        duplicatesCategoryLoad?.cancel()
        duplicatesCategoryLoad = viewModelScope.launch(Dispatchers.IO) {
            // Read the categories only after the previous change landed
            pendingWrite?.join()
            val categories: List<Category>
            val perManga: Map<Long, List<Category>>
            try {
                categories = getCategoriesFor(mangas.mapTo(HashSet()) { it.categoryContentType })
                if (categories.isEmpty() && getCategories().isNotEmpty()) {
                    withContext(Dispatchers.Main) { context.toast(TDMR.strings.duplicate_no_shared_category) }
                    return@launch
                }
                perManga = getCategories.awaitForMangas(mangas.map { it.id })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                withContext(Dispatchers.Main) { context.toast(TDMR.strings.duplicate_categories_load_failed) }
                return@launch
            }
            val initialSelection = categories.toCommonCheckboxState(
                { it.id },
                mangas.map { manga -> perManga[manga.id].orEmpty().mapTo(HashSet()) { it.id } },
            )
            withContext(Dispatchers.Main) {
                updateSuccessState {
                    if (it.dialog !== duplicatesDialog) return@updateSuccessState it
                    it.copy(dialog = Dialog.ChangeDuplicatesCategory(mangas, initialSelection, returnTo))
                }
            }
        }
    }

    fun setDuplicatesCategories(
        dialog: Dialog.ChangeDuplicatesCategory,
        addCategories: List<Long>,
        removeCategories: List<Long>,
    ) {
        // The category dialog already put the duplicates dialog back; drop its selection
        // now that the change is applied so it doesn't read as still pending.
        updateSuccessState {
            if (it.dialog != dialog.returnTo) return@updateSuccessState it
            it.copy(dialog = dialog.returnTo.copy(selectedIds = emptySet()))
        }
        val previousWrite = duplicatesCategoryWrite
        duplicatesCategoryWrite = appScope.launch(Dispatchers.IO) {
            // Changes apply in the order they were made, so a quick second change can't land first.
            previousWrite?.join()
            val result = setMangaCategories.update(dialog.mangas.map { it.id }, addCategories, removeCategories)
            result.failureMessage()?.let { withContext(Dispatchers.Main) { context.toast(it) } }
        }
    }

    fun restoreDialog(dialog: Dialog) {
        updateSuccessState { it.copy(dialog = dialog) }
    }

    fun showSetFetchIntervalDialog() {
        val manga = successState?.manga ?: return
        updateSuccessState {
            it.copy(dialog = Dialog.SetFetchInterval(manga))
        }
    }

    fun setFetchInterval(manga: Manga, interval: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            if (
                updateManga.awaitUpdateFetchInterval(
                    // Custom intervals are negative
                    manga.copy(fetchInterval = -interval),
                )
            ) {
                val updatedManga = mangaRepository.getMangaById(manga.id)
                updateSuccessState { it.copy(manga = updatedManga) }
            }
        }
    }

    /**
     * Returns true if the manga has any downloads.
     */
    private fun hasDownloads(): Boolean {
        val manga = successState?.manga ?: return false
        return downloadManager.getDownloadCount(manga) > 0
    }

    private suspend fun hasLocalNovelFiles(): Boolean {
        val manga = successState?.manga ?: return false
        if (!manga.isLocalNovel()) return false

        return withContext(Dispatchers.IO) {
            storageManager.getLocalNovelSourceDirectory()
                ?.findFile(manga.url)
                ?.exists() == true
        }
    }

    /**
     * Deletes all the downloads for the manga.
     */
    private fun deleteDownloads() {
        val state = successState ?: return
        appScope.launch { downloadManager.deleteManga(state.manga, state.source) }
    }

    private suspend fun deleteLocalNovelFiles() {
        val state = successState ?: return
        val deleted = withContext(NonCancellable + Dispatchers.IO) {
            storageManager.getLocalNovelSourceDirectory()
                ?.findFile(state.manga.url)
                ?.delete()
                ?: false
        }

        if (!deleted) {
            logcat(LogPriority.WARN) {
                "Failed to delete local novel files for ${state.manga.title} (${state.manga.url})"
            }
        }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.await().filterNot { it.isSystemCategory }
    }

    // Categories of the given content types plus the universal ones; a mix only fits the universal ones
    private suspend fun getCategoriesFor(contentTypes: Set<Int>): List<Category> {
        val contentType = contentTypes.singleOrNull()
        return getCategories().filter {
            it.contentType == Category.CONTENT_TYPE_ALL || it.contentType == contentType
        }
    }

    private val Manga.categoryContentType: Int
        get() = if (isNovel) Category.CONTENT_TYPE_NOVEL else Category.CONTENT_TYPE_MANGA

    /**
     * Gets the category id's the manga is in, if the manga is not in a category, returns the default id.
     *
     * @param manga the manga to get categories from.
     * @return Array of category ids the manga is in, if none returns default id
     */
    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(categories)
        if (manga.favorite) return

        viewModelScope.launch(Dispatchers.IO) {
            updateManga.awaitUpdateFavorite(manga.id, true)
        }
    }

    /**
     * Move the given manga to categories.
     *
     * @param categories the selected categories.
     */
    private fun moveMangaToCategories(categories: List<Category>) {
        val categoryIds = categories.map { it.id }
        moveMangaToCategory(categoryIds)
    }

    private fun moveMangaToCategory(categoryIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            setMangaCategories.await(mangaId, categoryIds)
        }
    }

    /**
     * Move the given manga to the category.
     *
     * @param category the selected category, or null for default category.
     */
    private fun moveMangaToCategory(category: Category?) {
        moveMangaToCategories(listOfNotNull(category))
    }

    /**
     * Update the alternative titles of the manga.
     */
    fun updateAlternativeTitles(alternativeTitles: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            updateManga.awaitUpdateAlternativeTitles(mangaId, alternativeTitles)
            getLibraryManga.applyMangaDetailUpdate(mangaId) { it.copy(alternativeTitles = alternativeTitles) }
        }
    }

    /**
     * Swap an alternative title to become the main title.
     * The current main title is added to the alt titles list.
     */
    fun swapMainTitle(newMainTitle: String, updatedAltTitles: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = mangaRepository.getMangaByIdOrNull(mangaId)
            val oldTitle = current?.title
            // Downloads/quotes/translations all live under directories keyed on the title. Relocate
            // them BEFORE committing the new title to the DB so a failure can't leave the DB pointing
            // at a title with no files behind it (the same ordering the source-migration path uses).
            // Each move is best-effort like DownloadManager.renameManga and is serialized against
            // concurrent writes by the per-novel lock inside the quote/translation repositories.
            if (current != null && oldTitle != null && oldTitle != newMainTitle) {
                val sourceName = sourceManager.getOrStub(current.source).toString()
                runCatching { downloadManager.renameManga(current, newMainTitle) }
                    .onFailure { logcat(LogPriority.ERROR, it) { "Failed to move downloads on title swap" } }
                runCatching { quoteManager.renameNovel(sourceName, oldTitle, newMainTitle) }
                    .onFailure { logcat(LogPriority.ERROR, it) { "Failed to move quotes on title swap" } }
                runCatching { translatedChapterRepository.renameNovel(sourceName, oldTitle, newMainTitle) }
                    .onFailure { logcat(LogPriority.ERROR, it) { "Failed to move translations on title swap" } }
            }
            updateManga.awaitUpdateTitle(mangaId, newMainTitle)
            updateManga.awaitUpdateAlternativeTitles(mangaId, updatedAltTitles)
            getLibraryManga.applyMangaDetailUpdate(mangaId) {
                it.copy(title = newMainTitle, alternativeTitles = updatedAltTitles)
            }
        }
    }

    /**
     * Apply the edit dialog's fields in one pass. The override memo is read-modify-written once so
     * concurrent per-field updates can't clobber each other; a blank field reverts to source.
     */
    fun updateMangaInfo(
        description: String,
        tags: List<String>,
        author: String,
        artist: String,
        status: Long,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val manga = successState?.manga ?: return@launch
            val authorChanged = author != manga.author.orEmpty()
            val artistChanged = artist != manga.artist.orEmpty()
            val descriptionChanged = description != manga.description.orEmpty()
            val statusChanged = status != manga.status
            val tagsChanged = tags != manga.genre.orEmpty()

            if (!authorChanged && !artistChanged && !descriptionChanged && !statusChanged &&
                !tagsChanged
            ) {
                return@launch
            }

            setCustomMangaInfo.awaitWithFields(
                mangaId = mangaId,
                sourceSnapshot = tachiyomi.domain.manga.model.CustomMangaInfo(
                    author = manga.author,
                    artist = manga.artist,
                    description = manga.description,
                    genre = manga.genre,
                    status = manga.status,
                ),
                author = if (authorChanged) author else null,
                artist = if (artistChanged) artist else null,
                description = if (descriptionChanged) description else null,
                status = if (statusChanged) status else null,
                genre = if (tagsChanged) tags else null,
            )

            if (tagsChanged) getLibraryManga.applyMangaDetailUpdate(mangaId) { it.copy(genre = tags) }
        }
    }

    // Manga info - end

    // Chapters list - start

    private fun observeDownloads() {
        viewModelScope.launch {
            downloadManager.statusFlow()
                .filter { it.mangaId == mangaId }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .flowOn(Dispatchers.IO)
                .collect { updateDownloadState(it) }
        }

        viewModelScope.launch {
            downloadManager.progressFlow()
                .filter { it.mangaId == mangaId }
                .catch { error -> logcat(LogPriority.ERROR, error) }
                .flowOn(Dispatchers.IO)
                .collect { updateDownloadProgress(it) }
        }
    }

    private fun updateDownloadState(download: Download) {
        updateDownloadProgress(download)
        updateSuccessState { successState ->
            val modifiedIndex = successState.chapters.indexOfFirst { it.id == download.chapterId }
            if (modifiedIndex < 0) return@updateSuccessState successState
            if (successState.chapters[modifiedIndex].downloadState == download.status) {
                return@updateSuccessState successState
            }

            val newChapters = successState.chapters.toMutableList().apply {
                set(modifiedIndex, get(modifiedIndex).copy(downloadState = download.status))
            }
            successState.copy(chapters = newChapters)
        }
    }

    // Progress ticks often, so only the download indicators that read it recompose instead of every tick rebuilding
    // the chapter list
    private fun updateDownloadProgress(download: Download) {
        if (download.status == Download.State.DOWNLOADING) {
            downloadProgress[download.chapterId] = download.progress
        } else {
            downloadProgress.remove(download.chapterId)
        }
    }

    fun getDownloadProgress(chapterId: Long): Int {
        return downloadProgress[chapterId] ?: 0
    }

    private fun List<Chapter>.toChapterListItems(
        manga: Manga,
        translatedChapterIds: Set<Long> = emptySet(),
    ): List<ChapterList.Item> {
        val isMangaLocal = manga.isLocal() || manga.isLocalNovel()
        val queuedDownloads = if (isMangaLocal) emptyMap() else downloadManager.getQueuedDownloadsByChapterId()
        val downloadedChapterIds = if (isMangaLocal) {
            emptySet()
        } else {
            downloadManager.getDownloadedChapterIds(this, manga)
        }
        return map { chapter ->
            val activeDownload = queuedDownloads[chapter.id]
            val downloaded = isMangaLocal || chapter.id in downloadedChapterIds
            val downloadState = when {
                activeDownload != null -> activeDownload.status
                downloaded -> Download.State.DOWNLOADED
                else -> Download.State.NOT_DOWNLOADED
            }

            ChapterList.Item(
                chapter = chapter,
                downloadState = downloadState,
                selected = chapter.id in selectedChapterIds,
                hasTranslation = chapter.id in translatedChapterIds,
            )
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    fun chapterSwipe(chapterItem: ChapterList.Item, swipeAction: LibraryPreferences.ChapterSwipeAction) {
        viewModelScope.launch {
            executeChapterSwipeAction(chapterItem, swipeAction)
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    private fun executeChapterSwipeAction(
        chapterItem: ChapterList.Item,
        swipeAction: LibraryPreferences.ChapterSwipeAction,
    ) {
        val chapter = chapterItem.chapter
        when (swipeAction) {
            LibraryPreferences.ChapterSwipeAction.ToggleRead -> {
                markChaptersRead(listOf(chapter), !chapter.read)
            }
            LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> {
                bookmarkChapters(listOf(chapter), !chapter.bookmark)
            }
            LibraryPreferences.ChapterSwipeAction.Download -> {
                val downloadAction: ChapterDownloadAction = when (chapterItem.downloadState) {
                    Download.State.ERROR,
                    Download.State.NOT_DOWNLOADED,
                    -> ChapterDownloadAction.START_NOW
                    Download.State.QUEUE,
                    Download.State.DOWNLOADING,
                    -> ChapterDownloadAction.CANCEL
                    Download.State.DOWNLOADED -> ChapterDownloadAction.DELETE
                }
                runChapterDownloadActions(
                    items = listOf(chapterItem),
                    action = downloadAction,
                )
            }
            LibraryPreferences.ChapterSwipeAction.Disabled -> throw IllegalStateException()
        }
    }

    /**
     * Returns the next unread chapter or null if everything is read.
     */
    fun getNextUnreadChapter(): Chapter? {
        val successState = successState ?: return null
        return successState.chapters.getNextUnread(successState.manga)
    }

    private fun getUnreadChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> !chapter.read && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun getUnreadChaptersSorted(): List<Chapter> {
        val manga = successState?.manga ?: return emptyList()
        val chaptersSorted = getUnreadChapters().sortedWith(getChapterSort(manga))
        return if (manga.sortDescending()) chaptersSorted.reversed() else chaptersSorted
    }

    private fun getBookmarkedChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> chapter.bookmark && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun startDownload(
        chapters: List<Chapter>,
        startNow: Boolean,
    ) {
        val successState = successState ?: return

        appScope.launch(Dispatchers.IO) {
            if (startNow) {
                val chapterId = chapters.singleOrNull()?.id ?: return@launch
                downloadManager.startDownloadNow(chapterId)
            } else {
                downloadChapters(chapters)
                toggleAllSelection(false)
            }

            if (!isFavorited && !successState.hasPromptedToAddBefore) {
                updateSuccessState { state ->
                    state.copy(hasPromptedToAddBefore = true)
                }
                val result = snackbarHostState.showSnackbar(
                    message = context.stringResource(MR.strings.snack_add_to_library),
                    actionLabel = context.stringResource(MR.strings.action_add),
                    withDismissAction = true,
                )
                if (result == SnackbarResult.ActionPerformed && !isFavorited) {
                    toggleFavorite()
                }
            }
        }
    }

    fun runChapterDownloadActions(
        items: List<ChapterList.Item>,
        action: ChapterDownloadAction,
    ) {
        when (action) {
            ChapterDownloadAction.START -> {
                startDownload(items.map { it.chapter }, false)
                if (items.any { it.downloadState == Download.State.ERROR }) {
                    downloadManager.startDownloads()
                }
            }
            ChapterDownloadAction.START_NOW -> {
                val chapter = items.singleOrNull()?.chapter ?: return
                startDownload(listOf(chapter), true)
            }
            ChapterDownloadAction.CANCEL -> {
                val chapterId = items.singleOrNull()?.id ?: return
                cancelDownload(chapterId)
            }
            ChapterDownloadAction.DELETE -> {
                deleteChapters(items.map { it.chapter })
            }
        }
    }

    fun runDownloadAction(action: DownloadAction) {
        val chaptersToDownload = when (action) {
            DownloadAction.NEXT_1_CHAPTER -> getUnreadChaptersSorted().take(1)
            DownloadAction.NEXT_5_CHAPTERS -> getUnreadChaptersSorted().take(5)
            DownloadAction.NEXT_10_CHAPTERS -> getUnreadChaptersSorted().take(10)
            DownloadAction.NEXT_25_CHAPTERS -> getUnreadChaptersSorted().take(25)
            DownloadAction.UNREAD_CHAPTERS -> getUnreadChapters()
            DownloadAction.BOOKMARKED_CHAPTERS -> getBookmarkedChapters()
        }
        if (chaptersToDownload.isNotEmpty()) {
            startDownload(chaptersToDownload, false)
        }
    }

    private fun cancelDownload(chapterId: Long) {
        val activeDownload = downloadManager.getQueuedDownloadOrNull(chapterId) ?: return
        viewModelScope.launch {
            downloadManager.cancelQueuedDownloads(listOf(activeDownload))
            updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
        }
    }

    fun markPreviousChapterRead(pointer: Chapter) {
        val manga = successState?.manga ?: return
        val chapters = filteredChapters.orEmpty().map { it.chapter }
        val prevChapters = if (manga.sortDescending()) chapters.asReversed() else chapters
        val pointerPos = prevChapters.indexOf(pointer)
        if (pointerPos != -1) markChaptersRead(prevChapters.take(pointerPos), true)
    }

    /**
     * Mark the selected chapter list as read/unread.
     * @param chapters the list of selected chapters.
     * @param read whether to mark chapters as read or unread.
     */
    fun markChaptersRead(chapters: List<Chapter>, read: Boolean) {
        toggleAllSelection(false)
        if (chapters.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            // The read state is written even if the screen closes, the tracking prompt isn't
            appScope.launch(Dispatchers.IO) {
                setReadStatus.await(
                    read = read,
                    chapters = chapters.toTypedArray(),
                )

                val changedIds = chapters.map { it.id }.toSet()
                val chapterItems = successState?.chapters
                if (chapterItems != null) {
                    val newReadCount = chapterItems.count { item ->
                        if (item.chapter.id in changedIds) read else item.chapter.read
                    }.toLong()
                    val newBookmarkCount = chapterItems.count { item -> item.chapter.bookmark }.toLong()
                    getLibraryManga.applyChapterUpdates(
                        mangaId,
                        readCount = newReadCount,
                        bookmarkCount = newBookmarkCount,
                        lastRead = if (read) Clock.System.now() else null,
                    )
                }
            }.join()

            if (!read || successState?.hasLoggedInTrackers == false || autoTrackState == AutoTrackState.NEVER) {
                return@launch
            }

            refreshTrackers()

            val tracks = getTracks.await(mangaId)
            val maxChapterNumber = chapters.maxOf { it.chapterNumber }
            val shouldPromptTrackingUpdate = tracks.any { track -> maxChapterNumber > track.lastChapterRead }

            if (!shouldPromptTrackingUpdate) return@launch
            if (autoTrackState == AutoTrackState.ALWAYS) {
                trackChapter.await(context, mangaId, maxChapterNumber)
                withContext(Dispatchers.Main) {
                    context.toast(context.stringResource(MR.strings.trackers_updated_summary, maxChapterNumber.toInt()))
                }
                return@launch
            }

            val result = snackbarHostState.showSnackbar(
                message = context.stringResource(MR.strings.confirm_tracker_update, maxChapterNumber.toInt()),
                actionLabel = context.stringResource(MR.strings.action_ok),
                duration = SnackbarDuration.Short,
                withDismissAction = true,
            )

            if (result == SnackbarResult.ActionPerformed) {
                trackChapter.await(context, mangaId, maxChapterNumber)
            }
        }
    }

    private suspend fun refreshTrackers() {
        refreshTracks.await(mangaId)
            .filter { it.first != null }
            .forEach { (track, e) ->
                logcat(LogPriority.ERROR, e) {
                    "Failed to refresh track data mangaId=$mangaId for service ${track!!.id}"
                }
                withContext(Dispatchers.Main) {
                    context.toast(
                        context.stringResource(
                            MR.strings.track_error,
                            track!!.name,
                            e.message ?: "",
                        ),
                    )
                }
            }
    }

    /**
     * Downloads the given list of chapters with the manager.
     * @param chapters the list of chapters to download.
     */
    private suspend fun downloadChapters(chapters: List<Chapter>) {
        val manga = successState?.manga ?: return
        downloadManager.downloadChapters(manga, chapters)
    }

    /**
     * Bookmarks the given list of chapters.
     * @param chapters the list of chapters to bookmark.
     */
    fun bookmarkChapters(chapters: List<Chapter>, bookmarked: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            chapters
                .filterNot { it.bookmark == bookmarked }
                .map { ChapterUpdate(it.id) { bookmark = bookmarked } }
                .let { updateChapter.awaitAll(it) }

            val changedIds = chapters.map { it.id }.toSet()
            val chapterItems = successState?.chapters
            if (chapterItems != null) {
                val newBookmarkCount = chapterItems.count { item ->
                    if (item.chapter.id in changedIds) bookmarked else item.chapter.bookmark
                }.toLong()
                getLibraryManga.applyChapterUpdates(mangaId, bookmarkCount = newBookmarkCount)
            }
        }
        toggleAllSelection(false)
    }

    /**
     * Deletes the given list of chapter.
     *
     * @param chapters the list of chapters to delete.
     */
    fun deleteChapters(chapters: List<Chapter>) {
        appScope.launch(Dispatchers.IO) {
            try {
                successState?.let { state ->
                    downloadManager.deleteChapters(
                        chapters,
                        state.manga,
                        state.source,
                    )
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Refresh the cached library counts for this entry. Detached from the fetch: it takes the
     * library cache lock and rebuilds the cached list, so a background job holding that lock must
     * not keep the refresh indicator spinning after the chapters are already in the database.
     */
    private fun updateLibraryChapterCounts() {
        appScope.launch(Dispatchers.IO) {
            val allChapters = getMangaAndChapters.awaitChapters(mangaId)
            getLibraryManga.applyChapterUpdates(
                mangaId,
                totalChapters = allChapters.size.toLong(),
                readCount = allChapters.count { it.read }.toLong(),
                bookmarkCount = allChapters.count { it.bookmark }.toLong(),
            )
        }
    }

    private fun downloadNewChapters(chapters: List<Chapter>) {
        appScope.launch(Dispatchers.IO) {
            val manga = successState?.manga ?: return@launch
            val chaptersToDownload = filterChaptersForDownload.await(manga, chapters)

            if (chaptersToDownload.isNotEmpty()) {
                downloadChapters(chaptersToDownload)
            }
        }
    }

    /**
     * Sets the read filter and requests an UI update.
     * @param state whether to display only unread chapters or all chapters.
     */
    fun setUnreadFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_UNREAD
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_READ
        }
        appScope.launch(Dispatchers.IO) {
            setMangaChapterFlags.awaitSetUnreadFilter(manga, flag)
        }
    }

    /**
     * Sets the download filter and requests an UI update.
     * @param state whether to display only downloaded chapters or all chapters.
     */
    fun setDownloadedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_DOWNLOADED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_DOWNLOADED
        }

        appScope.launch(Dispatchers.IO) {
            setMangaChapterFlags.awaitSetDownloadedFilter(manga, flag)
        }
    }

    /**
     * Sets the bookmark filter and requests an UI update.
     * @param state whether to display only bookmarked chapters or all chapters.
     */
    fun setBookmarkedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_BOOKMARKED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_BOOKMARKED
        }

        appScope.launch(Dispatchers.IO) {
            setMangaChapterFlags.awaitSetBookmarkFilter(manga, flag)
        }
    }

    /**
     * Sets the active display mode.
     * @param mode the mode to set.
     */
    fun setDisplayMode(mode: Long) {
        val manga = successState?.manga ?: return

        appScope.launch(Dispatchers.IO) {
            setMangaChapterFlags.awaitSetDisplayMode(manga, mode)
        }
    }

    /**
     * Sets the sorting method and requests an UI update.
     * @param sort the sorting mode.
     */
    fun setSorting(sort: Long) {
        val manga = successState?.manga ?: return

        appScope.launch(Dispatchers.IO) {
            setMangaChapterFlags.awaitSetSortingModeOrFlipOrder(manga, sort)
        }
    }

    fun setCurrentSettingsAsDefault(applyToExisting: Boolean) {
        val manga = successState?.manga ?: return
        appScope.launch(Dispatchers.IO) {
            libraryPreferences.setChapterSettingsDefault(manga)
            if (applyToExisting) {
                setMangaDefaultChapterFlags.awaitAll()
            }
            snackbarHostState.showSnackbar(message = context.stringResource(MR.strings.chapter_settings_updated))
        }
    }

    fun resetToDefaultSettings() {
        val manga = successState?.manga ?: return
        appScope.launch(Dispatchers.IO) {
            setMangaDefaultChapterFlags.await(manga)
        }
    }

    fun toggleSelection(
        item: ChapterList.Item,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        updateSuccessState { successState ->
            val newChapters = successState.processedChapters.toMutableList().apply {
                val selectedIndex = successState.processedChapters.indexOfFirst { it.id == item.chapter.id }
                if (selectedIndex < 0) return@apply

                val selectedItem = get(selectedIndex)
                if ((selectedItem.selected && selected) || (!selectedItem.selected && !selected)) return@apply

                val firstSelection = none { it.selected }
                set(selectedIndex, selectedItem.copy(selected = selected))
                selectedChapterIds.addOrRemove(item.id, selected)

                if (selected && fromLongPress) {
                    if (firstSelection) {
                        selectedPositions[0] = selectedIndex
                        selectedPositions[1] = selectedIndex
                    } else {
                        // Try to select the items in-between when possible
                        val range: IntRange
                        if (selectedIndex < selectedPositions[0]) {
                            range = selectedIndex + 1..<selectedPositions[0]
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            range = (selectedPositions[1] + 1)..<selectedIndex
                            selectedPositions[1] = selectedIndex
                        } else {
                            // Just select itself
                            range = IntRange.EMPTY
                        }

                        range.forEach {
                            val inbetweenItem = get(it)
                            if (!inbetweenItem.selected) {
                                selectedChapterIds.add(inbetweenItem.id)
                                set(it, inbetweenItem.copy(selected = true))
                            }
                        }
                    }
                } else if (!fromLongPress) {
                    if (!selected) {
                        if (selectedIndex == selectedPositions[0]) {
                            selectedPositions[0] = indexOfFirst { it.selected }
                        } else if (selectedIndex == selectedPositions[1]) {
                            selectedPositions[1] = indexOfLast { it.selected }
                        }
                    } else {
                        if (selectedIndex < selectedPositions[0]) {
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            selectedPositions[1] = selectedIndex
                        }
                    }
                }
            }
            successState.copy(chapters = newChapters)
        }
    }

    fun toggleAllSelection(selected: Boolean) {
        updateSuccessState { successState ->
            val newChapters = successState.chapters.map {
                selectedChapterIds.addOrRemove(it.id, selected)
                it.copy(selected = selected)
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    fun invertSelection() {
        updateSuccessState { successState ->
            val newChapters = successState.chapters.map {
                selectedChapterIds.addOrRemove(it.id, !it.selected)
                it.copy(selected = !it.selected)
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            successState.copy(chapters = newChapters)
        }
    }

    // Chapters list - end

    // Track sheet - start

    private fun observeTrackers() {
        val manga = successState?.manga ?: return

        viewModelScope.launch(Dispatchers.IO) {
            combine(
                getTracks.subscribe(manga.id).catch { logcat(LogPriority.ERROR, it) },
                trackerManager.loggedInTrackersFlow(),
            ) { mangaTracks, loggedInTrackers ->
                // Show only if the service supports this manga's source
                val supportedTrackers = loggedInTrackers.filter { (it as? EnhancedTracker)?.accept(source!!) ?: true }
                val supportedTrackerIds = supportedTrackers.map { it.id }.toHashSet()
                val supportedTrackerTracks = mangaTracks.filter { it.trackerId in supportedTrackerIds }
                supportedTrackerTracks.size to supportedTrackers.isNotEmpty()
            }
                .distinctUntilChanged()
                .collectLatest { (trackingCount, hasLoggedInTrackers) ->
                    updateSuccessState {
                        it.copy(
                            trackingCount = trackingCount,
                            hasLoggedInTrackers = hasLoggedInTrackers,
                        )
                    }
                }
        }
    }

    // Track sheet - end

    sealed interface Dialog {
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class ChangeDuplicatesCategory(
            val mangas: List<Manga>,
            val initialSelection: List<CheckboxState<Category>>,
            val returnTo: DuplicateManga,
        ) : Dialog
        data class DeleteChapters(val chapters: List<Chapter>) : Dialog
        data class RemoveChaptersFromDb(val chapters: List<Chapter>) : Dialog
        data class DuplicateManga(
            val manga: Manga,
            val duplicates: List<MangaWithChapterCount>,
            // False for an entry already in the library, where toggling favorite would remove it.
            val canAddAnyway: Boolean,
            val selectedIds: Set<Long> = emptySet(),
        ) : Dialog
        data class SimilarNovels(
            val similarNovels: List<MangaWithChapterCount>,
            val categories: List<Category>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
        data class SetFetchInterval(val manga: Manga) : Dialog
        data class Edit(val manga: Manga) : Dialog
        data object ClearCustomInfo : Dialog
        data class TranslateMangaDetails(val manga: Manga) : Dialog
        data class ExportEpub(val manga: Manga, val chapters: List<Chapter>) : Dialog
        data class ConfirmTranslateChapters(
            val manga: Manga,
            val chapters: List<Chapter>,
            val forceRetranslate: Boolean,
        ) : Dialog

        /** [result] is null while counting is in progress. */
        data class WordCount(
            val checkedChapters: Int,
            val chaptersToCount: Int,
            val result: WordDensity? = null,
            // A cancelled count's late workers must not move a newer dialog's progress.
            val runId: Long = 0,
        ) : Dialog
        data object RemoveFromLibrary : Dialog
        data object SettingsSheet : Dialog
        data object TrackSheet : Dialog
        data object FullCover : Dialog
    }

    fun dismissDialog() {
        wordCountJob?.cancel()
        updateSuccessState { it.copy(dialog = null) }
    }

    fun showDeleteChapterDialog(chapters: List<Chapter>) {
        updateSuccessState { it.copy(dialog = Dialog.DeleteChapters(chapters)) }
    }

    fun showRemoveChaptersFromDbDialog(chapters: List<Chapter>) {
        updateSuccessState { it.copy(dialog = Dialog.RemoveChaptersFromDb(chapters)) }
    }

    fun removeChaptersFromDb(chapters: List<Chapter>) {
        appScope.launch(Dispatchers.IO) {
            removeChapters.await(chapters)
        }
    }

    private suspend fun translatedChapterIdsFor(manga: Manga, chapters: List<Chapter>): Set<Long> =
        translatedChapterRepository.filterTranslatedChapters(
            sourceName = sourceManager.getOrStub(manga.source).toString(),
            novelTitle = manga.title,
            targetLanguage = translationService.getLastTargetLanguage(),
            chapters = chapters.map { ChapterRef(it.id, it.name, it.url) },
        )

    fun deleteTranslations(chapters: List<Chapter>) {
        val manga = successState?.manga ?: return
        appScope.launch(Dispatchers.IO) {
            val chapterIds = chapters.map { it.id }.toSet()
            translatedChapterRepository.deleteAllForChapters(
                sourceName = sourceManager.getOrStub(manga.source).toString(),
                novelTitle = manga.title,
                chapters = chapters.map { ChapterRef(it.id, it.name, it.url) },
            )
            // Update the UI to reflect that these chapters no longer have translations
            updateSuccessState { state ->
                state.copy(
                    chapters = state.chapters.map { item ->
                        if (item.chapter.id in chapterIds) {
                            item.copy(hasTranslation = false)
                        } else {
                            item
                        }
                    },
                )
            }
        }
    }

    fun showSettingsDialog() {
        updateSuccessState { it.copy(dialog = Dialog.SettingsSheet) }
    }

    fun showTrackDialog() {
        updateSuccessState { it.copy(dialog = Dialog.TrackSheet) }
    }

    fun showCoverDialog() {
        updateSuccessState { it.copy(dialog = Dialog.FullCover) }
    }

    fun showMigrateDialog(duplicate: Manga) {
        val manga = successState?.manga ?: return
        // Migrate replaces current and keeps target, so the entry the user picked is the kept one.
        val dialog = if (manga.favorite) {
            Dialog.Migrate(current = manga, target = duplicate)
        } else {
            Dialog.Migrate(current = duplicate, target = manga)
        }
        updateSuccessState { it.copy(dialog = dialog) }
    }

    /**
     * Show dialog to find duplicates for this specific manga in the library.
     * This allows users to find potential duplicates even for manga already in the library.
     */
    fun showFindDuplicatesDialog() {
        val manga = successState?.manga ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val duplicates = getDuplicateLibraryManga(manga, force = true)
            withContext(Dispatchers.Main) {
                if (duplicates.isNotEmpty()) {
                    updateSuccessState {
                        it.copy(dialog = Dialog.DuplicateManga(manga, duplicates, canAddAnyway = !manga.favorite))
                    }
                } else {
                    // Show a snackbar or toast instead of dialog if no duplicates found
                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.duplicate_no_duplicates))
                }
            }
        }
    }

    fun showSimilarNovelsDialog() {
        val state = successState ?: return
        viewModelScope.launch(Dispatchers.IO) {
            // Load similar novels on demand to avoid slow queries on page init
            val similarNovels = if (state.similarNovels.isEmpty()) {
                findDuplicateNovels.findSimilarTo(state.manga.id, state.manga.title)
            } else {
                state.similarNovels
            }
            val categories = getCategories.await()
            withContext(Dispatchers.Main) {
                updateSuccessState {
                    it.copy(
                        similarNovels = similarNovels,
                        dialog = Dialog.SimilarNovels(similarNovels, categories),
                    )
                }
            }
        }
    }

    fun showEditDialog() {
        val manga = successState?.manga ?: return
        updateSuccessState { it.copy(dialog = Dialog.Edit(manga)) }
    }

    fun showClearCustomInfoDialog() {
        updateSuccessState { it.copy(dialog = Dialog.ClearCustomInfo) }
    }

    /**
     * Drop all custom metadata overrides for this manga and re-fetch details so the source values
     * repopulate the entry.
     */
    fun clearCustomInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            val restoredFromSnapshot = setCustomMangaInfo.clear(mangaId)
            if (!restoredFromSnapshot) {
                fetchAllFromSource(manualFetch = true, fetchDetails = true, fetchChapters = false)
            }
        }
    }

    fun updateTitle(title: String) {
        viewModelScope.launch(Dispatchers.IO) {
            updateManga.awaitUpdateTitle(mangaId, title)
        }
    }

    /**
     * Update the URL of the manga.
     */
    fun updateUrl(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!updateManga.awaitUpdateUrl(mangaId, url)) {
                snackbarHostState.showSnackbar(context.stringResource(MR.strings.internal_error))
            }
        }
    }

    fun showExportEpubDialog() {
        val manga = successState?.manga ?: return
        val chapterItems = successState?.chapters ?: return
        // Only include chapters that are downloaded or have a translation
        val exportableChapters = chapterItems.filter {
            it.downloadState == Download.State.DOWNLOADED || it.hasTranslation
        }.map { it.chapter }
        updateSuccessState { it.copy(dialog = Dialog.ExportEpub(manga, exportableChapters)) }
    }

    private var wordCountJob: Job? = null
    private var wordCountRun = 0L

    /**
     * Count the words of every downloaded chapter (every chapter for local entries) off the main
     * thread, reporting progress and the resulting [WordDensity] through [Dialog.WordCount].
     */
    fun showWordCountDialog() {
        val state = successState ?: return
        val manga = state.manga
        val isLocalEntry = manga.isLocal() || manga.isLocalNovel()
        val chapters = state.chapters
            .filter { isLocalEntry || it.isDownloaded }
            .map { it.chapter }
        val totalChapters = state.chapters.size

        wordCountJob?.cancel()
        val runId = ++wordCountRun
        updateSuccessState {
            it.copy(dialog = Dialog.WordCount(checkedChapters = 0, chaptersToCount = chapters.size, runId = runId))
        }
        if (chapters.isEmpty()) return

        wordCountJob = viewModelScope.launch(Dispatchers.IO) {
            val source = sourceManager.getOrStub(manga.source)
            val contentReader = ChapterContentReader(context, downloadProvider)
            val totalWordsCounter = AtomicLong()
            val countedCounter = AtomicInteger()
            val checkedCounter = AtomicInteger()
            val permits = Semaphore(WORD_COUNT_PARALLELISM)
            // Closed only once every chapter's read has returned, cancelled or not.
            contentReader.openChapterTextReader(manga, source, isLocalEntry).use { reader ->
                coroutineScope {
                    chapters.map { chapter ->
                        async {
                            permits.withPermit {
                                ensureActive()
                                val content = try {
                                    reader.read(chapter)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    logcat(LogPriority.WARN, e) { "Word count: failed to read chapter ${chapter.name}" }
                                    null
                                }
                                if (content != null) {
                                    totalWordsCounter.addAndGet(WordDensity.countWords(content).toLong())
                                    countedCounter.incrementAndGet()
                                }
                                val checked = checkedCounter.incrementAndGet()
                                ensureActive()
                                if (checked % WORD_COUNT_PROGRESS_STEP == 0 || checked == chapters.size) {
                                    updateWordCountDialog(runId) {
                                        it.copy(checkedChapters = maxOf(it.checkedChapters, checked))
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
            val totalWords = totalWordsCounter.get()
            val countedChapters = countedCounter.get()
            val unreadableChapters = chapters.size - countedChapters
            val result = WordDensity(
                totalWords = totalWords,
                countedChapters = countedChapters,
                totalChapters = totalChapters,
                unreadableChapters = unreadableChapters,
            )
            updateWordCountDialog(runId) { it.copy(result = result) }
        }
    }

    private inline fun updateWordCountDialog(runId: Long, func: (Dialog.WordCount) -> Dialog.WordCount) {
        updateSuccessState { state ->
            val dialog = state.dialog as? Dialog.WordCount ?: return@updateSuccessState state
            if (dialog.runId != runId) return@updateSuccessState state
            state.copy(dialog = func(dialog))
        }
    }

    /**
     * Translate manga details (title, description, tags) and save translated title to alternative titles.
     */
    fun translateMangaDetails() {
        val manga = successState?.manga ?: return
        updateSuccessState { it.copy(dialog = Dialog.TranslateMangaDetails(manga)) }
    }

    fun applyTranslatedDetails(details: eu.kanade.presentation.manga.components.TranslatedMangaDetails) {
        val manga = successState?.manga ?: return
        viewModelScope.launch(Dispatchers.IO) {
            // Handle genres - merge or replace based on user preference
            val finalGenres = when {
                details.translatedGenres == null -> null
                details.mergeGenres -> {
                    val existingGenres = manga.genre ?: emptyList()
                    (existingGenres + details.translatedGenres).distinct()
                }
                else -> details.translatedGenres
            }

            if (details.addToAltTitles && !details.translatedTitle.isNullOrBlank() &&
                details.translatedTitle != manga.title
            ) {
                val currentAltTitles = manga.alternativeTitles.toMutableList()
                if (!currentAltTitles.contains(details.translatedTitle)) {
                    currentAltTitles.add(0, details.translatedTitle)
                    updateManga.awaitUpdateAlternativeTitles(mangaId, currentAltTitles)
                }
            }

            if (details.translatedDescription != null) {
                updateManga.awaitUpdateDescription(mangaId, details.translatedDescription)
            }

            var newNotes = manga.notes
            if (details.translatedDescription != null) {
                val descBlock = "Translated Description:\n${details.translatedDescription}"
                val descRegex = Regex("""Translated Description:\n[\s\S]*?(?=\n\nTranslated Tags:|$)""")
                newNotes = if (newNotes.isBlank()) {
                    descBlock
                } else if (descRegex.containsMatchIn(newNotes)) {
                    descRegex.replace(newNotes, descBlock)
                } else {
                    "$newNotes\n\n$descBlock"
                }
            }

            if (details.saveTagsToNotes && !details.translatedGenres.isNullOrEmpty()) {
                val tagsString = "Translated Tags: ${details.translatedGenres.joinToString(", ")}"
                val tagsRegex = Regex("""Translated Tags:.*""")
                newNotes = if (newNotes.isBlank()) {
                    tagsString
                } else if (tagsRegex.containsMatchIn(newNotes)) {
                    tagsRegex.replace(newNotes, tagsString)
                } else {
                    "$newNotes\n\n$tagsString"
                }
            }

            if (newNotes != manga.notes) {
                updateManga.awaitUpdateNotes(mangaId, newNotes)
            }

            if (finalGenres != null && finalGenres.isNotEmpty()) {
                updateManga.awaitUpdateGenre(mangaId, finalGenres)
                getLibraryManga.applyMangaDetailUpdate(mangaId) { it.copy(genre = finalGenres) }
            }
        }

        dismissDialog()
    }

    /**
     * Ask to translate every downloaded chapter.
     * @param forceRetranslate if true, retranslate even already-translated chapters.
     */
    fun translateDownloadedChapters(forceRetranslate: Boolean = false) {
        val state = successState ?: return
        val manga = state.manga

        viewModelScope.launch(Dispatchers.IO) {
            if (!checkTranslationEnabled()) return@launch

            val downloadedChapters = state.chapters.filter { it.isDownloaded }.map { it.chapter }

            if (downloadedChapters.isEmpty()) {
                withContext(Dispatchers.Main) {
                    snackbarHostState.showSnackbar(
                        context.stringResource(TDMR.strings.no_downloaded_chapters),
                    )
                }
                return@launch
            }

            val chaptersToTranslate = untranslatedChapters(manga, downloadedChapters, forceRetranslate)
            if (chaptersToTranslate.isEmpty()) {
                val message = if (allQueued(downloadedChapters, forceRetranslate)) {
                    TDMR.strings.translation_nothing_queued
                } else {
                    MR.strings.translation_all_downloaded_already_translated
                }
                withContext(Dispatchers.Main) { snackbarHostState.showSnackbar(context.stringResource(message)) }
                return@launch
            }

            updateSuccessState {
                it.copy(dialog = Dialog.ConfirmTranslateChapters(manga, chaptersToTranslate, forceRetranslate))
            }
        }
    }

    /**
     * Queue selected chapters for translation.
     */
    fun translateSelectedChapters(chapters: List<Chapter>, forceRetranslate: Boolean = false) {
        val state = successState ?: return
        val manga = state.manga

        viewModelScope.launch(Dispatchers.IO) {
            if (!checkTranslationEnabled()) return@launch

            val chaptersToTranslate = untranslatedChapters(manga, chapters, forceRetranslate)
            if (chaptersToTranslate.isEmpty()) {
                val message = if (allQueued(chapters, forceRetranslate)) {
                    TDMR.strings.translation_nothing_queued
                } else {
                    MR.strings.translation_selected_already_translated
                }
                withContext(Dispatchers.Main) { snackbarHostState.showSnackbar(context.stringResource(message)) }
                return@launch
            }

            queueTranslations(manga, chaptersToTranslate, forceRetranslate)
        }
    }

    fun confirmTranslateChapters(dialog: Dialog.ConfirmTranslateChapters) {
        dismissDialog()
        viewModelScope.launch(Dispatchers.IO) {
            queueTranslations(dialog.manga, dialog.chapters, dialog.forceRetranslate)
        }
    }

    private suspend fun checkTranslationEnabled(): Boolean {
        if (translationPreferences.translationEnabled().get()) return true
        withContext(Dispatchers.Main) {
            snackbarHostState.showSnackbar(context.stringResource(TDMR.strings.translation_disabled))
        }
        return false
    }

    private suspend fun untranslatedChapters(
        manga: Manga,
        chapters: List<Chapter>,
        forceRetranslate: Boolean,
    ): List<Chapter> {
        val notQueued = chapters.filter { !translationService.isQueued(it.id, forceRetranslate) }
        if (forceRetranslate) return notQueued
        val translatedIds = translatedChapterIdsFor(manga, notQueued)
        return notQueued.filter { it.id !in translatedIds }
    }

    // Chapters left out only because they are queued or translating are not "already translated".
    private fun allQueued(chapters: List<Chapter>, forceRetranslate: Boolean): Boolean =
        chapters.isNotEmpty() && chapters.all { translationService.isQueued(it.id, forceRetranslate) }

    private suspend fun queueTranslations(manga: Manga, chapters: List<Chapter>, forceRetranslate: Boolean) {
        // The confirm dialog can stay open while translation is turned off.
        if (!checkTranslationEnabled()) return
        val queued = translationService.enqueueAll(
            manga,
            chapters,
            TranslationService.PRIORITY_NORMAL,
            forceRetranslate,
        )
        TranslationJob.start(context)
        withContext(Dispatchers.Main) {
            snackbarHostState.showSnackbar(
                if (queued > 0) {
                    context.pluralStringResource(TDMR.plurals.translation_queued, queued, queued)
                } else {
                    context.stringResource(TDMR.strings.translation_nothing_queued)
                },
            )
        }
    }

    /**
     * Export novel as EPUB file via the background EpubExportJob.
     */
    fun exportAsEpub(
        manga: Manga,
        chapters: List<Chapter>,
        uri: android.net.Uri,
        options: eu.kanade.presentation.library.components.EpubExportOptions =
            eu.kanade.presentation.library.components.EpubExportOptions(),
    ) {
        EpubExportJob.start(
            context = context,
            mangaIds = listOf(manga.id),
            outputUri = uri,
            downloadedOnly = options.downloadedOnly,
            translationMode = options.translationMode,
            joinVolumes = options.joinVolumes,
            includeChapterCount = options.includeChapterCount,
            includeChapterRange = options.includeChapterRange,
            includeStatus = options.includeStatus,
            includeVolumeNumber = options.includeVolumeNumber,
            includeCustomCss = options.includeCustomCss,
            includeCustomJs = options.includeCustomJs,
        )

        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                snackbarHostState.showSnackbar(
                    context.stringResource(TDMR.strings.export_epub_started),
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }

    fun setExcludedScanlators(excludedScanlators: Set<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            setExcludedScanlators.await(mangaId, excludedScanlators)
        }
    }

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data class Success(
            val manga: Manga,
            val source: Source,
            val isFromSource: Boolean,
            val chapters: List<ChapterList.Item>,
            val availableScanlators: Set<String>,
            val excludedScanlators: Set<String>,
            val trackingCount: Int = 0,
            val hasLoggedInTrackers: Boolean = false,
            val isRefreshingData: Boolean = false,
            val dialog: Dialog? = null,
            val hasPromptedToAddBefore: Boolean = false,
            val hideMissingChapters: Boolean = false,
            val isNovel: Boolean = false,
            val similarNovels: List<MangaWithChapterCount> = emptyList(),
            val categories: List<Category> = emptyList(),
            val showSourceName: Boolean = true,
        ) : State {
            val processedChapters by lazy {
                chapters.applyFilters(manga).toList()
            }

            val isAnySelected by lazy {
                chapters.fastAny { it.selected }
            }

            val selectedChapters by lazy {
                processedChapters.fastFilter { it.selected }
            }

            val hasUnreadChapters by lazy {
                processedChapters.fastAny { !it.chapter.read }
            }

            val hasReadChapters by lazy {
                chapters.fastAny { it.chapter.read }
            }

            val missingChapterCount by lazy {
                if (hideMissingChapters) return@lazy 0
                processedChapters.fastMap { it.chapter.chapterNumber }.missingChaptersCount()
            }

            val chapterListItems by lazy {
                if (hideMissingChapters) {
                    return@lazy processedChapters
                }

                processedChapters.insertSeparators { before, after ->
                    val (lowerChapter, higherChapter) = if (manga.sortDescending()) {
                        after to before
                    } else {
                        before to after
                    }
                    if (higherChapter == null) return@insertSeparators null

                    if (lowerChapter == null) {
                        floor(higherChapter.chapter.chapterNumber)
                            .toInt()
                            .minus(1)
                            .coerceAtLeast(0)
                    } else {
                        calculateChapterGap(higherChapter.chapter, lowerChapter.chapter)
                    }
                        .takeIf { it > 0 }
                        ?.let { missingCount ->
                            ChapterList.MissingCount(
                                id = "${lowerChapter?.id}-${higherChapter.id}",
                                count = missingCount,
                            )
                        }
                }
            }

            val scanlatorFilterActive: Boolean
                get() = excludedScanlators.intersect(availableScanlators).isNotEmpty()

            val filterActive: Boolean
                get() = scanlatorFilterActive || manga.chaptersFiltered()

            /**
             * Applies the view filters to the list of chapters obtained from the database.
             * @return an observable of the list of chapters filtered and sorted.
             */
            private fun List<ChapterList.Item>.applyFilters(manga: Manga): Sequence<ChapterList.Item> {
                val unreadFilter = manga.unreadFilter
                val downloadedFilter = manga.downloadedFilter
                val bookmarkedFilter = manga.bookmarkedFilter
                return asSequence()
                    .filter { (chapter) -> applyFilter(unreadFilter) { !chapter.read } }
                    .filter { (chapter) -> applyFilter(bookmarkedFilter) { chapter.bookmark } }
                    .filter { applyFilter(downloadedFilter) { it.isDownloaded } }
                    .sortedWith { (chapter1), (chapter2) -> getChapterSort(manga).invoke(chapter1, chapter2) }
            }
        }
    }
}

@Immutable
sealed class ChapterList {
    @Immutable
    data class MissingCount(
        val id: String,
        val count: Int,
    ) : ChapterList()

    @Immutable
    data class Item(
        val chapter: Chapter,
        val downloadState: Download.State,
        val selected: Boolean = false,
        val hasTranslation: Boolean = false,
    ) : ChapterList() {
        val id = chapter.id
        val isDownloaded = downloadState == Download.State.DOWNLOADED
    }
}
