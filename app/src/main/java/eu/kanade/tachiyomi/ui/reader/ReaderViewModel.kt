@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.net.Uri
import androidx.annotation.IntRange
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.interactor.SetMangaViewerFlags
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.reader.appbars.BottomBarItemState
import eu.kanade.presentation.reader.appbars.deserializeBottomBarItems
import eu.kanade.presentation.reader.appbars.serialize
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.comments.ChapterCommentsPager
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.data.track.source.SourceTrackerDispatcher
import eu.kanade.tachiyomi.data.translation.TranslationService
import eu.kanade.tachiyomi.jsplugin.JsPluginManager
import eu.kanade.tachiyomi.jsplugin.source.JsSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.InteractiveRateLimitBypass
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.rateLimitHost
import eu.kanade.tachiyomi.ui.reader.comments.ReaderComments
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.quote.Quote
import eu.kanade.tachiyomi.ui.reader.quote.QuoteManager
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.text.NovelReaderViewer
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.NovelChapterLinks
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewHosts
import eu.kanade.tachiyomi.util.chapter.ChapterImageEmbedder
import eu.kanade.tachiyomi.util.chapter.filterDownloaded
import eu.kanade.tachiyomi.util.chapter.removeDuplicates
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.lang.byteSize
import eu.kanade.tachiyomi.util.source.getChapterUrlOrNull
import eu.kanade.tachiyomi.util.source.getMangaUrlOrNull
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.archive.archiveReader
import mihon.core.metro.AppCoroutineScope
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.download.service.NovelDownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.model.TranslationLocator
import tachiyomi.domain.translation.service.TranslationPreferences
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.isLocal
import tachiyomi.source.local.isLocalNovel
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Presenter used by the activity to perform background operations.
 */
