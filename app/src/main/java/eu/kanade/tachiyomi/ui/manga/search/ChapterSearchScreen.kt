package eu.kanade.tachiyomi.ui.manga.search

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.manga.ChapterSearchScreenContent
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.download.ChapterContentReader
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import tachiyomi.source.local.isLocalNovel
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.regex.PatternSyntaxException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Searches the text of every downloaded chapter (or every chapter of an imported entry) of one entry.
 */
class ChapterSearchScreen(
    private val mangaId: Long,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current

        val viewModel = assistedMetroViewModel<Model, Model.Factory> { create(mangaId) }
        val state by viewModel.state.collectAsStateWithLifecycle()

        ChapterSearchScreenContent(
            state = state,
            navigateUp = navigator::pop,
            onQueryChange = viewModel::updateQuery,
            onSearch = { viewModel.search() },
            onOptionsChange = viewModel::updateOptions,
            onRangeChange = viewModel::updateRange,
            onResultClick = { chapter, progress ->
                context.startActivity(ReaderActivity.newIntent(context, chapter.mangaId, chapter.id, progress))
            },
        )
    }

    @AssistedInject
    class Model(
        @Assisted private val mangaId: Long,
        private val getManga: GetManga,
        private val getChaptersByMangaId: GetChaptersByMangaId,
        private val sourceManager: SourceManager,
        private val downloadManager: DownloadManager,
        context: Context,
        downloadProvider: DownloadProvider,
    ) : ViewModel() {

        @AssistedFactory
        @ManualViewModelAssistedFactoryKey
        @ContributesIntoMap(AppScope::class)
        interface Factory : ManualViewModelAssistedFactory {
            fun create(mangaId: Long): Model
        }

        private val contentReader: ChapterContentReader = ChapterContentReader(context, downloadProvider)

        val state: StateFlow<State>
            field = MutableStateFlow<State>(State())

        private var searchJob: Job? = null
        private var rangeJob: Job? = null
        private val searchGeneration = AtomicLong()
        private var source: Source? = null

        init {
            viewModelScope.launch(Dispatchers.IO) {
                val manga = getManga.await(mangaId) ?: return@launch
                val source = sourceManager.getOrStub(manga.source).also { source = it }
                val readsLocally = source.isLocal() || manga.isLocalNovel()
                if (!readsLocally) downloadManager.awaitDownloadCacheReady()
                val chapters = getChaptersByMangaId.await(mangaId, applyScanlatorFilter = true)
                    .sortedWith(getChapterSort(manga, sortDescending = false))
                    .filter { chapter ->
                        readsLocally || downloadManager.isChapterDownloaded(
                            chapter.name,
                            chapter.scanlator,
                            chapter.url,
                            manga.title,
                            manga.source,
                        )
                    }
                // On the thread searches are submitted from, so one can't slip between the check and the replay.
                withContext(Dispatchers.Main) {
                    state.update { it.copy(manga = manga, chapters = chapters) }
                    val pending = state.value.submittedQuery
                    if (state.value.pendingSearch && pending != null) search(pending)
                }
            }
        }

        fun updateQuery(query: String) {
            state.update { it.copy(query = query, regexError = null) }
        }

        // Toggling an option is a new search for the text on screen, once anything was searched.
        fun updateOptions(options: ChapterSearchOptions) {
            state.update { it.copy(options = options, regexError = null) }
            if (state.value.submittedQuery != null) search()
        }

        fun updateRange(from: String, to: String) {
            state.update { it.copy(rangeFrom = from, rangeTo = to) }
            rangeJob?.cancel()
            val submitted = state.value.submittedQuery ?: return
            rangeJob = viewModelScope.launch {
                delay(RANGE_SEARCH_DELAY)
                search(submitted)
            }
        }

        fun search(query: String = state.value.query) {
            rangeJob?.cancel()
            searchJob?.cancel()
            val generation = searchGeneration.incrementAndGet()
            val current = state.value
            if (query.isEmpty()) {
                state.update { it.copy(submittedQuery = null, isSearching = false, pendingSearch = false) }
                return
            }
            // Recorded before validation, so fixing a bad range or pattern searches this query.
            state.update { it.copy(submittedQuery = query) }

            val regex = try {
                ChapterTextSearch.buildRegex(query, current.options)
            } catch (e: PatternSyntaxException) {
                state.update { it.copy(regexError = e.description, isSearching = false, pendingSearch = false) }
                return
            }
            state.update { it.copy(regexError = null) }

            val manga = current.manga
            val allChapters = current.chapters
            val source = source
            if (manga == null || allChapters == null || source == null) {
                // Entry still loading; run once it is ready
                state.update { it.copy(pendingSearch = true) }
                return
            }

            val from = parseRangeBound(current.rangeFrom)
            val to = parseRangeBound(current.rangeTo)
            if (from == null || to == null) {
                state.update {
                    it.copy(
                        isSearching = false,
                        pendingSearch = false,
                        results = emptyList(),
                        searchedCount = 0,
                        searchTotal = 0,
                        failedCount = 0,
                    )
                }
                return
            }
            val chapters = if (from.isNaN() && to.isNaN()) {
                allChapters
            } else {
                allChapters.filter { chapter ->
                    (from.isNaN() || chapter.chapterNumber >= from) && (to.isNaN() || chapter.chapterNumber <= to)
                }
            }

            state.update {
                it.copy(
                    pendingSearch = false,
                    isSearching = true,
                    searchTotal = chapters.size,
                    searchedCount = 0,
                    failedCount = 0,
                    results = emptyList(),
                )
            }

            val isLiteral = !current.options.isRegex && !current.options.wholeWord
            val ignoreCase = !current.options.caseSensitive
            searchJob = viewModelScope.launch(Dispatchers.IO) {
                val context = currentCoroutineContext()
                val found = ConcurrentSkipListMap<Int, ChapterSearchResult>()
                val searched = AtomicInteger()
                val failed = AtomicInteger()
                val lastPublish = AtomicLong()

                fun publish(finished: Boolean) {
                    lastPublish.set(System.currentTimeMillis())
                    state.update { state ->
                        if (searchGeneration.get() != generation) return@update state
                        state.copy(
                            searchedCount = searched.get(),
                            failedCount = failed.get(),
                            results = found.values.toList(),
                            isSearching = !finished,
                        )
                    }
                }

                val permits = Semaphore(SEARCH_PARALLELISM)
                val readsLocally = source.isLocal() || manga.isLocalNovel()
                // Closed only once every chapter's read has returned, cancelled or not.
                contentReader.openChapterTextReader(manga, source, readsLocally).use { reader ->
                    coroutineScope {
                        chapters.mapIndexed { index, chapter ->
                            async {
                                permits.withPermit {
                                    context.ensureActive()
                                    val matches = try {
                                        reader.read(chapter)?.let { content ->
                                            val text = ChapterTextSearch.toPlainText(content)
                                            if (isLiteral) {
                                                ChapterTextSearch.findLiteralMatches(
                                                    text,
                                                    query,
                                                    ignoreCase,
                                                    isActive = { context.isActive },
                                                )
                                            } else {
                                                ChapterTextSearch.findMatches(
                                                    text = text,
                                                    regex = regex,
                                                    isActive = { context.isActive },
                                                )
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        logcat(LogPriority.ERROR, e) { "Chapter search failed to read ${chapter.name}" }
                                        null
                                    }
                                    if (matches == null) failed.incrementAndGet()
                                    if (matches != null && matches.count > 0) {
                                        found[index] = ChapterSearchResult(chapter, matches.count, matches.snippets)
                                    }
                                    val done = searched.incrementAndGet()
                                    val changed = matches == null || matches.count > 0
                                    val due = System.currentTimeMillis() - lastPublish.get() >= PUBLISH_INTERVAL_MS
                                    if ((changed && due) || done % PROGRESS_STEP == 0) publish(finished = false)
                                }
                            }
                        }.awaitAll()
                    }
                }
                publish(finished = true)
            }
        }

        companion object {
            private val SEARCH_PARALLELISM = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            private const val PROGRESS_STEP = 16
            private const val PUBLISH_INTERVAL_MS = 150L
            private const val RANGE_SEARCH_DELAY = 600L

            /** NaN for a blank bound, null for one that isn't a number. */
            fun parseRangeBound(text: String): Double? {
                val trimmed = text.trim()
                if (trimmed.isEmpty()) return Double.NaN
                return trimmed.replace(',', '.').toDoubleOrNull()
            }
        }
    }

    @Immutable
    data class State(
        val manga: Manga? = null,
        /** Chapters whose text can be searched, in reading order; null while loading. */
        val chapters: List<Chapter>? = null,
        val query: String = "",
        val rangeFrom: String = "",
        val rangeTo: String = "",
        val options: ChapterSearchOptions = ChapterSearchOptions(),
        val submittedQuery: String? = null,
        val pendingSearch: Boolean = false,
        val regexError: String? = null,
        val isSearching: Boolean = false,
        val searchTotal: Int = 0,
        val searchedCount: Int = 0,
        val failedCount: Int = 0,
        val results: List<ChapterSearchResult> = emptyList(),
    ) {
        val totalMatches: Int get() = results.sumOf { it.matchCount }
    }
}

@Immutable
data class ChapterSearchResult(
    val chapter: Chapter,
    val matchCount: Int,
    val snippets: List<ChapterSearchSnippet>,
)
