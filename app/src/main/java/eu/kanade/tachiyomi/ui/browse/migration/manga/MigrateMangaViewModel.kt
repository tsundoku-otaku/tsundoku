package eu.kanade.tachiyomi.ui.browse.migration.manga

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.filterEnabledLanguages
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.nameWithTypeTag
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.common.utils.mutate
import mihon.domain.migration.QuickMigrateJob
import mihon.domain.migration.quickMigrateTargets
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MigrateMangaViewModel(
    @Assisted private val sourceId: Long,
    private val context: Context,
    private val sourceManager: SourceManager,
    private val getFavorites: GetFavorites,
    private val sourcePreferences: SourcePreferences,
) : ViewModel() {

    val state: StateFlow<MigrateMangaViewModel.State>
        field = MutableStateFlow<MigrateMangaViewModel.State>(State())

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(sourceId: Long): MigrateMangaViewModel
    }

    private val _events: Channel<MigrationMangaEvent> = Channel()
    val events: Flow<MigrationMangaEvent> = _events.receiveAsFlow()

    private var quickMigrateJob: Job? = null

    // Snapshot of the catalogue sources, loaded before the screen leaves its loading state so the
    // quick migrate source picker can read it synchronously.
    private var catalogueSources: List<CatalogueSource> = emptyList()

    val isSourceNovel: Boolean
        get() = state.value.source?.isNovelSource() == true

    fun getAvailableSources(filterNovel: Boolean): List<CatalogueSource> {
        return catalogueSources
            .filterEnabledLanguages(sourcePreferences)
            .filter { it.id != sourceId && it.isNovelSource() == filterNovel }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.nameWithTypeTag() })
    }

    init {
        viewModelScope.launch {
            catalogueSources = sourceManager.getAll().filterIsInstance<CatalogueSource>()
            val source = sourceManager.getOrStub(sourceId)
            state.update { state ->
                state.copy(source = source)
            }

            getFavorites.subscribe(sourceId)
                .catch {
                    logcat(LogPriority.ERROR, it)
                    _events.send(MigrationMangaEvent.FailedFetchingFavorites)
                    state.update { state ->
                        state.copy(titleList = listOf())
                    }
                }
                .map { manga ->
                    manga
                        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
                }
                .collectLatest { list ->
                    state.update { it.copy(titleList = list.toList()) }
                }
        }

        // isRunningFor() does a blocking WorkManager query; keep it off the main dispatcher.
        // Scoped to this screen's sourceId - a bare isRunning() would also reattach to a quick
        // migrate started from a different, unrelated source screen.
        viewModelScope.launch(Dispatchers.IO) {
            if (QuickMigrateJob.isRunningFor(context, sourceId)) {
                observeQuickMigrateJob(estimatedTotal = 0)
            }
        }
    }

    fun toggleSelection(item: Manga) {
        state.update { state ->
            val selection = state.selection.mutate { list ->
                if (!list.remove(item.id)) list.add(item.id)
            }
            state.copy(selection = selection)
        }
    }

    fun selectAll() {
        state.update { state ->
            state.copy(selection = state.titles.map { it.id }.toSet())
        }
    }

    fun clearSelection() {
        state.update { it.copy(selection = emptySet()) }
    }

    fun showQuickMigrateDialog() {
        state.update { it.copy(dialog = Dialog.QuickMigrateSourcePicker) }
    }

    fun dismissDialog() {
        state.update { it.copy(dialog = null) }
    }

    fun checkQuickMigrate(targetSourceId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val selectedManga = state.value.titles.filter { it.id in state.value.selection }
                val targetSource = sourceManager.getOrStub(targetSourceId)
                val targetFavoriteUrls = getFavorites.subscribe(targetSourceId).first()
                    .mapTo(mutableSetOf()) { it.url }
                val skipCount = selectedManga.size -
                    quickMigrateTargets(selectedManga, targetFavoriteUrls, targetSource).size
                state.update {
                    it.copy(
                        dialog = Dialog.QuickMigrateConfirm(
                            targetSourceId = targetSourceId,
                            sourceName = sourceManager.getOrStub(sourceId).nameWithTypeTag(),
                            targetSourceName = targetSource.nameWithTypeTag(),
                            totalCount = selectedManga.size,
                            skipCount = skipCount,
                        ),
                    )
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Quick migrate check failed" }
                _events.send(MigrationMangaEvent.FailedFetchingFavorites)
            }
        }
    }

    // Backed by a durable WorkManager job (with its own notification) rather than this ViewModel's
    // coroutine, so an accidental app kill mid-run - e.g. after the phone was dropped - no longer
    // loses whatever hadn't reached the DB-flip step yet. The confirm dialog also used to just sit
    // there frozen for however long a large batch took; this drives a real progress dialog instead.
    //
    // QuickMigrateJob.start() enqueues with ExistingWorkPolicy.KEEP, so it's a silent no-op while a
    // previous quick migrate is still running. Without the isRunning guard below, this selection
    // would still attach to and report completion of that unrelated, already-running job instead of
    // ever actually migrating.
    fun executeQuickMigrate(targetSourceId: Long, categoryName: String?, removeSkipped: Boolean) {
        // Guards against a fast double-tap racing two calls in before either has enqueued its
        // WorkManager job: QuickMigrateJob.isRunning() below queries WorkManager state, which
        // isn't guaranteed visible immediately after enqueueUniqueWork() returns, so the second
        // call's own isRunning() check could still see "not running" and attach an observer using
        // its own (wrong) mangaIds/estimatedTotal to the first call's job.
        if (state.value.dialog is Dialog.QuickMigrateProgress) return

        val mangaIds = state.value.titles.filter { it.id in state.value.selection }.map { it.id }
        if (mangaIds.isEmpty()) {
            state.update { it.copy(dialog = null, selection = emptySet()) }
            return
        }

        state.update { it.copy(dialog = Dialog.QuickMigrateProgress(0f)) }
        viewModelScope.launch(Dispatchers.IO) {
            if (QuickMigrateJob.isRunning(context)) {
                state.update { it.copy(dialog = null) }
                _events.send(MigrationMangaEvent.QuickMigrateAlreadyRunning)
                return@launch
            }
            val started = try {
                QuickMigrateJob.start(context, sourceId, targetSourceId, mangaIds, categoryName, removeSkipped)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to start quick migrate" }
                state.update { it.copy(dialog = null) }
                _events.send(MigrationMangaEvent.FailedFetchingFavorites)
                return@launch
            }
            if (!started) {
                state.update { it.copy(dialog = null) }
                _events.send(MigrationMangaEvent.QuickMigrateAlreadyRunning)
                return@launch
            }
            observeQuickMigrateJob(estimatedTotal = mangaIds.size)
        }
    }

    // Also used to reattach from init() when the app was reopened while a quick migrate started
    // in a previous process was still running - the WorkManager job survives process death, but
    // nothing was resubscribing to it, so the screen showed idle state instead of progress.
    private fun observeQuickMigrateJob(estimatedTotal: Int) {
        state.update { it.copy(dialog = Dialog.QuickMigrateProgress(0f)) }
        quickMigrateJob = context.workManager.getWorkInfosForUniqueWorkFlow(QuickMigrateJob.TAG)
            .mapNotNull { it.firstOrNull() }
            .onEach { workInfo ->
                when (workInfo.state) {
                    WorkInfo.State.RUNNING -> {
                        val current = workInfo.progress.getInt(QuickMigrateJob.KEY_PROGRESS_CURRENT, 0)
                        val total = workInfo.progress.getInt(QuickMigrateJob.KEY_PROGRESS_TOTAL, estimatedTotal)
                        val fraction = if (total > 0) current.toFloat() / total else 0f
                        state.update {
                            it.copy(dialog = Dialog.QuickMigrateProgress(fraction.coerceIn(0f, 1f)))
                        }
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val migrated = workInfo.outputData.getInt(QuickMigrateJob.KEY_RESULT_MIGRATED, 0)
                        val removed = workInfo.outputData.getInt(QuickMigrateJob.KEY_RESULT_REMOVED, 0)
                        state.update { it.copy(dialog = null, selection = emptySet()) }
                        quickMigrateJob = null
                        _events.send(MigrationMangaEvent.QuickMigrateComplete(migrated, removed))
                    }
                    WorkInfo.State.FAILED -> {
                        state.update { it.copy(dialog = null) }
                        quickMigrateJob = null
                        _events.send(MigrationMangaEvent.FailedFetchingFavorites)
                    }
                    WorkInfo.State.CANCELLED -> {
                        state.update { it.copy(dialog = null) }
                        quickMigrateJob = null
                    }
                    else -> {}
                }
            }
            .catch {
                logcat(LogPriority.ERROR, it) { "Quick migrate progress tracking failed" }
                state.update { it.copy(dialog = null) }
                quickMigrateJob = null
                _events.send(MigrationMangaEvent.FailedFetchingFavorites)
            }
            .launchIn(viewModelScope)
    }

    fun cancelQuickMigrate() {
        QuickMigrateJob.stop(context)
        quickMigrateJob?.cancel()
        quickMigrateJob = null
        state.update { it.copy(dialog = null) }
    }

    @Immutable
    data class State(
        val source: Source? = null,
        val selection: Set<Long> = emptySet(),
        val dialog: Dialog? = null,
        private val titleList: List<Manga>? = null,
    ) {

        val titles: List<Manga>
            get() = titleList ?: listOf()

        val isLoading: Boolean
            get() = source == null || titleList == null

        val isEmpty: Boolean
            get() = titles.isEmpty()

        val selectionMode = selection.isNotEmpty()
    }

    sealed interface Dialog {
        data object QuickMigrateSourcePicker : Dialog
        data class QuickMigrateConfirm(
            val targetSourceId: Long,
            val sourceName: String,
            val targetSourceName: String,
            val totalCount: Int,
            val skipCount: Int,
        ) : Dialog
        data class QuickMigrateProgress(@androidx.annotation.FloatRange(0.0, 1.0) val progress: Float) : Dialog
    }
}

sealed interface MigrationMangaEvent {
    data object FailedFetchingFavorites : MigrationMangaEvent
    data object QuickMigrateAlreadyRunning : MigrationMangaEvent
    data class QuickMigrateComplete(val count: Int, val removedCount: Int = 0) : MigrationMangaEvent
}
