package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.getComicInfo
import eu.kanade.presentation.util.chapterTitleOrNumber
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.translation.TranslationJob
import eu.kanade.tachiyomi.data.translation.TranslationService
import eu.kanade.tachiyomi.jsplugin.source.JsSource
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.interceptor.BackgroundRateLimitGuard
import eu.kanade.tachiyomi.network.interceptor.InteractiveRateLimitBypass
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.rateLimitHost
import eu.kanade.tachiyomi.util.chapter.ChapterImageEmbedder
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE
import eu.kanade.tachiyomi.util.storage.saveTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.archive.ZipWriter
import mihon.core.metro.AppCoroutineScope
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.download.service.NovelDownloadPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.translation.service.TranslationPreferences
import tachiyomi.i18n.MR
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its queue contains the list of chapters to download.
 */
@Inject
@SingleIn(AppScope::class)
class Downloader(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager,
    private val chapterCache: ChapterCache,
    private val downloadPreferences: DownloadPreferences,
    private val novelDownloadPreferences: NovelDownloadPreferences,
    private val translationPreferences: TranslationPreferences,
    private val translationService: TranslationService,
    private val xml: XML,
    private val getCategories: GetCategories,
    private val getTracks: GetTracks,
    private val getManga: GetManga,
    private val getChapter: GetChapter,
    private val store: DownloadStore,
    private val notifier: DownloadNotifier,
    private val chapterImageEmbedder: ChapterImageEmbedder,
) {
    /**
     * Queue where active downloads are kept.
     */
    private val _queueState = MutableStateFlow<List<Download>>(emptyList())
    val queueState = _queueState.asStateFlow()

    /**
     * Novel manga ids whose downloads are individually paused, independent of the global queue
     * state. Downloads of these groups are excluded from the active set while the queue runs.
     */
    private val _pausedNovelMangaIds = MutableStateFlow<Set<Long>>(emptySet())
    val pausedNovelMangaIds = _pausedNovelMangaIds.asStateFlow()

    // Held by every start, stop and queue edit, which come from the main thread, the download worker and the
    // deletion jobs, so a check of isRunning can't interleave with another caller's start or stop
    private val lock = Mutex()

    // Kept when canceled, so the next job can wait for it to finish
    @Volatile
    private var downloaderJob: Job? = null

    // Used to avoid spamming warning notifications during bulk queueing.
    private val hasShownQueueSizeWarning = AtomicBoolean(false)

    private val novelChapterTotals = ConcurrentHashMap<Long, Int>()

    /**
     * Whether the downloader is running.
     */
    val isRunning: Boolean
        get() = downloaderJob?.isActive ?: false

    /**
     * Whether the downloader is paused
     */
    @Volatile
    var isPaused: Boolean = false

    init {
        scope.launch(Dispatchers.Main, CoroutineStart.UNDISPATCHED) {
            addAllToQueue(withContext(Dispatchers.IO) { store.restore() })
        }
    }

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     */
    suspend fun start(): Boolean = lock.withLock { startLocked() }

    /**
     * Stops the downloader.
     */
    suspend fun stop(reason: String? = null) = lock.withLock { stopLocked(reason) }

    // Download jobs check this under the lock: by the time they get it, chapters may have been queued or the
    // downloader stopped and started again, and that newer run must not be stopped
    private suspend fun stopIfFinished(owner: Job) = lock.withLock {
        if (downloaderJob === owner && owner.isActive && areAllDownloadsFinished()) stopLocked()
    }

    /**
     * Pauses and stops the downloader, keeping the queue for a later start
     */
    suspend fun pause() = lock.withLock {
        pauseLocked()
        stopLocked()
    }

    /**
     * Removes everything from the queue.
     */
    suspend fun clearQueue() = lock.withLock {
        cancelDownloaderJob()

        internalClearQueue()
        notifier.dismissProgress()
    }

    /**
     * Pauses downloads for a single novel group without affecting the rest of the queue.
     */
    fun pauseNovelGroup(mangaId: Long) {
        // The active set drops the group, which cancels its job, and the job puts its download back in the queue
        _pausedNovelMangaIds.update { it + mangaId }
    }

    /**
     * Resumes a previously paused novel group, starting the downloader if it isn't running.
     */
    fun resumeNovelGroup(mangaId: Long) {
        _pausedNovelMangaIds.update { it - mangaId }
        if (!isRunning && !isPaused) {
            DownloadWorker.start(context)
        }
    }

    private fun startLocked(): Boolean {
        if (isRunning || queueState.value.isEmpty()) {
            return false
        }

        val pending = queueState.value.filter { it.status != Download.State.DOWNLOADED }
        pending.forEach {
            if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE
            it.clearError()
        }

        isPaused = false

        launchDownloaderJob()

        return pending.isNotEmpty()
    }

    private fun stopLocked(reason: String? = null) {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.ERROR }

        if (reason != null) {
            notifier.onWarning(reason)
            return
        }

        if (isPaused && queueState.value.isNotEmpty()) {
            notifier.onPaused()
        } else {
            notifier.onComplete()
        }

        isPaused = false
    }

    private fun pauseLocked() {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true
    }

    /**
     * Manga chapters of a source download one after another, as do the chapters of a novel, while different
     * sources and novels download alongside each other.
     */
    private data class Lane(val sourceId: Long, val novelMangaId: Long?)

    private fun Download.lane() = Lane(source.id, mangaId.takeIf { source.isNovelSource() })

    private data class ActiveSelection(
        val queue: List<Download>,
        val parallelCount: Int,
        val parallelNovelCount: Int,
        val pausedNovelMangaIds: Set<Long>,
    )

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun launchDownloaderJob() {
        if (isRunning) return

        val previousJob = downloaderJob
        downloaderJob = scope.launch {
            // Page writes block, so a canceled job can still be writing the pages this one would start on. Not
            // cancelable, so a job canceled while waiting still finishes after the one before it.
            withContext(NonCancellable) { previousJob?.join() }
            val owner = coroutineContext.job

            val activeDownloadsFlow = combine(
                queueState,
                downloadPreferences.parallelSourceLimit.changes(),
                novelDownloadPreferences.parallelNovelDownloads().changes(),
                _pausedNovelMangaIds,
                ::ActiveSelection,
            ).transformLatest { (queue, parallelCount, parallelNovelCount, pausedNovelMangaIds) ->
                while (true) {
                    val activeDownloads = selectActiveDownloads(
                        queue,
                        maxMangaSources = parallelCount.coerceAtLeast(1),
                        maxNovels = parallelNovelCount.coerceAtLeast(1),
                        pausedNovelMangaIds = pausedNovelMangaIds,
                    )
                    emit(activeDownloads)

                    if (activeDownloads.isEmpty()) break
                    // Suspend until a download enters the ERROR state
                    val activeDownloadsErroredFlow =
                        combine(activeDownloads.map(Download::statusFlow)) { states ->
                            states.contains(Download.State.ERROR)
                        }.filter { it }
                    activeDownloadsErroredFlow.first()
                }
            }
                .distinctUntilChanged()

            // Use supervisorScope to cancel child jobs when the downloader job is cancelled
            supervisorScope {
                val laneJobs = mutableMapOf<Lane, Job>()
                val downloadJobs = ConcurrentHashMap<Download, Job>()

                // A lane runs several of its chapters at once, so a removed one is stopped by itself
                launch {
                    queueState.collect { queue ->
                        downloadJobs.keys.filter { it !in queue }.forEach { downloadJobs.remove(it)?.cancel() }
                    }
                }

                activeDownloadsFlow.collectLatest { activeDownloads ->
                    val activeLanes = activeDownloads.map { it.lane() }
                    val laneJobsToStop = laneJobs.filter { it.key !in activeLanes }
                    laneJobsToStop.forEach { (lane, job) ->
                        job.cancel()
                        laneJobs.remove(lane)
                    }

                    val lanesToStart = activeLanes.filter { it !in laneJobs }
                    lanesToStart.forEach { lane ->
                        laneJobs[lane] = launchLaneJob(lane, downloadJobs, owner)
                    }
                }
            }
        }
    }

    /**
     * Picks the first pending download of each lane that may run: up to [maxMangaSources] manga sources and
     * [maxNovels] novels that aren't paused.
     */
    private fun selectActiveDownloads(
        queue: List<Download>,
        maxMangaSources: Int,
        maxNovels: Int,
        pausedNovelMangaIds: Set<Long>,
    ): List<Download> {
        var mangaActiveCount = 0
        var novelActiveCount = 0
        val usedLanes = HashSet<Lane>()
        return buildList {
            for (download in queue) {
                // Ignore completed downloads, leave them in the queue
                if (download.status.value > Download.State.DOWNLOADING.value) continue

                val lane = download.lane()
                if (lane.novelMangaId != null) {
                    if (lane.novelMangaId in pausedNovelMangaIds) continue
                    if (novelActiveCount >= maxNovels) continue
                    if (usedLanes.add(lane)) {
                        add(download)
                        novelActiveCount++
                    }
                } else {
                    if (mangaActiveCount >= maxMangaSources) continue
                    if (usedLanes.add(lane)) {
                        add(download)
                        mangaActiveCount++
                    }
                }

                if (mangaActiveCount >= maxMangaSources && novelActiveCount >= maxNovels) break
            }
        }
    }

    /**
     * Downloads the queued chapters of [lane] in queue order. They share the lane's page slots, and the next
     * chapter starts once every page of the current one has a slot, so slots don't sit idle while a chapter's last
     * pages finish and it's archived.
     */
    private fun CoroutineScope.launchLaneJob(
        lane: Lane,
        downloadJobs: MutableMap<Download, Job>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        // Novel pages are fetched one at a time
        val slots = Semaphore(if (lane.novelMangaId != null) 1 else downloadPreferences.parallelPageLimit.get())
        while (true) {
            // A canceled job can mark a chapter as downloading after it's been reset, so that counts as waiting too
            val download = queueState
                .map { queue ->
                    queue.firstOrNull {
                        it.lane() == lane &&
                            (it.status == Download.State.QUEUE || it.status == Download.State.DOWNLOADING) &&
                            it !in downloadJobs
                    }
                }
                .filterNotNull()
                .first()
            val pagesStarted = CompletableDeferred<Unit>()
            val job = launchDownloadJob(download, slots, pagesStarted, owner)
            downloadJobs[download] = job
            job.invokeOnCompletion {
                downloadJobs.remove(download, job)
                // A job canceled before it starts never reaches its finally block
                pagesStarted.complete(Unit)
            }
            pagesStarted.await()
        }
    }

    private fun CoroutineScope.launchDownloadJob(
        download: Download,
        slots: Semaphore,
        pagesStarted: CompletableDeferred<Unit>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        try {
            // Removed from the queue between being picked and starting
            if (download !in queueState.value) return@launch

            // Per-request pacing happens in the shared OkHttp client
            val host = download.source.rateLimitHost()
            if (download.bypassRateLimit) {
                InteractiveRateLimitBypass.bypassing(host) { downloadChapter(download, slots, pagesStarted) }
            } else {
                // Marks this host as having active background work so an unrelated interactive
                // bypass (e.g. the user browsing the same source) can't let this download's own
                // requests skip pacing too.
                BackgroundRateLimitGuard.active(host) { downloadChapter(download, slots, pagesStarted) }
            }

            // Remove successful download from queue
            if (download.status == Download.State.DOWNLOADED) {
                removeFromQueue(download)
            }
            stopIfFinished(owner)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                // Canceled, e.g. its novel group was paused, so it waits in the queue instead of staying downloading
                if (download.status == Download.State.DOWNLOADING) {
                    download.status = Download.State.QUEUE
                }
                throw e
            }
            logcat(LogPriority.ERROR, e)

            // Only this download fails, the rest of the queue goes on
            download.setError(e)
            download.status = Download.State.ERROR
            stopIfFinished(owner)
        } finally {
            // Also when the chapter fails before its pages, so the lane moves on to the next one
            pagesStarted.complete(Unit)
            if (download.source.isNovelSource()) {
                clearNovelChapterTotalIfDone(download.mangaId)
            }
        }
    }

    /**
     * Destroys the downloader subscriptions.
     */
    private fun cancelDownloaderJob() {
        downloaderJob?.cancel()
    }

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     * @param bypassRateLimitChapterIds chapters whose downloads skip rate limiting.
     * @return true if the downloader should be started.
     */
    suspend fun queueChapters(
        manga: Manga,
        chapters: List<Chapter>,
        autoStart: Boolean,
        bypassRateLimitChapterIds: Set<Long> = emptySet(),
    ): Boolean {
        if (chapters.isEmpty()) return false

        val source = sourceManager.get(manga.source) as? CatalogueSource ?: return false
        val wasEmpty = queueState.value.isEmpty()
        val chaptersToQueue = withContext(Dispatchers.IO) {
            val downloadedChapterIds = provider.findDownloadedChapterIds(chapters, manga, source)
            val queuedChapterIds = HashSet<Long>(queueState.value.size)
            for (queued in queueState.value) {
                queuedChapterIds.add(queued.chapterId)
                // A chapter already in the queue never gets a new Download, so its bypass is set here. Only ever
                // set, never cleared: a caller without bypass intent must not revoke one another caller relies on.
                if (queued.chapterId in bypassRateLimitChapterIds) {
                    queued.bypassRateLimit = true
                }
            }
            chapters
                // Filter out those already downloaded.
                .filter { it.id !in downloadedChapterIds }
                .asSequence()
                // Add chapters to queue from the start.
                .sortedByDescending { it.sourceOrder }
                // Filter out those already enqueued.
                .filter { it.id !in queuedChapterIds }
                // Create a download for each one.
                .map { chapter ->
                    Download.from(
                        manga = manga,
                        chapter = chapter,
                        source = source,
                        bypassRateLimit = chapter.id in bypassRateLimitChapterIds,
                    )
                }
                .toList()
        }

        if (chaptersToQueue.isEmpty()) return false

        addAllToQueue(chaptersToQueue)

        // Start downloader if needed
        if (autoStart && wasEmpty) {
            val queuedDownloads = queueState.value.count { it.source !is UnmeteredSource }
            val maxDownloadsFromSource = queueState.value
                .filter { it.source !is UnmeteredSource }
                .groupBy { it.source.id }
                .maxOfOrNull { it.value.size }
                ?: 0
            val overThreshold = queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD ||
                maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
            if (overThreshold && hasShownQueueSizeWarning.compareAndSet(false, true)) {
                notifier.onWarning(
                    context.stringResource(
                        MR.strings.download_queue_size_warning,
                        context.stringResource(MR.strings.app_name),
                    ),
                    WARNING_NOTIF_TIMEOUT_MS,
                    NotificationHandler.openUrl(context, LibraryUpdateNotifier.HELP_WARNING_URL),
                )
            }
            return true
        }
        return !isRunning && novelDownloadPreferences.resumeQueueOnNewChapters().get()
    }

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     * @param slots the page download slots of the chapter's lane.
     * @param pagesStarted completed once every page has a slot.
     */
    private suspend fun downloadChapter(download: Download, slots: Semaphore, pagesStarted: CompletableDeferred<Unit>) {
        val mangaDir = provider.getMangaDir(download.mangaTitle, download.source).getOrElse { e ->
            download.setError(e)
            download.status = Download.State.ERROR
            notifier.onError(
                e.message,
                context.chapterTitleOrNumber(download.chapterName, download.chapterNumber),
                download.mangaTitle,
                download.mangaId,
            )
            return
        }

        val availSpace = DiskUtil.getAvailableStorageSpace(mangaDir)
        if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
            download.error = context.stringResource(MR.strings.download_insufficient_space)
            download.status = Download.State.ERROR
            notifier.onError(
                download.error,
                context.chapterTitleOrNumber(download.chapterName, download.chapterNumber),
                download.mangaTitle,
                download.mangaId,
            )
            return
        }

        val chapterDirname = provider.getChapterDirName(
            download.chapterName,
            download.chapterScanlator,
            download.chapterUrl,
        )
        val isNovel = download.source.isNovelSource()

        // Being stopped after the download is moved into place but before it's indexed leaves a finished download
        // on disk that is still queued, and downloading it again would save a second copy next to it
        val archiveName = "$chapterDirname.${if (isNovel) "zip" else "cbz"}"
        if (mangaDir.findFile(archiveName) != null || mangaDir.findFile(chapterDirname) != null) {
            mangaDir.findFile(chapterDirname + TMP_DIR_SUFFIX)?.delete()
            cache.addChapter(chapterDirname, mangaDir, mangaForCache(download))
            download.status = Download.State.DOWNLOADED
            return
        }

        val tmpDir = mangaDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)!!

        try {
            // If the page list already exists, start from the file
            val pageList = download.pages ?: run {
                // Otherwise, pull page list from network and add them to download object
                val pages = download.source.getPageList(download.toDomainChapter().toSChapter())

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }
                // Don't trust index from source
                val reIndexedPages = pages.mapIndexed { index, page ->
                    Page(
                        index = index,
                        url = page.url,
                        imageUrl = page.imageUrl,
                        uri = page.uri,
                    ).also { it.text = page.text }
                }
                download.pages = reIndexedPages
                reIndexedPages
            }

            download.status = Download.State.DOWNLOADING

            // Start downloading images/text, consider we can have downloaded images already
            coroutineScope {
                pageList.forEach { page ->
                    slots.acquire()
                    // Released on completion, since a page canceled before it starts never runs its body
                    launch(Dispatchers.IO) {
                        // Novel pages get their text instead of an image URL
                        if (!isNovel && page.imageUrl.isNullOrEmpty()) {
                            page.status = Page.State.LoadPage
                            try {
                                val httpSource = download.source as? HttpSource
                                if (httpSource != null && page.url.isNotBlank()) {
                                    page.imageUrl = httpSource.getImageUrl(page)
                                }
                            } catch (e: Throwable) {
                                if (e is CancellationException) throw e
                                page.status = Page.State.Error(e)
                            }
                        }

                        getOrDownloadImage(page, download, tmpDir)
                        if (isNovel) {
                            notifier.onProgressChange(download, novelChapterProgress(download))
                        } else {
                            notifier.onProgressChange(download)
                        }
                    }.invokeOnCompletion { slots.release() }
                }
                pagesStarted.complete(Unit)
            }

            // Do after download completes

            if (!isDownloadSuccessful(download, tmpDir)) {
                val pageError = download.pages
                    ?.mapNotNull { (it.status as? Page.State.Error)?.error }
                    ?.firstOrNull()
                if (pageError != null) {
                    download.setError(pageError)
                } else {
                    val failed = download.pages?.count { it.status !is Page.State.Ready } ?: 0
                    download.error = context.stringResource(
                        MR.strings.download_incomplete_error,
                        failed,
                        download.pages?.size ?: 0,
                    )
                }
                download.status = Download.State.ERROR
                notifier.onError(
                    download.error,
                    context.chapterTitleOrNumber(download.chapterName, download.chapterNumber),
                    download.mangaTitle,
                    download.mangaId,
                )
                return
            }

            val manga = getManga.await(download.mangaId)
            val chapter = getChapter.await(download.chapterId)
            if (manga != null && chapter != null) {
                createComicInfoFile(
                    tmpDir,
                    manga,
                    chapter,
                    download.source,
                )
            }

            // Only rename the directory if it's downloaded
            if (downloadPreferences.saveChaptersAsCBZ.get()) {
                archiveChapter(mangaDir, chapterDirname, tmpDir, isNovel = isNovel)
            } else {
                tmpDir.renameTo(chapterDirname)
            }
            cache.addChapter(chapterDirname, mangaDir, manga ?: mangaForCache(download))

            DiskUtil.createNoMediaFile(tmpDir, context)

            download.status = Download.State.DOWNLOADED

            // Queue for translation if enabled and is a novel source
            if (isNovel &&
                manga != null &&
                chapter != null &&
                translationPreferences.translationEnabled().get() &&
                translationPreferences.autoTranslateDownloads().get()
            ) {
                translationService.enqueue(
                    manga = manga,
                    chapter = chapter,
                    priority = TranslationService.PRIORITY_LOW,
                )
                TranslationJob.start(context)
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            // If the page list threw, it will resume here
            logcat(LogPriority.ERROR, error)
            download.setError(error)
            download.status = Download.State.ERROR
            notifier.onError(
                error.message,
                context.chapterTitleOrNumber(download.chapterName, download.chapterNumber),
                download.mangaTitle,
                download.mangaId,
            )
        }
    }

    private suspend fun mangaForCache(download: Download): Manga {
        return getManga.await(download.mangaId) ?: Manga.create().copy(
            id = download.mangaId,
            source = download.source.id,
            title = download.mangaTitle,
        )
    }

    /**
     * Gets the image from the filesystem if it exists or downloads it otherwise.
     *
     * @param page the page to download.
     * @param download the download of the page.
     * @param tmpDir the temporary directory of the download.
     */
    private suspend fun getOrDownloadImage(page: Page, download: Download, tmpDir: UniFile) {
        val debugMsg = buildString {
            append("getOrDownloadImage: page=")
            append(page.number)
            append(", url=")
            append(page.url)
            append(", imageUrl=")
            append(page.imageUrl)
            append(", text=")
            append(page.text?.take(50))
            append(", isNovelSource=")
            append(download.source.isNovelSource())
        }
        logcat { debugMsg }

        // If the page has text, save it as a text file
        if (page.text == null && download.source.isNovelSource()) {
            logcat { "  -> Fetching novel page text for page ${page.number}" }
            try {
                page.text = download.source.fetchPageText(page)
                logcat { "  -> Fetched text, length=${page.text?.length ?: 0}" }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "  -> Error fetching novel page text" }
                page.status = Page.State.Error(e)
                return
            }
        }

        if (download.source.isNovelSource() && page.text.isNullOrBlank() && page.imageUrl.isNullOrEmpty()) {
            logcat(LogPriority.ERROR) { "  -> Novel page ${page.number} returned no text; failing download" }
            page.status = Page.State.Error(Exception("Chapter is empty - the source returned no text"))
            return
        }

        if (!page.text.isNullOrBlank()) {
            val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
            val filename = "%0${digitCount}d.html".format(Locale.ENGLISH, page.number)
            logcat { "  -> Saving text to $filename" }

            // Embed images if enabled
            val htmlContent = if (novelDownloadPreferences.downloadChapterImages().get()) {
                logcat { "  -> Embedding images in chapter HTML" }
                val baseUrl = page.url.takeIf { it.isNotBlank() }
                    ?: (download.source as? HttpSource)?.baseUrl
                    ?: (download.source as? JsSource)?.baseUrl
                chapterImageEmbedder.processHtml(page.text!!, baseUrl, tmpDir)
            } else {
                page.text!!
            }

            val file = try {
                tmpDir.createFile(filename)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to create file $filename" }
                null
            }

            if (file == null) {
                page.status = Page.State.Error(Exception("Failed to create file $filename"))
                return
            }

            file.openOutputStream().use { it.write(htmlContent.toByteArray()) }
            page.uri = file.uri
            page.progress = 100
            page.status = Page.State.Ready
            return
        }

        // If the image URL is empty, skip the page. Empty novel pages are already failed above.
        if (page.imageUrl == null) {
            logcat { "  -> No imageUrl and no text, skipping page ${page.number}" }
            return
        }

        val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
        val filename = "%0${digitCount}d".format(Locale.ENGLISH, page.number)

        // Try to find the image file
        val imageFile = tmpDir.listFiles()?.firstOrNull {
            isDownloadedPageImage(it.name ?: return@firstOrNull false, filename)
        }

        try {
            // If the image is already downloaded, do nothing. Otherwise download from network
            val file = when {
                imageFile != null -> imageFile
                chapterCache.isImageInCache(
                    page.imageUrl!!,
                ) -> copyImageFromCache(chapterCache.getImageFile(page.imageUrl!!), tmpDir, filename)
                else -> {
                    val httpSource = download.source as? HttpSource
                        ?: throw IllegalStateException(
                            "Image download requires HttpSource, got ${download.source::class.simpleName}",
                        )
                    downloadImage(page, httpSource, tmpDir, filename)
                }
            }

            // When the page is ready, set page path, progress (just in case) and status
            splitTallImageIfNeeded(page, tmpDir)

            page.uri = file.uri
            page.progress = 100
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // Mark this page as error and allow to download the remaining
            page.progress = 0
            page.status = Page.State.Error(e)
            notifier.onError(
                e.message,
                context.chapterTitleOrNumber(download.chapterName, download.chapterNumber),
                download.mangaTitle,
                download.mangaId,
            )
        }
    }

    /**
     * Downloads the image from network to a file in tmpDir.
     *
     * @param page the page to download.
     * @param source the source of the page.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun downloadImage(page: Page, source: HttpSource, tmpDir: UniFile, filename: String): UniFile {
        page.status = Page.State.DownloadImage
        page.progress = 0
        return flow {
            val file = tmpDir.findFile("$filename.tmp")
                ?: tmpDir.createFile("$filename.tmp")!!

            try {
                source.getImage(page, file.length()).use {
                    it.body.source().saveTo(
                        // If the server supports partial downloads (HTTP 206),
                        // append to the existing file.
                        // Otherwise, start from scratch and overwrite the file.
                        stream = file.openOutputStream(it.code == 206),
                    )
                    val extension = getImageExtension(it, file)
                    file.renameTo("$filename.$extension")
                }
            } catch (e: HttpException) {
                if (e.code == 416) {
                    file.delete()
                }
                throw e
            }
            emit(file)
        }
            // Retry 3 times, waiting 2, 4 and 8 seconds between attempts.
            .retryWhen { _, attempt ->
                if (attempt < 3) {
                    delay((2L shl attempt.toInt()).seconds)
                    true
                } else {
                    false
                }
            }
            .first()
    }

    /**
     * Copies the image from cache to file in tmpDir.
     *
     * @param cacheFile the file from cache.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private fun copyImageFromCache(cacheFile: File, tmpDir: UniFile, filename: String): UniFile {
        // Delete temp file if it exists
        tmpDir.findFile("$filename.tmp")?.delete()
        val tmpFile = tmpDir.createFile("$filename.tmp")!!
        cacheFile.inputStream().use { input ->
            tmpFile.openOutputStream().use { output ->
                input.copyTo(output)
            }
        }
        val extension = ImageUtil.findImageType(cacheFile.inputStream()) ?: return tmpFile
        tmpFile.renameTo("$filename.${extension.extension}")
        cacheFile.delete()
        return tmpFile
    }

    /**
     * Returns the extension of the downloaded image from the network response, or if it's null,
     * analyze the file. If everything fails, assume it's a jpg.
     *
     * @param response the network response of the image.
     * @param file the file where the image is already downloaded.
     */
    private fun getImageExtension(response: Response, file: UniFile): String {
        val mime = response.body.contentType()?.run { if (type == "image") "image/$subtype" else null }
        return ImageUtil.getExtensionFromMimeType(mime) { file.openInputStream() }
    }

    private fun splitTallImageIfNeeded(page: Page, tmpDir: UniFile) {
        if (!downloadPreferences.splitTallImages.get()) return

        try {
            val filenamePrefix = "%03d".format(Locale.ENGLISH, page.number)
            val imageFile = tmpDir.listFiles()?.firstOrNull { it.name.orEmpty().startsWith(filenamePrefix) }
                ?: error(context.stringResource(MR.strings.download_notifier_split_page_not_found, page.number))

            // If the original page was previously split, then skip
            if (imageFile.name.orEmpty().startsWith("${filenamePrefix}__")) return

            ImageUtil.splitTallImage(tmpDir, imageFile, filenamePrefix)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to split downloaded image" }
        }
    }

    /**
     * Checks if the download was successful.
     *
     * @param download the download to check.
     * @param tmpDir the directory where the download is currently stored.
     */
    private fun isDownloadSuccessful(
        download: Download,
        tmpDir: UniFile,
    ): Boolean {
        // Page list hasn't been initialized
        val downloadPageCount = download.pages?.size ?: return false

        // Ensure that all pages have been downloaded (marked as Ready)
        if (download.downloadedImages != downloadPageCount) {
            logcat {
                "isDownloadSuccessful: downloadedImages=${download.downloadedImages} != downloadPageCount=$downloadPageCount"
            }
            return false
        }

        // For novel sources, pages might not create files (empty pages)
        if (download.source.isNovelSource()) {
            // Just check that all pages are marked as Ready
            return true
        }

        // Ensure that the chapter folder has all the pages (for manga)
        val downloadedImagesCount = tmpDir.listFiles().orEmpty().count {
            val fileName = it.name.orEmpty()
            when {
                fileName in listOf(COMIC_INFO_FILE, NOMEDIA_FILE) -> false
                fileName.endsWith(".tmp") -> false
                // Only count the first split page and not the others
                fileName.contains("__") && !fileName.endsWith("__001.jpg") -> false
                else -> true
            }
        }
        return downloadedImagesCount == downloadPageCount
    }

    /**
     * Checks if the file name matches a downloaded page image.
     *
     * @param fileName Name of the file to check
     * @param pagePrefix Expected page prefix (e.g., "001")
     */
    private fun isDownloadedPageImage(fileName: String, pagePrefix: String): Boolean =
        !fileName.endsWith(".tmp") && (
            fileName.startsWith("$pagePrefix.") ||
                fileName.startsWith("${pagePrefix}__001.")
            )

    /**
     * Archives a chapter into a compressed file.
     * Novels are archived as .zip files, manga chapters as .cbz files.
     */
    private fun archiveChapter(
        mangaDir: UniFile,
        dirname: String,
        tmpDir: UniFile,
        isNovel: Boolean = false,
    ) {
        val extension = if (isNovel) "zip" else "cbz"
        val zip = mangaDir.createFile("$dirname.$extension$TMP_DIR_SUFFIX")!!
        val compressionLevel = if (isNovel) novelDownloadPreferences.zipCompressionLevel().get() else 0
        ZipWriter(context, zip, compressionLevel).use { writer ->
            tmpDir.listFiles()?.forEach { file ->
                writer.write(file)
            }
        }
        zip.renameTo("$dirname.$extension")
        tmpDir.delete()
    }

    /**
     * Creates a ComicInfo.xml file inside the given directory.
     */
    private suspend fun createComicInfoFile(
        dir: UniFile,
        manga: Manga,
        chapter: Chapter,
        source: CatalogueSource,
    ) {
        val categories = getCategories.await(manga.id).map { it.name.trim() }.takeUnless { it.isEmpty() }
        val urls = getTracks.await(manga.id)
            .mapNotNull { track ->
                track.remoteUrl.takeUnless { url -> url.isBlank() }?.trim()
            }
            .plus(
                when (source) {
                    is HttpSource -> source.getChapterUrl(chapter.toSChapter()).trim()
                    else -> chapter.url.trim()
                },
            )
            .distinct()

        val comicInfo = getComicInfo(
            manga,
            chapter,
            urls,
            categories,
            source.name,
        )

        // Remove the old file
        dir.findFile(COMIC_INFO_FILE)?.delete()
        dir.createFile(COMIC_INFO_FILE)!!.openOutputStream().use {
            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
            it.write(comicInfoString.toByteArray())
        }
    }

    /**
     * Returns true if all the queued downloads are in DOWNLOADED or ERROR state.
     */
    private fun areAllDownloadsFinished(): Boolean {
        return queueState.value.none { it.status.value <= Download.State.DOWNLOADING.value }
    }

    private fun novelChapterProgress(download: Download): Pair<Int, Int> {
        val outstanding = queueState.value.count {
            it.mangaId == download.mangaId && it.source.isNovelSource()
        }
        val total = novelChapterTotals.merge(download.mangaId, outstanding, ::maxOf)!!
        return (total - outstanding + 1).coerceIn(1, total) to total
    }

    // Called when a novel download job ends, on every path (success, error, or cancellation).
    // Removes the manga's tracked total once no queued/downloading novel chapters remain for
    // it, so a stale total can't leak into a later, unrelated download batch.
    private fun clearNovelChapterTotalIfDone(mangaId: Long) {
        val hasOutstanding = queueState.value.any {
            it.mangaId == mangaId &&
                it.source.isNovelSource() &&
                it.status.value <= Download.State.DOWNLOADING.value
        }
        if (!hasOutstanding) novelChapterTotals.remove(mangaId)
    }

    private fun addAllToQueue(downloads: List<Download>) {
        _queueState.update { queue ->
            // Callers filter off the queue's thread, so a chapter may have been queued in the meantime
            val queuedChapterIds = queue.mapTo(HashSet()) { it.chapterId }
            val toAdd = downloads.filter { it.chapterId !in queuedChapterIds }
            toAdd.forEach { download ->
                download.status = Download.State.QUEUE
            }
            store.addAll(toAdd)
            queue + toAdd
        }
    }

    private fun removeFromQueue(download: Download) {
        _queueState.update {
            store.remove(download)
            if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                download.status = Download.State.NOT_DOWNLOADED
            }
            it - download
        }
    }

    private inline fun removeFromQueueIf(predicate: (Download) -> Boolean) {
        _queueState.update { queue ->
            val downloads = queue.filter { predicate(it) }
            store.removeAll(downloads)
            downloads.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            queue - downloads
        }
    }

    private fun removeFromQueue(chapters: List<Chapter>) {
        val chapterIds = chapters.mapTo(HashSet()) { it.id }
        removeFromQueueIf { it.chapterId in chapterIds }
    }

    suspend fun removeFromQueue(manga: Manga) = lock.withLock {
        removeFromQueueIf { it.mangaId == manga.id }
    }

    suspend fun removeMangasFromQueue(mangas: List<Manga>) = lock.withLock {
        val mangaIds = mangas.mapTo(HashSet()) { it.id }
        removeFromQueueIf { it.mangaId in mangaIds }
    }

    private fun internalClearQueue() {
        _queueState.update {
            it.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            store.clear()
            emptyList()
        }

        hasShownQueueSizeWarning.set(false)
    }

    /**
     * Replaces the queue with [transform] applied to the current queue. It runs under the lock, so downloads
     * queued or removed meanwhile aren't lost to a stale copy of the queue.
     */
    suspend fun updateQueue(transform: (List<Download>) -> List<Download>) = editQueue {
        // One update, since chapters are queued without the lock
        _queueState.update { queue ->
            val downloads = transform(queue).distinctBy { it.chapterId }
            val kept = downloads.mapTo(HashSet()) { it.chapterId }
            queue.forEach { download ->
                if (download.chapterId !in kept &&
                    (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE)
                ) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            downloads.forEach { it.status = Download.State.QUEUE }
            store.clear()
            store.addAll(downloads)
            downloads
        }
    }

    /**
     * Removes [chapters] from the queue, keeping the state of the downloads that stay.
     */
    suspend fun dequeue(chapters: List<Chapter>) = editQueue {
        removeFromQueue(chapters)
    }

    private suspend inline fun editQueue(edit: () -> Unit) = lock.withLock {
        val wasRunning = isRunning
        if (wasRunning) pauseLocked()

        edit()

        if (wasRunning) {
            if (queueState.value.isEmpty()) stopLocked() else startLocked()
        }
    }

    companion object {
        const val TMP_DIR_SUFFIX = "_tmp"
        const val WARNING_NOTIF_TIMEOUT_MS = 30_000L
        const val CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 15
        private const val DOWNLOADS_QUEUED_WARNING_THRESHOLD = 30
    }
}

// Arbitrary minimum required space to start a download: 200 MB
private const val MIN_DISK_SPACE = 200L * 1024 * 1024