@AssistedInject
class ReaderViewModel(
    @Assisted private val savedState: SavedStateHandle,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val context: Context,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val imageSaver: ImageSaver,
    val readerPreferences: ReaderPreferences,
    private val basePreferences: BasePreferences,
    private val downloadPreferences: DownloadPreferences,
    private val trackPreferences: TrackPreferences,
    private val trackChapter: TrackChapter,
    private val getManga: GetManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getNextChapters: GetNextChapters,
    private val upsertHistory: UpsertHistory,
    private val updateChapter: UpdateChapter,
    private val setMangaViewerFlags: SetMangaViewerFlags,
    private val getIncognitoState: GetIncognitoState,
    private val libraryPreferences: LibraryPreferences,
    private val coverManager: LocalCoverManager,
    private val updateManga: UpdateManga,
    private val coverCache: CoverCache,
    private val chapterCache: ChapterCache,
    private val downloadCache: DownloadCache,
    private val sourceTrackerDispatcher: SourceTrackerDispatcher,
    private val translationPreferences: TranslationPreferences,
    private val translationService: TranslationService,
    private val getLibraryManga: GetLibraryManga,
    private val novelDownloadPreferences: NovelDownloadPreferences,
    private val chapterImageEmbedder: ChapterImageEmbedder,
    private val jsPluginManager: JsPluginManager,
    private val networkHelper: NetworkHelper,
) : ViewModel() {
    private val quoteManager: QuoteManager by lazy {
        QuoteManager(context)
    }

    @AssistedFactory
    @ViewModelAssistedFactoryKey(ReaderViewModel::class)
    @ContributesIntoMap(AppScope::class)
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ReaderViewModel {
            return create(extras.createSavedStateHandle())
        }

        fun create(@Assisted savedState: SavedStateHandle): ReaderViewModel
    }

    private val mutableState = MutableStateFlow(
        State(
            isTranslating = translationPreferences.translationEnabled().get() &&
                translationPreferences.smartAutoTranslate().get(),
        ),
    )
    val state = mutableState.asStateFlow()

    /**
     * Ids of the manga and chapter the reader was launched with, taken from the activity intent.
     */
    val mangaId = savedState.get<Long>("manga") ?: -1L
    private val initialChapterId = savedState.get<Long>("chapter") ?: -1L

    val hasValidArgs = mangaId != -1L && initialChapterId != -1L

    private var pendingJumpProgress = savedState.get<Int>("search_progress")?.takeIf { it in 1..100 }

    // A chapter opened at a search match is only marked read once its end is reached. Kept apart from the
    // one-shot jump position so it survives process death after the jump was taken.
    private var jumpedChapterId: Long? = savedState.get<Long>("jumped_chapter_id")
        set(value) {
            field = value
            savedState["jumped_chapter_id"] = value
        }

    fun isSearchJumpChapter(chapterId: Long?): Boolean = chapterId != null && chapterId == jumpedChapterId

    // The match position and the progress saved before the jump. Looking at the match, or reading
    // around it below the saved progress, must not overwrite the saved progress.
    private var jumpTargetProgress: Int? = null
    private var jumpBaselineProgress: Int? = null

    // The jumped chapter and its progress from before the jump, put back if the jump ends unsaved.
    private var jumpedChapter: ReaderChapter? = null
    private var progressBeforeJump = 0

    // Set once the landing at the match was reported; the end of the chapter after that is reading.
    private var jumpLanded = false

    // Saves run on IO while the jump starts and ends on the main thread.
    private val jumpLock = Any()

    // Bumped when a jump starts or ends, so a save reported during a jump that ended before the save
    // ran keeps the decision made when it was reported.
    private var jumpGeneration = 0

    // Leaving the jumped chapter ends the jump; coming back later reads it normally.
    private fun endSearchJumpUnless(chapter: ReaderChapter): Unit = synchronized(jumpLock) {
        if (chapter.chapter.id == jumpedChapterId) return
        // Nothing was saved since the jump, so the reused chapter gets its saved progress back.
        if (jumpTargetProgress != null) jumpedChapter?.update { it.copy(lastPageRead = progressBeforeJump) }
        jumpedChapterId = null
        jumpTargetProgress = null
        jumpBaselineProgress = null
        jumpedChapter = null
        jumpLanded = false
        jumpGeneration++
    }

    // True while a save would only record where the search jump landed. [commit] false only asks.
    private fun holdsJumpProgress(chapterId: Long?, progress: Int, commit: Boolean = true): Boolean =
        synchronized(jumpLock) {
            if (chapterId == null || chapterId != jumpedChapterId) return false
            val target = jumpTargetProgress ?: return false
            if (kotlin.math.abs(progress - target) <= JUMP_HOLD_SLACK_PERCENT && !(progress >= 100 && jumpLanded)) {
                if (commit) jumpLanded = true
                return true
            }
            val baseline = jumpBaselineProgress
            if (baseline != null && progress <= baseline) return true
            if (commit) {
                jumpTargetProgress = null
                jumpBaselineProgress = null
            }
            return false
        }

    /** Returned once so later restores, including after process death, use the saved progress. */
    fun takeJumpProgress(chapter: ReaderChapter): Int? {
        val chapterId = chapter.chapter.id
        if (chapterId != initialChapterId) return null
        val progress = pendingJumpProgress ?: return null
        pendingJumpProgress = null
        savedState.remove<Int>("search_progress")
        synchronized(jumpLock) {
            jumpedChapterId = chapterId
            jumpTargetProgress = progress
            jumpBaselineProgress = chapter.chapter.lastPageRead.takeIf { !chapter.chapter.read }
            jumpedChapter = chapter
            progressBeforeJump = chapter.chapter.lastPageRead
            jumpLanded = false
            jumpGeneration++
        }
        // The backward-jump guard then measures from the match instead of the old position.
        chapter.update { it.copy(lastPageRead = progress) }
        return progress
    }

    private val eventChannel = Channel<Event>()
    val eventFlow = eventChannel.receiveAsFlow()

    /**
     * The manga loaded in the reader. It can be null when instantiated for a short time.
     */
    val manga: Manga?
        get() = state.value.manga

    /**
     * The source of the manga loaded in the reader. Null until it has been resolved.
     */
    val source: Source?
        get() = state.value.source

    /**
     * The chapter id of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterId = savedState.get<Long>("chapter_id") ?: -1L
        set(value) {
            savedState["chapter_id"] = value
            field = value
        }

    /**
     * The visible page index of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterPageIndex = savedState.get<Int>("page_index") ?: -1
        set(value) {
            savedState["page_index"] = value
            field = value
        }

    /**
     * The chapter loader for the loaded manga. It'll be null until [manga] is set.
     */
    private var loader: ChapterLoader? = null

    /**
     * Novel scroll progress (0-100%) via SavedState. Persists synchronously before process death,
     */
    private var novelScrollProgress = savedState.get<Int>("novel_scroll_progress") ?: -1
        set(value) {
            savedState["novel_scroll_progress"] = value
            field = value
        }

    /**
     * The time the chapter was started reading
     */
    private var chapterReadStartTime: Instant? = null

    // Serializes the progress writes, which outlive the reader, so they are applied in order
    private val progressWrites = Mutex()

    // Set on Main, flushed from the chapter load too
    @Volatile
    private var pendingProgressChapter: ReaderChapter? = null
    private var pendingProgressSave: Job? = null

    private var chapterToDownload: Download? = null

    private var unfilteredChapterList: List<Chapter>? = null

    private suspend fun getUnfilteredChapterList(): List<Chapter> {
        return unfilteredChapterList
            ?: getChaptersByMangaId.await(manga!!.id, applyScanlatorFilter = false)
                .also { unfilteredChapterList = it }
    }

    /**
     * Chapter list for the active manga. Loaded by [init].
     */
    private lateinit var chapterList: List<ReaderChapter>

    private suspend fun loadChapterList(): List<ReaderChapter> {
        val manga = manga!!
        val chapters = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true)
            .let { filtered ->
                if (filtered.any { it.id == chapterId }) {
                    filtered
                } else {
                    filtered + getUnfilteredChapterList().filter { it.id == chapterId }
                }
            }

        val selectedChapter = chapters.find { it.id == chapterId }
            ?: error("Requested chapter of id $chapterId not found in chapter list")

        val chaptersForReader = when {
            (readerPreferences.skipRead.get() || readerPreferences.skipFiltered.get()) -> {
                val filteredChapters = chapters.filterNot {
                    when {
                        readerPreferences.skipRead.get() && it.read -> true
                        readerPreferences.skipFiltered.get() -> {
                            (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_READ && !it.read) ||
                                (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_UNREAD && it.read) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_DOWNLOADED &&
                                        !downloadManager.isChapterDownloaded(
                                            it.name,
                                            it.scanlator,
                                            it.url,
                                            manga.title,
                                            manga.source,
                                        )
                                    ) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_NOT_DOWNLOADED &&
                                        downloadManager.isChapterDownloaded(
                                            it.name,
                                            it.scanlator,
                                            it.url,
                                            manga.title,
                                            manga.source,
                                        )
                                    ) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_BOOKMARKED && !it.bookmark) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_NOT_BOOKMARKED && it.bookmark)
                        }
                        else -> false
                    }
                }

                if (filteredChapters.any { it.id == chapterId }) {
                    filteredChapters
                } else {
                    filteredChapters + listOf(selectedChapter)
                }
            }
            else -> chapters
        }

        val sortedChapters = chaptersForReader.sortedWith(getChapterSort(manga, sortDescending = false))

        return sortedChapters
            .run {
                if (readerPreferences.skipDupe.get()) {
                    removeDuplicates(selectedChapter)
                } else {
                    this
                }
            }
            .run {
                if (basePreferences.downloadedOnly.get()) {
                    filterDownloaded(manga, downloadCache)
                } else {
                    this
                }
            }
            .map(::ReaderChapter)
    }

    private val pendingTranslationAheadChapterIds = mutableSetOf<Long>()

    private var incognitoMode: Boolean = false
    private val downloadAheadAmount = downloadPreferences.autoDownloadWhileReading.get()

    /** Serializes novel progress saves to prevent concurrent saves racing each other. */
    private val novelProgressMutex = Mutex()

    /**
     * Serializes history writes so the read+clear of [chapterReadStartTime] is atomic. A pause flush
     * and a chapter-change flush can fire concurrently; without this both read the same start time
     * before either clears it, double-counting the session's read duration.
     */
    private val historyMutex = Mutex()

    init {
        // To save state
        state.map { it.viewerChapters?.currChapter }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { currentChapter ->
                if (chapterPageIndex >= 0) {
                    // Restore from SavedState
                    currentChapter.requestedPage = chapterPageIndex
                } else if (!currentChapter.chapter.read) {
                    currentChapter.requestedPage = currentChapter.chapter.lastPageRead
                } else {
                    // Chapter already read: restore last position if preference is enabled
                    val isNovel = manga?.isNovel == true
                    val restorePosition = if (isNovel) {
                        libraryPreferences.novelReadProgress100.get()
                    } else {
                        libraryPreferences.mangaReadProgress100.get()
                    }
                    if (restorePosition) {
                        currentChapter.requestedPage = currentChapter.chapter.lastPageRead
                    }
                }

                chapterId = currentChapter.chapter.id

                // For novels: override with SavedState progress if available (survives process death
                // even when the mutex-serialized DB write hasn't completed yet)
                if (novelScrollProgress > 0) {
                    currentChapter.requestedPage = novelScrollProgress
                    novelScrollProgress = -1
                }
            }
            .launchIn(viewModelScope)

        downloadManager.statusFlow()
            .filter { it.status == Download.State.DOWNLOADED }
            .onEach { download ->
                if (pendingTranslationAheadChapterIds.remove(download.chapterId)) {
                    enqueueDownloadedChapterForTranslation(download.chapterId)
                }
            }
            .launchIn(viewModelScope)

        if (hasValidArgs) {
            viewModelScope.launch { init() }
        }
    }

    override fun onCleared() {
        val currentChapters = state.value.viewerChapters
        if (currentChapters != null) {
            currentChapters.unref()
            chapterToDownload?.let {
                // viewModelScope is already cancelled here
                appScope.launch { downloadManager.addDownloadsToStartOfQueue(listOf(it)) }
            }
        }
    }

    /**
     * Called when the user pressed the back button and is going to leave the reader. Used to
     * trigger deletion of the downloaded chapters.
     */
    fun onActivityFinish() {
        deletePendingChapters()
    }

    /**
     * Initializes this presenter with the [mangaId] and [initialChapterId] the reader was launched
     * with. This method will fetch the manga from the database and initialize the initial chapter.
     * Failures are reported through [State.initError].
     */
    private suspend fun init() {
        withContext(Dispatchers.IO) {
            try {
                val manga = getManga.await(mangaId) ?: error("Requested manga of id $mangaId not found")
                val source = sourceManager.getOrStub(manga.source)
                incognitoMode = getIncognitoState.await(manga.source)
                mutableState.update { it.copy(manga = manga, source = source) }
                if (chapterId == -1L) chapterId = initialChapterId

                loader = ChapterLoader(
                    context = context,
                    downloadManager = downloadManager,
                    downloadProvider = downloadProvider,
                    chapterCache = chapterCache,
                    appScope = appScope,
                    canLoadAhead = ::canLoadAhead,
                    manga = manga,
                    source = source,
                    jsPluginManager = jsPluginManager,
                    sourceManager = sourceManager,
                )

                chapterList = loadChapterList()
                loadChapter(loader!!, chapterList.first { chapterId == it.chapter.id })
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                mutableState.update { it.copy(initError = e) }
            }
        }
    }

    /**
     * Loads the given [chapter] with this [loader] and updates the currently active chapters.
     * Callers must handle errors.
     */
    private suspend fun loadChapter(
        loader: ChapterLoader,
        chapter: ReaderChapter,
        forceFromSource: Boolean = false,
    ): ViewerChapters {
        // Capture instead of letting this propagate immediately, so viewerChapters below still
        // updates to the errored chapter (chapter.state is already Error(e), set by loader) and the
        // viewer gets a chance to show it via setChapters.
        val loadError = try {
            loader.loadChapter(chapter, forceFromSource)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e
        }

        val chapterPos = chapterList.indexOf(chapter)
        val newChapters = ViewerChapters(
            chapter,
            chapterList.getOrNull(chapterPos - 1),
            chapterList.getOrNull(chapterPos + 1),
        )
        preloadNextChapterAfter(newChapters)

        withContext(Dispatchers.Main) {
            val toDownload = cancelQueuedDownloads(newChapters.currChapter)
            mutableState.update {
                // Add new references first to avoid unnecessary recycling
                newChapters.ref()
                it.viewerChapters?.unref()

                chapterToDownload = toDownload
                it.copy(
                    viewerChapters = newChapters,
                    bookmarked = newChapters.currChapter.chapter.bookmark,
                    novelVisibleChapter = it.novelVisibleChapter?.takeIf { visible ->
                        visible.id == newChapters.currChapter.chapter.id
                    },
                )
            }
        }

        if (loadError != null) throw loadError

        // Prioritize this chapter for translation if it's a novel and translation is enabled
        enqueueTranslationIfNeeded(chapter)

        return newChapters
    }

    /**
     * Called when the user changed to the given [chapter] when changing pages from the viewer.
     * It's used only to set this chapter as active.
     */
    private fun loadNewChapter(chapter: ReaderChapter) {
        val loader = loader ?: return
        endSearchJumpUnless(chapter)
        val staleReload = reloadJob.takeIf { chapter !== state.value.viewerChapters?.currChapter }

        viewModelScope.launch(Dispatchers.IO) {
            // Its cleanup must not land on top of this load.
            staleReload?.cancelAndJoin()
            logcat { "Loading ${chapter.chapter.url}" }

            flushReadTimerAndRestart()

            try {
                loadChapter(loader, chapter)
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Called when the user is going to load the prev/next chapter through the toolbar buttons.
     */
    private suspend fun loadAdjacent(chapter: ReaderChapter): Boolean {
        val loader = loader ?: return false
        if (state.value.isLoadingAdjacentChapter) return false
        endSearchJumpUnless(chapter)
        // Set before waiting on the reload, so a second request meanwhile is turned away.
        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }

        logcat { "Loading adjacent ${chapter.chapter.url}" }

        // loadChapter already surfaces a failure to the viewer (chapter.state = Error triggers
        // displayError() via setChapters), so this catch only needs to stop the caller from
        // treating the switch as successful - see the false return below.
        var success = true
        try {
            reloadJob?.cancelAndJoin()
            withContext(Dispatchers.IO) {
                loadChapter(loader, chapter)
            }
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            logcat(LogPriority.ERROR, e)
            success = false
        } finally {
            mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
        }
        return success
    }

    /**
     * Prepares the next chapter for novel infinite-scroll without changing the active chapter.
     * This loads the chapter's page list (via [ChapterLoader]) but does not update [State.viewerChapters].
     */
    suspend fun prepareNextChapterForInfiniteScroll(): ReaderChapter? {
        val nextChapter = state.value.viewerChapters?.nextChapter ?: return null
        prepareChapterForInfiniteScroll(nextChapter)
        return nextChapter
    }

    /**
     * Prepares the next chapter after [anchor] for novel infinite-scroll without changing the active chapter.
     * This allows multi-chapter append without requiring the active chapter to change.
     */
    suspend fun prepareNextChapterForInfiniteScroll(anchor: ReaderChapter): ReaderChapter? {
        val anchorPos = chapterList.indexOfFirst { it.chapter.id == anchor.chapter.id }
        if (anchorPos < 0) return null
        val nextChapter = chapterList.getOrNull(anchorPos + 1) ?: return null
        prepareChapterForInfiniteScroll(nextChapter)
        return nextChapter
    }

    /**
     * Prepares the previous chapter for novel infinite-scroll without changing the active chapter.
     */
    suspend fun preparePreviousChapterForInfiniteScroll(): ReaderChapter? {
        val prevChapter = state.value.viewerChapters?.prevChapter ?: return null
        prepareChapterForInfiniteScroll(prevChapter)
        return prevChapter
    }

    /**
     * Prepares the previous chapter before [anchor] for novel infinite-scroll without changing the active chapter.
     */
    suspend fun preparePreviousChapterForInfiniteScroll(anchor: ReaderChapter): ReaderChapter? {
        val anchorPos = chapterList.indexOfFirst { it.chapter.id == anchor.chapter.id }
        if (anchorPos < 0) return null
        val prevChapter = chapterList.getOrNull(anchorPos - 1) ?: return null
        prepareChapterForInfiniteScroll(prevChapter)
        return prevChapter
    }

    private suspend fun prepareChapterForInfiniteScroll(chapter: ReaderChapter) {
        val loader = loader ?: return
        if (chapter.state is ReaderChapter.State.Loaded || chapter.state == ReaderChapter.State.Loading) {
            logcat(LogPriority.DEBUG) {
                "ReaderViewModel: prepare skipped for chapter ${chapter.chapter.id}/${chapter.chapter.name}, already state=${chapter.state}"
            }
            return
        }
        logcat(LogPriority.DEBUG) {
            "ReaderViewModel: prepare starting for chapter ${chapter.chapter.id}/${chapter.chapter.name}, state=${chapter.state}"
        }
        try {
            withContext(Dispatchers.IO) {
                loader.loadChapter(chapter)
            }
            logcat(LogPriority.INFO) {
                "ReaderViewModel: prepare finished for chapter ${chapter.chapter.id}/${chapter.chapter.name}, state=${chapter.state}, pages=${chapter.pages?.size ?: 0}"
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) {
                "ReaderViewModel: prepare failed for chapter ${chapter.chapter.id}/${chapter.chapter.name}"
            }
        }
    }

    private fun shouldSetActiveWithoutReload(chapter: ReaderChapter): Boolean {
        val isNovelViewer = state.value.viewer is NovelReaderViewer
        if (!isNovelViewer) return false
        if (!readerPreferences.novelInfiniteScroll.get()) return false

        val pages = chapter.pages ?: return false
        return pages.isNotEmpty() && chapter.state !is ReaderChapter.State.Error
    }

    /**
     * Updates the active chapter pointers without calling [ChapterLoader.loadChapter].
     * Used when switching between already-appended chapters during novel infinite-scroll.
     */
    private fun setActiveChapterWithoutReload(chapter: ReaderChapter) {
        endSearchJumpUnless(chapter)
        if (chapter !== state.value.viewerChapters?.currChapter) reloadJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            flushReadTimerAndRestart()

            val chapterPos = chapterList.indexOfFirst { it.chapter.id == chapter.chapter.id }
            if (chapterPos < 0) return@launch

            val newChapters = ViewerChapters(
                chapter,
                chapterList.getOrNull(chapterPos - 1),
                chapterList.getOrNull(chapterPos + 1),
            )

            withContext(Dispatchers.Main) {
                mutableState.update {
                    newChapters.ref()
                    it.viewerChapters?.unref()
                    chapterToDownload = cancelQueuedDownloads(newChapters.currChapter)
                    it.copy(
                        viewerChapters = newChapters,
                        bookmarked = newChapters.currChapter.chapter.bookmark,
                    )
                }
            }

            enqueueTranslationIfNeeded(chapter)
        }
    }

    /**
     * Enqueue a chapter for translation if the manga is a novel source and translation is enabled.
     * Manually read chapters get [TranslationService.PRIORITY_MANUAL_READ].
     */
    private fun enqueueTranslationIfNeeded(chapter: ReaderChapter) {
        val currentManga = manga ?: return
        if (
            state.value.source?.takeIf { it !is StubSource }?.isNovelSource() == true &&
            translationPreferences.translationEnabled().get() &&
            translationPreferences.smartAutoTranslate().get()
        ) {
            val locator = TranslationLocator(
                sourceName = state.value.source.toString(),
                novelTitle = currentManga.title,
                chapterName = chapter.chapter.name,
                chapterUrl = chapter.chapter.url,
            )
            viewModelScope.launch(Dispatchers.IO) {
                // Already cached for this chapter+lang: the viewer serves it, no API call.
                if (translationService.hasTranslation(locator)) return@launch
                translationService.enqueue(
                    manga = currentManga,
                    chapter = chapter.chapter,
                    priority = TranslationService.PRIORITY_MANUAL_READ,
                )
            }
        }
    }

    private var reloadJob: Job? = null

    /**
     * Reloads the current chapter. If fromSource is true, it will fetch from the source,
     * otherwise it will reload the local/downloaded version. Returns false if nothing was reloaded.
     */
    fun reloadChapter(fromSource: Boolean = false): Boolean {
        val currChapter = state.value.viewerChapters?.currChapter ?: return false
        val loader = loader ?: return false
        // A reload landing after a Next/Previous switch would put back the chapter being left.
        if (state.value.isLoadingAdjacentChapter) return false

        val previousJob = reloadJob
        // Started atomically so even a reload cancelled before it runs still cancels and waits for the earlier
        // ones.
        reloadJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
            // Serialized so each reload sees the loader the previous one left behind. The wait can't be
            // cut short: a reload cancelled while waiting would let the next one start before the
            // earlier ones finished unwinding.
            previousJob?.cancel()
            withContext(NonCancellable) { previousJob?.join() }
            ensureActive()
            if (currChapter !== state.value.viewerChapters?.currChapter || state.value.isLoadingAdjacentChapter) {
                return@launch
            }
            val previousLoader = currChapter.pageLoader
            currChapter.state = ReaderChapter.State.Wait
            try {
                try {
                    loadChapter(loader, currChapter, forceFromSource = fromSource)
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        // The loader records a cancelled load as an error; a reload that was only
                        // cancelled leaves the chapter to be loaded again when next shown.
                        val state = currChapter.state
                        if (state == ReaderChapter.State.Loading ||
                            (state is ReaderChapter.State.Error && state.error is CancellationException)
                        ) {
                            currChapter.state = ReaderChapter.State.Wait
                        }
                        throw e
                    }
                    logcat(LogPriority.ERROR, e) { "Failed to reload chapter" }
                }

                // Notify the viewer to refresh, including with a new error so it can be retried again
                withContext(Dispatchers.Main) {
                    try {
                        state.value.viewerChapters?.let { state.value.viewer?.setChapters(it) }
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        logcat(LogPriority.ERROR, e) { "Failed to show reloaded chapter" }
                    }
                }
            } finally {
                if (previousLoader != null) {
                    withContext(NonCancellable) {
                        withContext(Dispatchers.Main) { currChapter.retirePageLoader(previousLoader) }
                    }
                }
            }
        }
        return true
    }

    private var nextChapterPreloadJob: Job? = null

    /**
     * Preloads the next chapter of [chapters] once the current one has loaded, so it doesn't take bandwidth from the
     * pages being read. Skipped when loading ahead isn't allowed on this network.
     */
    private fun preloadNextChapterAfter(chapters: ViewerChapters) {
        val nextChapter = chapters.nextChapter ?: return
        nextChapterPreloadJob?.cancel()
        nextChapterPreloadJob = viewModelScope.launch(Dispatchers.IO) {
            if (!canLoadAhead()) return@launch
            val current = chapters.currChapter
            // Only online pages load in the background; other loaders load a page once it's shown
            if (current.pageLoader is HttpPageLoader) {
                current.pages.orEmpty().forEach { page ->
                    page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
                }
            }
            preload(nextChapter)
        }
    }

    /**
     * Whether online chapters may load past the pages near the one being read.
     */
    private fun canLoadAhead(): Boolean =
        !readerPreferences.loadAheadOnlyOverWifi.get() || context.activeNetworkState().isWifi

    /**
     * Called when the viewers decide it's a good time to preload a [chapter] and improve the UX so
     * that the user doesn't have to wait too long to continue reading.
     */
    suspend fun preload(chapter: ReaderChapter) {
        if (chapter.state is ReaderChapter.State.Loaded || chapter.state == ReaderChapter.State.Loading) {
            return
        }

        if (chapter.pageLoader?.isLocal == false) {
            val manga = manga ?: return
            val dbChapter = chapter.chapter
            val source = state.value.source ?: return
            val isDownloaded = downloadManager.isChapterDownloadedOnDisk(
                dbChapter.name,
                dbChapter.scanlator,
                dbChapter.url,
                manga.title,
                source,
            )
            if (isDownloaded) {
                chapter.state = ReaderChapter.State.Wait
            }
        }

        if (chapter.state != ReaderChapter.State.Wait && chapter.state !is ReaderChapter.State.Error) {
            return
        }

        val loader = loader ?: return
        try {
            logcat { "Preloading ${chapter.chapter.url}" }
            // Viewer preload is always the immediate next/prev chapter - as "wanted now" as the
            // chapter currently on screen, so it bypasses rate limiting like other interactive
            // fetches instead of waiting behind the shared per-host pacing.
            val host = source.rateLimitHost()
            InteractiveRateLimitBypass.bypassing(host) { loader.loadChapter(chapter) }
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            return
        }
        eventChannel.trySend(Event.ReloadViewerChapters)
    }

    fun onViewerLoaded(viewer: Viewer?) {
        mutableState.update {
            it.copy(viewer = viewer)
        }
    }

    /**
     * Called every time a page changes on the reader. Used to mark the flag of chapters being
     * read, update tracking services, enqueue downloaded chapter deletion, and updating the active chapter if this
     * [page]'s chapter is different from the currently active.
     */
    fun onPageSelected(page: ReaderPage, persistProgress: Boolean = true) {
        // InsertPage doesn't change page progress
        if (page is InsertPage) {
            return
        }

        val selectedChapter = page.chapter
        val pages = selectedChapter.pages ?: return

        // Save last page read and mark as read if needed
        if (persistProgress) {
            updateChapterProgress(selectedChapter, page)
        }

        if (selectedChapter != getCurrentChapter()) {
            if (shouldSetActiveWithoutReload(selectedChapter)) {
                logcat { "Setting ${selectedChapter.chapter.url} as active (no reload)" }
                setActiveChapterWithoutReload(selectedChapter)
            } else {
                logcat { "Setting ${selectedChapter.chapter.url} as active" }
                loadNewChapter(selectedChapter)
            }
        }

        val inDownloadRange = page.number.toDouble() / pages.size > 0.25
        if (inDownloadRange) {
            downloadNextChapters()
        }

        eventChannel.trySend(Event.PageChanged)
    }

    /**
     * Updates the chapter shown in the novel top app bar based on scroll position.
     * This does NOT change the active chapter or reload the viewer.
     * Also triggers auto-download of ahead chapters on chapter change.
     */
    fun setNovelVisibleChapter(chapter: Chapter?) {
        mutableState.update { it.copy(novelVisibleChapter = chapter) }
        downloadNextChapters()

        // Stamp history on visibility so it lands even if the app is killed before onPause flushes
        // the read timer. Duration is added by the timer flush, so 0 here only sets last_read.
        // Dedup by chapter id so repeated same-chapter calls don't each fire a history write.
        val chapterId = chapter?.id
        if (!incognitoMode && chapterId != null && chapterId != lastStampedHistoryChapterId) {
            lastStampedHistoryChapterId = chapterId
            appScope.launch(Dispatchers.IO) {
                val now = Clock.System.now()
                upsertHistory.await(HistoryUpdate(chapterId, now, 0))
                manga?.let { m -> getLibraryManga.applyChapterUpdates(mangaId = m.id, lastRead = now) }
            }
        }
    }

    private var lastStampedHistoryChapterId: Long? = null

    /**
     * Saves reading progress for novel chapters using percentage (0-100).
     * Used by NovelViewer to save scroll position.
     */
    fun saveNovelProgress(page: ReaderPage, progressPercentage: Int, backwardJumpAllowancePercent: Int = 10) {
        val selectedChapter = page.chapter

        if (incognitoMode) return

        val reportedGeneration = synchronized(jumpLock) { jumpGeneration }
        val jumpedWhenReported = isSearchJumpChapter(selectedChapter.chapter.id)
        val heldWhenReported =
            holdsJumpProgress(selectedChapter.chapter.id, progressPercentage.coerceIn(0, 100), commit = false)
        appScope.launch(Dispatchers.IO) {
            // Serialize saves so concurrent calls don't race each other and save
            // old progress values over newer ones (e.g. multiple chapters in flight).
            novelProgressMutex.withLock {
                val clampedProgress = progressPercentage.coerceIn(0, 100)
                val currentProgress = selectedChapter.chapter.lastPageRead

                // Skip save if progress hasn't changed at all
                if (clampedProgress == currentProgress) return@withLock

                // Reject large backward jumps, including spurious 0% reports that fire during
                // relayout/recreation (e.g. orientation lock). A 0 used to be exempted here,
                // which let a transient 0 wipe real progress on reopen. The allowance is normally
                // 10%; paged mode passes ceil(100/pageCount)% instead (see
                // NovelWebViewViewer.saveProgress), since one page of a short chapter can
                // legitimately be a >10% jump - but only that much, not an unconditional bypass.
                if (clampedProgress < currentProgress - backwardJumpAllowancePercent) {
                    logcat(LogPriority.DEBUG) {
                        "NovelProgress: Skipping save - new progress $clampedProgress% is much less than current $currentProgress%"
                    }
                    return@withLock
                }

                // One lock section, so a jump can't end between the check and the hold decision.
                val held = synchronized(jumpLock) {
                    if (jumpGeneration != reportedGeneration) {
                        heldWhenReported
                    } else {
                        holdsJumpProgress(selectedChapter.chapter.id, clampedProgress)
                    }
                }
                if (held) return@withLock

                selectedChapter.update { it.copy(lastPageRead = clampedProgress) }

                // Mark as read if at the configured threshold or more
                val markAsReadThreshold = readerPreferences.novelMarkAsReadThreshold.get()
                val wasRead = selectedChapter.chapter.read
                // A report made during the jump keeps its 100% rule even if the jump ended before it ran.
                val threshold = if (jumpedWhenReported) 100 else markAsReadThreshold
                if (clampedProgress >= threshold && !wasRead) {
                    selectedChapter.update { it.copy(read = true) }
                    updateTrackChapterRead(selectedChapter)
                    deleteChapterIfNeeded(selectedChapter)
                }

                updateChapter.await(
                    ChapterUpdate(selectedChapter.chapter.id) {
                        read = selectedChapter.chapter.read
                        lastPageRead = selectedChapter.chapter.lastPageRead
                    },
                )

                // Notify library of badge changes (important for unread count accuracy)
                if (selectedChapter.chapter.read != wasRead) {
                    manga?.let { m ->
                        val chapters = getChaptersByMangaId.await(m.id)
                        val readCount = chapters.count { it.read }.toLong()
                        val totalCount = chapters.size.toLong()
                        getLibraryManga.applyChapterUpdates(
                            mangaId = m.id,
                            totalChapters = totalCount,
                            readCount = readCount,
                        )
                    }
                }

                logcat(LogPriority.DEBUG) {
                    "NovelProgress: Saved $clampedProgress% for ${selectedChapter.chapter.name}"
                }
            } // end mutex
        }
    }

    /**
     * Update the novel progress percentage in the state for UI display (e.g., slider).
     */
    fun updateNovelProgressPercent(progress: Int) {
        val clamped = progress.coerceIn(0, 100)
        mutableState.update { it.copy(novelProgressPercent = clamped) }
        novelScrollProgress = clamped
    }

    fun updateNovelPageInfo(pageIndex: Int, pageCount: Int) {
        mutableState.update { it.copy(novelPageIndex = pageIndex, novelPageCount = pageCount) }
    }

    private fun downloadNextChapters() {
        if (downloadAheadAmount == 0) return
        val manga = manga ?: return
        if (manga.isLocalNovel()) return

        // Only download ahead if current + next chapter is already downloaded too to avoid jank
        if (getCurrentChapter()?.pageLoader !is DownloadPageLoader) return
        val nextChapter = state.value.viewerChapters?.nextChapter?.chapter ?: return

        viewModelScope.launch(Dispatchers.IO) {
            val isNextChapterDownloaded = downloadManager.isChapterDownloaded(
                nextChapter.name,
                nextChapter.scanlator,
                nextChapter.url,
                manga.title,
                manga.source,
            )
            if (!isNextChapterDownloaded) return@launch

            val chaptersToDownload = getNextChapters.await(manga.id, nextChapter.id).run {
                if (readerPreferences.skipDupe.get()) {
                    removeDuplicates(nextChapter)
                } else {
                    this
                }
            }.take(downloadAheadAmount)

            // The immediate-next chapter is as "wanted now" as the one being read, so it skips
            // rate limiting like any other interactive fetch. Chapters further into the
            // speculative read-ahead buffer aren't urgent yet, so they stay throttled normally.
            downloadManager.downloadChapters(
                manga,
                chaptersToDownload,
                bypassRateLimitChapterIds = setOfNotNull(chaptersToDownload.firstOrNull()?.id),
            )

            chaptersToDownload.forEach { chapter ->
                val chapterId = chapter.id
                val isAlreadyDownloaded = downloadManager.isChapterDownloaded(
                    chapter.name,
                    chapter.scanlator,
                    chapter.url,
                    manga.title,
                    manga.source,
                )
                if (isAlreadyDownloaded) {
                    enqueueDownloadedChapterForTranslation(chapterId)
                } else {
                    pendingTranslationAheadChapterIds.add(chapterId)
                }
            }
        }
    }

    /**
     * Removes [currentChapter] from download queue
     * if setting is enabled and [currentChapter] is queued for download
     */
    private suspend fun cancelQueuedDownloads(currentChapter: ReaderChapter): Download? {
        return downloadManager.getQueuedDownloadOrNull(currentChapter.chapter.id)?.also {
            downloadManager.cancelQueuedDownloads(listOf(it))
        }
    }

    /**
     * Determines if deleting option is enabled and nth to last chapter actually exists.
     * If both conditions are satisfied enqueues chapter for delete
     * @param currentChapter current chapter, which is going to be marked as read.
     */
    private suspend fun deleteChapterIfNeeded(currentChapter: ReaderChapter) {
        val removeAfterReadSlots = downloadPreferences.removeAfterReadSlots.get()
        if (removeAfterReadSlots == -1) return

        // Determine which chapter should be deleted and enqueue
        val currentChapterPosition = chapterList.indexOf(currentChapter)
        val chapterToDelete = chapterList.getOrNull(currentChapterPosition - removeAfterReadSlots)

        // If chapter is completely read, no need to download it
        chapterToDownload = null

        if (chapterToDelete == null || !chapterToDelete.chapter.read) return

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
        val duplicateChapters = if (markDuplicateAsRead) {
            getUnfilteredChapterList()
                .filter {
                    it.id != chapterToDelete.chapter.id &&
                        it.isRecognizedNumber &&
                        it.chapterNumber == chapterToDelete.chapter.chapterNumber
                }
                // The list is loaded once, before these were marked read along with chapterToDelete
                .map { it.copy(read = true) }
        } else {
            emptyList()
        }
        enqueueDeleteChapters(listOf(chapterToDelete.chapter) + duplicateChapters)
    }

    /**
     * Saves the chapter progress (last read page and whether it's read)
     * if incognito mode isn't on.
     *
     * Completing a chapter is saved right away. Other page changes are saved once the reader settles on a page, or
     * when [saveChapterProgress] is called, so flipping through pages doesn't write to the database on every page.
     */
    private fun updateChapterProgress(readerChapter: ReaderChapter, page: Page) {
        val pageIndex = page.index

        mutableState.update {
            it.copy(currentPage = pageIndex + 1)
        }
        readerChapter.requestedPage = pageIndex
        chapterPageIndex = pageIndex

        // For novel chapters each chapter has exactly 1 page (the full text), and last_page_read holds
        // the reading percentage that only saveNovelProgress writes, with its search-jump protection.
        val isNovelChapter = manga?.isNovel == true && (readerChapter.pages?.size ?: 0) <= 1
        if (isNovelChapter) return

        if (incognitoMode || page.status is Page.State.Error) return

        val read = readerChapter.chapter.read || readerChapter.pages?.lastIndex == pageIndex
        // A page change in another chapter would replace that chapter's pending save
        if (pendingProgressChapter != readerChapter) saveChapterProgress()
        readerChapter.update { it.copy(lastPageRead = pageIndex, read = read) }
        pendingProgressSave?.cancel()

        if (readerChapter.pages?.lastIndex == pageIndex) {
            pendingProgressChapter = null
            writeChapterProgress(readerChapter, onComplete = true)
        } else {
            pendingProgressChapter = readerChapter
            pendingProgressSave = viewModelScope.launch {
                delay(PROGRESS_SAVE_DELAY)
                saveChapterProgress()
            }
        }
    }

    /**
     * Writes the progress of the chapter whose page change hasn't been saved yet.
     */
    private fun saveChapterProgress() {
        val readerChapter = pendingProgressChapter ?: return
        pendingProgressChapter = null
        writeChapterProgress(readerChapter, onComplete = false)
    }

    /**
     * Writes the progress of [readerChapter] on the app scope, so it's saved even when the reader is closing.
     */
    private fun writeChapterProgress(readerChapter: ReaderChapter, onComplete: Boolean) {
        // Immediate and through the mutex, which is fair, so the writes land in the order they were made
        appScope.launch(Dispatchers.Main.immediate) {
            progressWrites.withLock {
                if (onComplete) updateChapterProgressOnComplete(readerChapter)

                val chapter = readerChapter.chapter
                updateChapter.await(
                    ChapterUpdate(chapter.id) {
                        read = chapter.read
                        lastPageRead = chapter.lastPageRead
                    },
                )
            }
        }
    }

    private suspend fun updateChapterProgressOnComplete(readerChapter: ReaderChapter) {
        updateTrackChapterRead(readerChapter)
        deleteChapterIfNeeded(readerChapter)

        // Notify library of badge changes so unread counts update immediately
        manga?.let { m ->
            val chapters = getChaptersByMangaId.await(m.id)
            val readCount = chapters.count { it.read }.toLong()
            val totalCount = chapters.size.toLong()
            getLibraryManga.applyChapterUpdates(
                mangaId = m.id,
                totalChapters = totalCount,
                readCount = readCount,
            )
        }

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
        if (!markDuplicateAsRead) return

        val duplicateUnreadChapters = getUnfilteredChapterList()
            .mapNotNull { chapter ->
                if (
                    !chapter.read &&
                    chapter.isRecognizedNumber &&
                    chapter.chapterNumber == readerChapter.chapter.chapterNumber
                ) {
                    ChapterUpdate(chapter.id) { read = true }
                } else {
                    null
                }
            }
        updateChapter.awaitAll(duplicateUnreadChapters)
    }

    fun restartReadTimer() {
        chapterReadStartTime = Clock.System.now()
    }

    /**
     * Saves the chapter last read history on the app scope, so it's written even when the reader is closing.
     */
    fun saveHistory() {
        // Immediate so the read time is taken when the reader pauses
        appScope.launch(Dispatchers.Main.immediate) { updateHistory() }
    }

    /**
     * [restartReadTimer], but serialized against [historyMutex] so a resume-triggered restart can't
     * race an in-flight pause flush from [ReaderActivity.onPause] -- without this, a fast
     * pause/resume can let the restart overwrite [chapterReadStartTime] before the flush reads it.
     */
    suspend fun restartReadTimerSynced() = historyMutex.withLock {
        restartReadTimer()
    }

    /**
     * Flushes the current chapter's read timer, then starts a fresh one, ordered so the flush's
     * read+clear of [chapterReadStartTime] completes before [restartReadTimer] writes the new start.
     * A fire-and-forget flush + [restartReadTimer] pair can't guarantee this: the async flush would
     * observe the already-restarted timer and record a ~0 session duration, losing the chapter that
     * was just left. The write runs [NonCancellable] to survive the load being cancelled.
     */
    private suspend fun flushReadTimerAndRestart() {
        getCurrentChapter()?.let { withContext(NonCancellable) { updateHistory(it) } }
        restartReadTimer()
    }

    suspend fun updateHistory() {
        getCurrentChapter()?.let { updateHistory(it) }
    }

    /**
     * Saves the chapter last read history if incognito mode isn't on.
     */
    private suspend fun updateHistory(readerChapter: ReaderChapter) = historyMutex.withLock {
        saveChapterProgress()
        if (incognitoMode) return@withLock

        val chapterId = readerChapter.chapter.id
        val endTime = Clock.System.now()
        val sessionReadDuration = chapterReadStartTime?.let { (endTime - it).inWholeMilliseconds } ?: 0
        chapterReadStartTime = null

        // Novels stamp last_read on chapter entry via setNovelVisibleChapter, which owns recency.
        // Re-stamping it here (on a chapter switch or pause flush) can push the just-left chapter's
        // last_read past the one being read, so on a hard kill the wrong chapter tops history. Only
        // accumulate duration for novels; manga keeps the entry-less last_read = now behavior.
        if (manga?.isNovel == true) {
            upsertHistory.awaitTimeReadOnly(HistoryUpdate(chapterId, endTime, sessionReadDuration))
        } else {
            upsertHistory.await(HistoryUpdate(chapterId, endTime, sessionReadDuration))
            manga?.let { m -> getLibraryManga.applyChapterUpdates(mangaId = m.id, lastRead = endTime) }
        }
    }

    /**
     * Called from the activity to load and set the next chapter as active.
     */
    suspend fun loadNextChapter(): Boolean {
        val nextChapter = state.value.viewerChapters?.nextChapter ?: return false
        return loadAdjacent(nextChapter)
    }

    /**
     * Called from the activity to load and set the previous chapter as active.
     */
    suspend fun loadPreviousChapter(): Boolean {
        val prevChapter = state.value.viewerChapters?.prevChapter ?: return false
        return loadAdjacent(prevChapter)
    }

    suspend fun findNovelChapterByLink(url: String): ReaderChapter? = withContext(Dispatchers.IO) {
        val source = source
        NovelChapterLinks.find(
            url = url,
            localHost = NovelWebViewHosts.LOCAL_HOST,
            chapters = chapterList,
            storedUrl = { it.chapter.url },
            webUrl = { source?.getChapterUrlOrNull(it.chapter.toSChapter()) },
        )
    }

    suspend fun loadLinkedNovelChapter(chapter: ReaderChapter): Boolean = loadAdjacent(chapter)

    /**
     * Returns the currently active chapter.
     */
    private fun getCurrentChapter(): ReaderChapter? {
        return state.value.currentChapter
    }

    fun getMangaUrl(): String? {
        val manga = manga ?: return null
        val source = source ?: return null

        return try {
            when (source) {
                is HttpSource, is JsSource -> source.getMangaUrlOrNull(manga.toSManga())
                else -> manga.url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    fun getChapterUrl(): String? {
        val sChapter = getCurrentChapter()?.chapter?.toSChapter() ?: return null
        val source = source ?: return null

        return try {
            when (source) {
                is HttpSource, is JsSource -> source.getChapterUrlOrNull(sChapter)
                else -> sChapter.url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    /**
     * Bookmarks the currently active chapter.
     */
    fun toggleChapterBookmark() {
        val readerChapter = getCurrentChapter() ?: return
        val bookmarked = !readerChapter.chapter.bookmark
        readerChapter.update { it.copy(bookmark = bookmarked) }

        // On Main so quick toggles are saved in order
        viewModelScope.launch {
            updateChapter.await(
                ChapterUpdate(readerChapter.chapter.id) {
                    bookmark = bookmarked
                },
            )
        }

        mutableState.update {
            it.copy(
                bookmarked = bookmarked,
            )
        }
    }

    /**
     * Toggles translation mode for the current chapter.
     * When toggled on, triggers reload to translate content.
     * When toggled off, triggers reload to show original content.
     */
    fun toggleTranslation() {
        val newState = !state.value.isTranslating
        mutableState.update {
            it.copy(isTranslating = newState)
        }

        // Send event to reload content with new translation state
        viewModelScope.launch(Dispatchers.IO) {
            try {
                eventChannel.send(Event.ReloadWithTranslation)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Error reloading chapter for translation" }
            }
        }
    }

    /**
     * Turns translation mode off without triggering a reload.
     */
    fun disableTranslation() {
        if (state.value.isTranslating) {
            mutableState.update { it.copy(isTranslating = false) }
        }
    }

    /**
     * Force retranslate the current chapter.
     * Deletes existing translation and re-enqueues for translation.
     */
    fun retranslateCurrentChapter() {
        val currentManga = manga ?: return
        val chapter = getCurrentChapter()?.chapter ?: return

        viewModelScope.launch(Dispatchers.IO) {
            translationService.enqueue(
                manga = currentManga,
                chapter = chapter,
                priority = TranslationService.PRIORITY_MANUAL_READ,
                forceRetranslate = true,
            )
            // Enable translation mode and reload
            mutableState.update { it.copy(isTranslating = true) }
            try {
                eventChannel.send(Event.ReloadWithTranslation)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Error reloading chapter for retranslation" }
            }
        }
    }

    private fun enqueueDownloadedChapterForTranslation(chapterId: Long) {
        val currentManga = manga ?: return
        val chapter = chapterList.firstOrNull { it.chapter.id == chapterId } ?: return

        if (
            state.value.source?.takeIf { it !is StubSource }?.isNovelSource() == true &&
            translationPreferences.translationEnabled().get() &&
            translationPreferences.smartAutoTranslate().get()
        ) {
            translationService.enqueue(
                manga = currentManga,
                chapter = chapter.chapter,
                priority = TranslationService.PRIORITY_AHEAD,
            )
        }
    }

    /**
     * Get the current target translation language.
     */
    fun getTargetTranslationLanguage(): String {
        return translationService.getLastTargetLanguage()
    }

    /**
     * Set the target translation language.
     */
    fun setTargetTranslationLanguage(language: String) {
        translationService.setTargetLanguage(language)
    }

    /** Whether a cached translation exists for [chapterId] in the current target language. */
    suspend fun hasCachedTranslation(chapterId: Long): Boolean {
        val locator = buildTranslationLocator(chapterId) ?: return false
        return translationService.hasTranslation(locator)
    }

    /**
     * Build a portable [TranslationLocator] for [chapterId] (or the current chapter when null),
     * resolving the chapter from the loaded list plus the current manga and source.
     */
    private fun buildTranslationLocator(chapterId: Long?): TranslationLocator? {
        val currentManga = manga ?: return null
        val chapter = chapterId?.let { id -> chapterList.firstOrNull { it.chapter.id == id }?.chapter }
            ?: getCurrentChapter()?.chapter
            ?: return null
        val source = state.value.source ?: return null
        return TranslationLocator(
            sourceName = source.toString(),
            novelTitle = currentManga.title,
            chapterName = chapter.name,
            chapterUrl = chapter.url,
        )
    }

    /**
     * Translate text content using the translation service.
     */
    suspend fun translateContent(content: String, overrideChapterId: Long? = null): String {
        val chapter = getCurrentChapter()
        val chapterId = overrideChapterId ?: chapter?.chapter?.id
        val mangaId = manga?.id

        if (translationPreferences.smartAutoTranslate().get()) {
            val detected = translationService.detectLanguage(content, mangaId)
            val target = translationPreferences.targetLanguage().get()

            logcat(LogPriority.DEBUG) {
                "translateContent: smartAutoTranslate detected=$detected target=$target chapterId=$chapterId"
            }

            if (detected != null && detected.equals(target, ignoreCase = true)) {
                logcat(LogPriority.DEBUG) { "translateContent: skipping - source lang matches target ($detected)" }
                return content
            }
        }
        return translationService.translateChapterContent(
            content = content,
            locator = buildTranslationLocator(chapterId),
        )
    }

    /**
     * Returns the viewer position used by this manga or the default one.
     * For novel sources, always returns NOVEL mode.
     */
    fun getMangaReadingMode(resolveDefault: Boolean = true): Int {
        // For novel sources, always use novel reader
        val source = state.value.source
        if (source?.isNovelSource() == true) {
            return ReadingMode.NOVEL.flagValue
        }

        val default = readerPreferences.defaultReadingMode.get()
        val readingMode = ReadingMode.fromPreference(manga?.readingMode?.toInt())
        return when {
            resolveDefault && readingMode == ReadingMode.DEFAULT -> default
            else -> manga?.readingMode?.toInt() ?: default
        }
    }

    private var readingModeJob: Job? = null

    /**
     * Updates the viewer position for the open manga.
     */
    fun setMangaReadingMode(readingMode: ReadingMode) {
        val manga = manga ?: return
        // Only the latest pick matters, and letting an older one finish last would restore its choice
        readingModeJob?.cancel()
        readingModeJob = viewModelScope.launch(Dispatchers.IO) {
            setMangaViewerFlags.awaitSetReadingMode(manga.id, readingMode.flagValue.toLong())
            val updatedManga = getManga.await(manga.id)
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.lastPageRead

                mutableState.update { it.copy(manga = updatedManga) }
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    /**
     * Returns the orientation type used by this manga or the default one.
     */
    fun getMangaOrientation(resolveDefault: Boolean = true): Int {
        val default = readerPreferences.defaultOrientationType.get()
        val orientation = ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt())
        return when {
            resolveDefault && orientation == ReaderOrientation.DEFAULT -> default
            else -> manga?.readerOrientation?.toInt() ?: default
        }
    }

    private var orientationJob: Job? = null

    /**
     * Updates the orientation type for the open manga.
     */
    fun setMangaOrientationType(orientation: ReaderOrientation) {
        val manga = manga ?: return
        // Only the latest pick matters, and letting an older one finish last would restore its choice
        orientationJob?.cancel()
        orientationJob = viewModelScope.launch(Dispatchers.IO) {
            setMangaViewerFlags.awaitSetOrientation(manga.id, orientation.flagValue.toLong())
            val updatedManga = getManga.await(manga.id)
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.lastPageRead

                mutableState.update { it.copy(manga = updatedManga) }
                eventChannel.send(Event.SetOrientation(getMangaOrientation()))
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    fun toggleCropBorders(): Boolean {
        val isPagerType = ReadingMode.isPagerType(getMangaReadingMode())
        return if (isPagerType) {
            readerPreferences.cropBorders.toggle()
        } else {
            readerPreferences.cropBordersWebtoon.toggle()
        }
    }

    /**
     * Generate a filename for the given [manga] and [page]
     */
    private fun generateFilename(
        manga: Manga,
        page: ReaderPage,
    ): String {
        val chapter = page.chapter.chapter
        val filenameSuffix = " - ${page.number}"
        return DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            DiskUtil.MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
        ) + filenameSuffix
    }

    fun showMenus(visible: Boolean) {
        mutableState.update { it.copy(menuVisible = visible) }
    }

    fun showLoadingDialog() {
        mutableState.update { it.copy(dialog = Dialog.Loading) }
    }

    fun openReadingModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.ReadingModeSelect) }
    }

    fun openOrientationModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.OrientationModeSelect) }
    }

    fun openPageDialog(page: ReaderPage) {
        mutableState.update { it.copy(dialog = Dialog.PageActions(page)) }
    }

    fun openSettingsDialog() {
        mutableState.update { it.copy(dialog = Dialog.Settings) }
    }

    fun openTranslationLanguageDialog() {
        mutableState.update { it.copy(dialog = Dialog.TranslationLanguageSelect) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun setBrightnessOverlayValue(value: Int) {
        mutableState.update { it.copy(brightnessOverlayValue = value) }
    }

    /**
     * Saves the image of the selected page on the pictures directory and notifies the UI of the result.
     * There's also a notification to allow sharing the image somewhere else or deleting it.
     */
    fun saveImage() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val filename = generateFilename(manga, page)

        // Pictures directory.
        val relativePath = if (readerPreferences.folderPerManga.get()) {
            DiskUtil.buildValidFilename(
                manga.title,
            )
        } else {
            ""
        }

        // The save and its notification outlive the reader, the result event doesn't
        viewModelScope.launch {
            val result = appScope.async {
                try {
                    val uri = imageSaver.save(
                        image = Image.Page(
                            inputStream = page.stream!!,
                            name = filename,
                            location = Location.Pictures.create(relativePath),
                        ),
                    )
                    withContext(Dispatchers.Main) { notifier.onComplete(uri) }
                    SaveImageResult.Success(uri)
                } catch (e: Throwable) {
                    notifier.onError(e.message)
                    SaveImageResult.Error(e)
                }
            }.await()
            eventChannel.send(Event.SavedImage(result))
        }
    }

    /**
     * Shares the image of the selected page and notifies the UI with the path of the file to share.
     * The image must be first copied to the internal partition because there are many possible
     * formats it can come from, like a zipped chapter, in which case it's not possible to directly
     * get a path to the file and it has to be decompressed somewhere first. Only the last shared
     * image will be kept so it won't be taking lots of internal disk space.
     */
    fun shareImage(copyToClipboard: Boolean) {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val destDir = context.cacheImageDir

        val filename = generateFilename(manga, page)

        viewModelScope.launch(Dispatchers.IO) {
            try {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, page))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Sets the image of the selected page as cover and notifies the UI of the result.
     */
    fun setAsCover() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return
        val stream = page.stream ?: return

        viewModelScope.launch {
            val result = appScope.async {
                try {
                    manga.editCover(coverManager, stream(), updateManga, coverCache)
                    if (manga.isLocal() || manga.favorite) {
                        SetAsCoverResult.Success
                    } else {
                        SetAsCoverResult.AddToLibraryFirst
                    }
                } catch (e: Exception) {
                    SetAsCoverResult.Error
                }
            }.await()
            eventChannel.send(Event.SetCoverResult(result))
        }
    }

    enum class SetAsCoverResult {
        Success,
        AddToLibraryFirst,
        Error,
    }

    sealed interface SaveImageResult {
        class Success(val uri: Uri) : SaveImageResult
        class Error(val error: Throwable) : SaveImageResult
    }

    /**
     * Starts the service that updates the last chapter read in sync services. This operation
     * will run in a background thread and errors are ignored.
     */
    private fun updateTrackChapterRead(readerChapter: ReaderChapter) {
        if (incognitoMode) return

        val manga = manga ?: return
        val chapterId = readerChapter.chapter.id

        // Reading the last page and leaving right away is common, so it outlives the reader
        appScope.launch {
            if (trackPreferences.autoUpdateTrack.get()) {
                trackChapter.await(context, manga.id, readerChapter.chapter.chapterNumber)
            }

            try {
                val chapter = getChaptersByMangaId.await(manga.id).find { it.id == chapterId }
                if (chapter != null) {
                    sourceTrackerDispatcher.notifyChaptersRead(manga, listOf(chapter))
                }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Reader SourceTrackerDispatcher dispatch failed" }
            }
        }
    }

    /**
     * Enqueues these [chapters] to be deleted when [deletePendingChapters] is called. The download
     * manager handles persisting them across process deaths.
     */
    private suspend fun enqueueDeleteChapters(chapters: List<Chapter>) {
        val manga = manga ?: return
        downloadManager.enqueueChaptersToDelete(chapters, manga)
    }

    /**
     * Deletes all the pending chapters. This operation will run in a background thread and errors
     * are ignored.
     */
    private fun deletePendingChapters() {
        appScope.launch {
            // Progress writes started before leaving may still enqueue the chapter just finished
            progressWrites.withLock {}
            downloadManager.deletePendingChapters()
        }
    }

    @Immutable
    data class State(
        val manga: Manga? = null,
        val source: Source? = null,
        val initError: Throwable? = null,
        val viewerChapters: ViewerChapters? = null,
        val bookmarked: Boolean = false,
        val isLoadingAdjacentChapter: Boolean = false,
        val currentPage: Int = -1,
        /**
         * Chapter currently visible in the novel viewer (for app bar display only).
         */
        val novelVisibleChapter: Chapter? = null,
        /**
         * Current reading progress for novel viewer (0-100 percentage).
         */
        val novelProgressPercent: Int = 0,
        /**
         * Current/total page in the novel webview paged reader (0/0 when paged mode is off).
         */
        val novelPageIndex: Int = 0,
        val novelPageCount: Int = 0,

        /**
         * Whether translation is enabled for the current chapter.
         */
        val isTranslating: Boolean = false,

        /**
         * Viewer used to display the pages (pager, webtoon, ...).
         */
        val viewer: Viewer? = null,
        val dialog: Dialog? = null,
        val menuVisible: Boolean = false,
        val hasUnsavedChanges: Boolean = false,
        @IntRange(from = -100, to = 100) val brightnessOverlayValue: Int = 0,
    ) {
        val currentChapter: ReaderChapter?
            get() = viewerChapters?.currChapter

        val totalPages: Int
            get() = currentChapter?.pages?.size ?: -1
    }

    val bottomBarItems: StateFlow<List<BottomBarItemState>> = readerPreferences
        .novelBottomBarItems
        .changes()
        .map { it.deserializeBottomBarItems() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = readerPreferences.novelBottomBarItems.get().deserializeBottomBarItems(),
        )

    fun setHasUnsavedChanges(hasUnsaved: Boolean) {
        mutableState.update { it.copy(hasUnsavedChanges = hasUnsaved) }
    }

    fun saveBottomBarItems(items: List<BottomBarItemState>) {
        readerPreferences.novelBottomBarItems.set(items.serialize())
    }

    fun saveEditedChapterContent(json: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val array = kotlinx.serialization.json.Json.decodeFromString<kotlinx.serialization.json.JsonArray>(json)
                val m = manga ?: return@launch
                val s = sourceManager.getOrStub(m.source)

                for (item in array) {
                    val jsonObj = item as? kotlinx.serialization.json.JsonObject ?: continue
                    val idStr = (jsonObj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (idStr == "-1") continue
                    val id = idStr?.toLongOrNull() ?: continue
                    val htmlContent =
                        (jsonObj["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: continue

                    val chapter = chapterList.find { it.chapter.id == id }?.chapter ?: continue
                    saveSingleChapterEdits(m, chapter, s, htmlContent)
                }
                setHasUnsavedChanges(false)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to decode edited content json" }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    context.toast(tachiyomi.i18n.novel.TDMR.strings.error_decoding_edits)
                }
            }
        }
    }

    /**
     * Replaces the local downloaded file for a given chapter with the specified edited [htmlContent].
     * Supports both plain directory (.html) and CBZ packed (.cbz) chapter formats.
     */
    private suspend fun saveSingleChapterEdits(
        m: Manga,
        chapter: Chapter,
        s: Source,
        htmlContent: String,
    ) {
        val isDownloaded = downloadManager.isChapterDownloaded(
            chapter.name,
            chapter.scanlator,
            chapter.url,
            m.title,
            m.source,
        )
        val mangaDir = downloadProvider.getMangaDir(m.title, s).getOrNull() ?: return
        val validName = downloadProvider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).first()

        try {
            val tmpDir = mangaDir.createDirectory(validName + "_tmp") ?: return
            val existingDir = if (isDownloaded) {
                downloadProvider.findChapterDir(
                    chapter.name,
                    chapter.scanlator,
                    chapter.url,
                    m.title,
                    s,
                )
            } else {
                null
            }

            if (existingDir != null) {
                if (existingDir.isFile) {
                    existingDir.archiveReader(context).use { archiveReader ->
                        archiveReader.useEntries { entries ->
                            entries.filter { it.isFile && it.name?.endsWith(".html") == false }.forEach { entry ->
                                tmpDir.createFile(entry.name)?.openOutputStream()?.use { os ->
                                    archiveReader.getInputStream(entry.name)?.use { it.copyTo(os) }
                                }
                            }
                        }
                    }
                } else if (existingDir.isDirectory) {
                    existingDir.listFiles()?.filter {
                        it.isFile && it.name?.endsWith(".html") == false
                    }?.forEach { file ->
                        tmpDir.createFile(file.name!!)?.openOutputStream()?.use { os ->
                            file.openInputStream().use { it.copyTo(os) }
                        }
                    }
                }
            }

            // Process HTML to include images
            // Relative chapter urls are resolved against the source's site by the embedder.
            val processedHtml = chapterImageEmbedder.processHtml(htmlContent, chapter.url, tmpDir, s)

            val targetFile = tmpDir.createFile("001.html") ?: return
            targetFile.openOutputStream().bufferedWriter().use { it.write(processedHtml) }

            if (downloadPreferences.saveChaptersAsCBZ.get()) {
                val zip = mangaDir.createFile(validName + ".cbz.tmp")!!
                val compressionLevel = if (m.isNovel) novelDownloadPreferences.zipCompressionLevel().get() else 0
                mihon.core.archive.ZipWriter(context, zip, compressionLevel).use { writer ->
                    tmpDir.listFiles()?.forEach { file ->
                        writer.write(file)
                    }
                }

                if (existingDir != null) {
                    existingDir.delete()
                }

                val currentCbz = mangaDir.findFile(validName + ".cbz")
                currentCbz?.delete()
                zip.renameTo(validName + ".cbz")
                tmpDir.delete()
            } else {
                if (existingDir != null) {
                    existingDir.delete()
                }
                val currentDir = mangaDir.findFile(validName)
                if (currentDir != null && currentDir.isDirectory) {
                    currentDir.delete()
                }
                tmpDir.renameTo(validName)
            }

            if (!isDownloaded) {
                downloadCache.addChapter(validName, mangaDir, m)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to save edited chapter" }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                context.toast(tachiyomi.i18n.novel.TDMR.strings.error_saving_edits)
            }
        }
    }

    val comments = ReaderComments(viewModelScope, ::createCommentsPager)

    private fun createCommentsPager(chapterId: Long): ChapterCommentsPager? {
        val source = source ?: return null
        val chapter = getCurrentChapter()?.chapter?.takeIf { it.id == chapterId }
            ?: chapterList.find { it.chapter.id == chapterId }?.chapter
            ?: return null
        val sChapter = chapter.toSChapter()
        val chapterUrl = source.getChapterUrlOrNull(sChapter)?.takeIf { it.startsWith("http") }
        val siteUrl = chapterUrl?.toHttpUrlOrNull()
        val siteHost = siteUrl?.host
        return ChapterCommentsPager(source, sChapter, chapterUrl) { url, form ->
            withContext(Dispatchers.IO) {
                val client = (source as? HttpSource)?.client ?: networkHelper.client
                val requestUrl = url.toHttpUrlOrNull()
                // A form carries a nonce: never send one over cleartext
                check(form == null || requestUrl?.isHttps == true) {
                    "Refusing to send a form over HTTP"
                }
                val headers = when {
                    // Sources may put credentials in their headers: same host,
                    // HTTPS only, from the very first request
                    requestUrl?.let { it.host != siteHost || !it.isHttps } != false -> Headers.EMPTY
                    source is HttpSource -> source.headers
                    source is JsSource -> source.getCoverRequestHeaders(null)
                    else -> Headers.EMPTY
                }
                // Redirects are followed by hand: OkHttp keeps Cookie and custom headers
                // across hosts, and the source's headers may carry credentials
                val noRedirectClient = client.newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build()
                // The shared jar attaches cookies per request, so clearing headers is
                // not enough after a downgrade: that leg must carry no cookies at all
                val noCookieClient = noRedirectClient.newBuilder()
                    .cookieJar(okhttp3.CookieJar.NO_COOKIES)
                    // The Cloudflare challenge opens a WebView on the URL, which
                    // would send shared-store cookies even on the HTTP leg
                    .apply { interceptors().removeAll { it is CloudflareInterceptor } }
                    .build()
                // Cookies only ever travel over HTTPS, including the first request
                var carryCookies = requestUrl?.isHttps == true
                var currentUrl = url
                var currentHeaders = headers
                var currentForm = form
                var redirects = 0
                while (true) {
                    val request = if (currentForm == null) {
                        GET(currentUrl, currentHeaders)
                    } else {
                        val body = FormBody.Builder()
                            .apply { currentForm.forEach { (name, value) -> add(name, value) } }
                            .build()
                        POST(
                            currentUrl,
                            currentHeaders.newBuilder().set("X-Requested-With", "XMLHttpRequest").build(),
                            body,
                        )
                    }
                    val response = (if (carryCookies) noRedirectClient else noCookieClient)
                        .newCall(request).await()
                    val location = response.header("Location")
                    if (response.code !in 300..399 || location == null) {
                        return@withContext response.use {
                            check(it.isSuccessful) { "HTTP ${it.code}" }
                            it.body.string()
                        }
                    }
                    response.close()
                    check(++redirects <= 5) { "Too many redirects" }
                    val from = currentUrl.toHttpUrlOrNull()
                    val to = from?.resolve(location)
                        ?: error("Invalid redirect")
                    if (to.host != from.host || (from.isHttps && !to.isHttps)) {
                        currentHeaders = Headers.EMPTY
                        carryCookies = false
                        // A form body (wpDiscuz nonce, post id) must not be replayed
                        // to a destination that never passed the endpoint check
                        check(currentForm == null || response.code !in listOf(307, 308)) {
                            "Refusing to replay form across hosts or downgrade"
                        }
                    }
                    // 307/308 keep the method; the others turn a POST into a GET
                    if (response.code !in listOf(307, 308)) currentForm = null
                    currentUrl = to.toString()
                }
                @Suppress("UNREACHABLE_CODE")
                error("Unreachable")
            }
        }
    }

    fun openCommentsDialog() {
        val chapter = getCurrentChapter()?.chapter ?: return
        mutableState.update { it.copy(dialog = Dialog.Comments(chapter)) }
        comments.open(chapter.id)
    }

    // Quotes functionality
    private fun quoteSourceName(): String? = source?.toString()

    fun getQuotes(): List<Quote> {
        val manga = manga ?: return emptyList()
        val sourceName = quoteSourceName() ?: return emptyList()
        return quoteManager.getQuotes(sourceName, manga.title)
    }

    fun saveQuote(text: String, chapterName: String, paragraphIndex: Int? = null) {
        val manga = manga ?: return
        val sourceName = quoteSourceName() ?: return
        // A manually added quote arrives with no chapter label; anchor it to the open chapter so the
        // list doesn't render a blank line.
        val resolvedChapterName = chapterName.ifBlank { getCurrentChapter()?.chapter?.name.orEmpty() }
        val quote = Quote(
            chapterName = resolvedChapterName,
            content = text,
            timestamp = System.currentTimeMillis(),
            paragraphIndex = paragraphIndex,
        )
        quoteManager.addQuote(sourceName, manga.title, quote)
    }

    fun deleteQuote(quote: Quote) {
        val manga = manga ?: return
        val sourceName = quoteSourceName() ?: return
        quoteManager.removeQuote(sourceName, manga.title, quote.id)
    }

    fun updateQuote(quote: Quote) {
        val manga = manga ?: return
        val sourceName = quoteSourceName() ?: return
        quoteManager.updateQuote(sourceName, manga.title, quote)
    }

    fun reorderQuotes(quotes: List<Quote>) {
        val manga = manga ?: return
        val sourceName = quoteSourceName() ?: return
        quoteManager.reorderQuotes(sourceName, manga.title, quotes)
    }

    sealed interface Dialog {
        data object Loading : Dialog
        data object Settings : Dialog
        data object ReadingModeSelect : Dialog
        data object OrientationModeSelect : Dialog
        data object TranslationLanguageSelect : Dialog
        data class PageActions(val page: ReaderPage) : Dialog
        data class Comments(val chapter: Chapter) : Dialog
    }

    sealed interface Event {
        data object ReloadViewerChapters : Event
        data object PageChanged : Event
        data object ReloadWithTranslation : Event
        data class SetOrientation(val orientation: Int) : Event
        data class SetCoverResult(val result: SetAsCoverResult) : Event

        data class SavedImage(val result: SaveImageResult) : Event
        data class ShareImage(val uri: Uri, val page: ReaderPage) : Event
        data class CopyImage(val uri: Uri) : Event
    }
}

// How far from a search match the reader can scroll before it counts as reading on.
private const val JUMP_HOLD_SLACK_PERCENT = 2
private val PROGRESS_SAVE_DELAY = 2.seconds
