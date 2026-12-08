package mihon.feature.migration.list

import android.content.Context
import androidx.annotation.FloatRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.work.WorkInfo
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import mihon.domain.migration.MigrationJob
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MigrationListViewModel(
    private val mangaIds: Collection<Long>,
    extraSearchQuery: String?,
    private val context: Context = Injekt.get(),
    private val preferences: SourcePreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val migrateManga: MigrateMangaUseCase = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
) : ViewModel() {

    val state: StateFlow<MigrationListViewModel.State>
        field = MutableStateFlow<MigrationListViewModel.State>(State())

    companion object {
        val MANGA_IDS_KEY = CreationExtras.Key<Collection<Long>>()

        val EXTRA_SEARCH_QUERY_KEY = CreationExtras.Key<String?>()

        val Factory = viewModelFactory {
            initializer {
                MigrationListViewModel(
                    mangaIds = get(MANGA_IDS_KEY)!!,
                    extraSearchQuery = get(EXTRA_SEARCH_QUERY_KEY),
                )
            }
        }
    }

    private val smartSearchEngine = SmartSourceSearchEngine(extraSearchQuery)

    val items
        inline get() = state.value.items

    private val hideUnmatched = preferences.migrationHideUnmatched.get()
    private val hideWithoutUpdates = preferences.migrationHideWithoutUpdates.get()

    private val navigateBackChannel = Channel<Unit>()
    val navigateBackEvent = navigateBackChannel.receiveAsFlow()

    private val migrationFailedChannel = Channel<Unit>()
    val migrationFailedEvent = migrationFailedChannel.receiveAsFlow()

    private var migrateJob: Job? = null

    init {
        viewModelScope.launchIO {
            val manga = mangaIds
                .map {
                    async {
                        val manga = getManga.await(it) ?: return@async null
                        val chapterInfo = getChapterInfo(it)
                        MigratingManga(
                            manga = manga,
                            chapterCount = chapterInfo.chapterCount,
                            latestChapter = chapterInfo.latestChapter,
                            source = sourceManager.getOrStub(manga.source).getNameForMangaInfo(),
                            parentContext = viewModelScope.coroutineContext,
                        )
                    }
                }
                .awaitAll()
                .filterNotNull()
            state.update { it.copy(items = manga) }
            // isRunning(context) alone isn't enough here: MigrationJob is identified only by a
            // global TAG, so it would match any running job, including one started by a
            // different MigrationListViewModel for an unrelated manga set - which would skip the
            // search phase below entirely and later report false success for this screen's items.
            if (MigrationJob.isRunningFor(context, mangaIds)) {
                observeMigrationJob(estimatedTotal = manga.size)
            } else {
                runMigrations(manga)
            }
        }
    }

    private suspend fun getChapterInfo(id: Long) = getChaptersByMangaId.await(id).let { chapters ->
        ChapterInfo(
            latestChapter = chapters.maxOfOrNull { it.chapterNumber },
            chapterCount = chapters.size,
        )
    }

    private suspend fun Manga.toSuccessSearchResult(): SearchResult.Success {
        val chapterInfo = getChapterInfo(id)
        val source = sourceManager.getOrStub(source).getNameForMangaInfo()
        return SearchResult.Success(
            manga = this,
            chapterCount = chapterInfo.chapterCount,
            latestChapter = chapterInfo.latestChapter,
            source = source,
        )
    }

    private suspend fun runMigrations(mangas: List<MigratingManga>) {
        val prioritizeByChapters = preferences.migrationPrioritizeByChapters.get()
        val deepSearchMode = preferences.migrationDeepSearchMode.get()

        val sources = preferences.migrationSources.get()
            .mapNotNull { sourceManager.get(it) }

        for (manga in mangas) {
            if (!currentCoroutineContext().isActive) break
            if (manga.manga.id !in state.value.mangaIds) continue
            if (manga.searchResult.value != SearchResult.Searching) continue
            if (!manga.migrationScope.isActive) continue

            val result = try {
                manga.migrationScope.async {
                    if (prioritizeByChapters) {
                        val sourceSemaphore = Semaphore(5)
                        sources.map { source ->
                            async innerAsync@{
                                sourceSemaphore.withPermit {
                                    val result = searchSource(manga.manga, source, deepSearchMode)
                                    if (result == null || result.second.chapterCount == 0) return@innerAsync null
                                    result
                                }
                            }
                        }
                            .mapNotNull { it.await() }
                            .maxByOrNull { it.second.latestChapter ?: 0.0 }
                    } else {
                        sources.forEach { source ->
                            val result = searchSource(manga.manga, source, deepSearchMode)
                            if (result != null) return@async result
                        }
                        null
                    }
                }
                    .await()
            } catch (_: CancellationException) {
                continue
            }

            if (result != null && result.first.thumbnailUrl == null) {
                try {
                    updateMangaFromRemote(result.first, fetchDetails = true, manualFetch = true).getOrThrow().manga
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }

            manga.searchResult.value = result?.first?.toSuccessSearchResult() ?: SearchResult.NotFound

            if (result == null && hideUnmatched) {
                removeManga(manga)
            }
            if (result != null &&
                hideWithoutUpdates &&
                (result.second.latestChapter ?: 0.0) <= (manga.latestChapter ?: 0.0)
            ) {
                removeManga(manga)
            }

            updateMigrationProgress()
        }
    }

    private suspend fun searchSource(
        manga: Manga,
        source: Source,
        deepSearchMode: Boolean,
    ): Pair<Manga, ChapterInfo>? {
        return try {
            val searchResult = if (deepSearchMode) {
                smartSearchEngine.deepSearch(source, manga.title)
            } else {
                smartSearchEngine.regularSearch(source, manga.title)
            }

            if (searchResult == null || (searchResult.url == manga.url && source.id == manga.source)) return null

            val localManga = networkToLocalManga(searchResult)
            try {
                updateMangaFromRemote(localManga, fetchChapters = true).getOrThrow()
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
            localManga to getChapterInfo(localManga.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (e: LinkageError) {
            // Outdated/incompatible extensions throw LinkageError subtypes
            // (NoClassDefFoundError, NoSuchMethodError, etc.) rather than Exception.
            // Catching only Exception let one broken source crash the whole migration
            // screen instead of failing just that source's search.
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    private suspend fun updateMigrationProgress() {
        state.update { state ->
            state.copy(
                finishedCount = items.count { it.searchResult.value != SearchResult.Searching },
                migrationComplete = migrationComplete(),
            )
        }
        if (items.isEmpty()) {
            navigateBack()
        }
    }

    private fun migrationComplete() = items.all { it.searchResult.value != SearchResult.Searching } &&
        items.any { it.searchResult.value is SearchResult.Success }

    fun useMangaForMigration(current: Long, target: Long, onMissingChapters: () -> Unit) {
        val migratingManga = items.find { it.manga.id == current } ?: return
        migratingManga.searchResult.value = SearchResult.Searching
        viewModelScope.launchIO {
            val result = migratingManga.migrationScope.async {
                val manga = getManga.await(target) ?: return@async null
                try {
                    val source = sourceManager.get(manga.source)!!
                    updateMangaFromRemote(source = source, manga = manga, fetchChapters = true).getOrThrow().manga
                } catch (_: Exception) {
                    null
                }
            }
                .await()

            if (result == null) {
                migratingManga.searchResult.value = SearchResult.NotFound
                withUIContext { onMissingChapters() }
                return@launchIO
            }

            migratingManga.searchResult.value = result.toSuccessSearchResult()
            updateMigrationProgress()
        }
    }

    fun migrateMangas() {
        migrateMangas(replace = true)
    }

    fun copyMangas() {
        migrateMangas(replace = false)
    }

    private fun migrateMangas(replace: Boolean) {
        // Guards against a fast double-tap racing two calls in before either has enqueued its
        // WorkManager job: the dialog is otherwise only swapped to Dialog.Progress asynchronously
        // inside observeMigrationJob() below, leaving a window where the confirm dialog is still
        // showing and a second tap would fire another migrateMangas() call.
        if (state.value.dialog is Dialog.Progress) return

        val pairs = items.mapNotNull { manga ->
            (manga.searchResult.value as? SearchResult.Success)?.let { manga.manga.id to it.manga.id }
        }
        if (pairs.isEmpty()) return

        state.update { it.copy(dialog = Dialog.Progress(0f)) }

        // MigrationJob.start() does blocking file I/O (writes the id pairs to a cache file), so
        // it can't run directly on the caller's thread - onMigrate is invoked synchronously from
        // a Compose click.
        viewModelScope.launchIO {
            // start() itself reports whether it actually enqueued this batch (it's a silent no-op
            // under ExistingWorkPolicy.KEEP while another migration job is already running) -
            // without this check, observeMigrationJob() below would attach to and report
            // completion of that unrelated job instead of this batch ever actually migrating.
            val started = try {
                // activeIds must be the screen's full original selection, not just pairs (which
                // drops entries with no search match) - isRunningFor() in init() compares against
                // that full set when a recreated ViewModel tries to reattach to this job.
                MigrationJob.start(context, pairs, replace, activeIds = mangaIds)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to start migration job" }
                state.update { it.copy(dialog = null) }
                migrationFailedChannel.send(Unit)
                navigateBack()
                return@launchIO
            }
            if (!started) {
                state.update { it.copy(dialog = null) }
                migrationFailedChannel.send(Unit)
                navigateBack()
                return@launchIO
            }
            observeMigrationJob(estimatedTotal = pairs.size)
        }
    }

    // Also used to reattach from init() when the app was reopened while a migration started in
    // a previous process was still running - the WorkManager job survives process death, but
    // nothing was resubscribing to it, so the screen showed idle state instead of progress.
    private fun observeMigrationJob(estimatedTotal: Int) {
        state.update { it.copy(dialog = Dialog.Progress(0f)) }

        // Backed by a durable WorkManager job (with its own notification) rather than this
        // coroutine, so an accidental app kill mid-migration no longer loses whatever hadn't
        // been swapped over yet. This just mirrors that job's progress back into the dialog.
        migrateJob = context.workManager.getWorkInfosForUniqueWorkFlow(MigrationJob.TAG)
            .mapNotNull { it.firstOrNull() }
            .onEach { workInfo ->
                when (workInfo.state) {
                    WorkInfo.State.RUNNING -> {
                        val current = workInfo.progress.getInt(MigrationJob.KEY_PROGRESS_CURRENT, 0)
                        val total = workInfo.progress.getInt(MigrationJob.KEY_PROGRESS_TOTAL, estimatedTotal)
                        val fraction = if (total > 0) current.toFloat() / total else 0f
                        state.update { it.copy(dialog = Dialog.Progress(fraction.coerceIn(0f, 1f))) }
                    }
                    WorkInfo.State.FAILED -> {
                        state.update { it.copy(dialog = null) }
                        migrateJob = null
                        migrationFailedChannel.send(Unit)
                        navigateBack()
                    }
                    WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED -> {
                        state.update { it.copy(dialog = null) }
                        migrateJob = null
                        navigateBack()
                    }
                    else -> {}
                }
            }
            .launchIn(viewModelScope)
    }

    fun cancelMigrate() {
        // migrateJob is only non-null when this screen actually started or reattached to the
        // running MigrationJob (see migrateMangas()/observeMigrationJob()). MigrationJob is a
        // single app-wide unique work item, so stopping it unconditionally here - e.g. from a
        // plain back-press exit on a screen that only ever ran the search phase for its own,
        // different manga set - would cancel an unrelated migration still running for another
        // screen instead of a no-op.
        if (migrateJob != null) {
            MigrationJob.stop(context)
            migrateJob?.cancel()
            migrateJob = null
        }
        state.update { it.copy(dialog = null) }
    }

    private suspend fun navigateBack() {
        navigateBackChannel.send(Unit)
    }

    fun migrateNow(mangaId: Long, replace: Boolean) {
        viewModelScope.launchIO {
            val manga = items.find { it.manga.id == mangaId } ?: return@launchIO
            val target = (manga.searchResult.value as? SearchResult.Success)?.manga ?: return@launchIO
            migrateManga(current = manga.manga, target = target, replace = replace)

            removeManga(mangaId)
        }
    }

    fun removeManga(mangaId: Long) {
        viewModelScope.launchIO {
            val item = items.find { it.manga.id == mangaId } ?: return@launchIO
            removeManga(item)
            item.migrationScope.cancel()
            updateMigrationProgress()
        }
    }

    private fun removeManga(item: MigratingManga) {
        state.update { it.copy(items = items.toMutableList().apply { remove(item) }) }
    }

    override fun onCleared() {
        items.forEach {
            it.migrationScope.cancel()
        }
    }

    fun showMigrateDialog(copy: Boolean) {
        state.update { state ->
            state.copy(
                dialog = Dialog.Migrate(
                    copy = copy,
                    totalCount = items.size,
                    skippedCount = items.count { it.searchResult.value == SearchResult.NotFound },
                ),
            )
        }
    }

    fun showExitDialog() {
        state.update {
            it.copy(dialog = Dialog.Exit)
        }
    }

    fun dismissDialog() {
        state.update { it.copy(dialog = null) }
    }

    data class ChapterInfo(
        val latestChapter: Double?,
        val chapterCount: Int,
    )

    sealed interface Dialog {
        data class Migrate(val copy: Boolean, val totalCount: Int, val skippedCount: Int) : Dialog
        data class Progress(@FloatRange(0.0, 1.0) val progress: Float) : Dialog
        data object Exit : Dialog
    }

    data class State(
        val items: List<MigratingManga> = listOf(),
        val finishedCount: Int = 0,
        val migrationComplete: Boolean = false,
        val dialog: Dialog? = null,
    ) {
        val mangaIds: List<Long> = items.map { it.manga.id }
    }
}
