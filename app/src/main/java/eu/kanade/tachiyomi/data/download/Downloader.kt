package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import mihon.core.archive.ZipWriter
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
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
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its queue contains the list of chapters to download.
 */
class Downloader(
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager = Injekt.get(),
    private val chapterCache: ChapterCache = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    private val novelDownloadPreferences: NovelDownloadPreferences = Injekt.get(),
    private val translationPreferences: TranslationPreferences = Injekt.get(),
    private val translationService: TranslationService = Injekt.get(),
    private val xml: XML = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
) {

    /**
     * Store for persisting downloads across restarts.
     */
    private val store = DownloadStore(context)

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

    /**
     * Notifier for the downloader state and progress.
     */
    private val notifier by lazy { DownloadNotifier(context) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloaderJob: Job? = null

    // Used to avoid spamming warning notifications during bulk queueing.
    private val hasShownQueueSizeWarning = AtomicBoolean(false)

    private val novelChapterTotals = java.util.concurrent.ConcurrentHashMap<Long, Int>()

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
        // restore() does blocking DB lookups per queued download; keep it off the main thread or a
        // large restored queue stalls app startup (splash freeze / ANR).
        scope.launch {
            val chapters = async(Dispatchers.IO) { store.restore() }
            addAllToQueue(chapters.await())
        }
    }

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     */
    fun start(): Boolean {
        if (isRunning || queueState.value.isEmpty()) {
            return false
        }

        val pending = queueState.value.filter { it.status != Download.State.DOWNLOADED }
        pending.forEach {
            if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE
            // Clear previous errors when retrying.
            it.clearError()
        }

        isPaused = false

        launchDownloaderJob()

        return pending.isNotEmpty()
    }

    /**
     * Stops the downloader.
     */
    fun stop(reason: String? = null) {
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

        DownloadJob.stop(context)
    }

    /**
     * Pauses the downloader
     */
    fun pause() {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true

        if (queueState.value.isNotEmpty()) {
            notifier.onPaused()
        }

        DownloadJob.stop(context)
    }

    /**
     * Removes everything from the queue.
     */
    fun clearQueue() {
        cancelDownloaderJob()

        internalClearQueue()
        notifier.dismissProgress()
    }

    /**
     * Pauses downloads for a single novel group without affecting the rest of the queue.
     */
    fun pauseNovelGroup(mangaId: Long) {
        _pausedNovelMangaIds.update { it + mangaId }
        // activeDownloadsFlow will re-evaluate and cancel the in-flight job; status reset
        // happens in launchDownloadJob's CancellationException handler to avoid a race.
    }

    /**
     * Resumes a previously paused novel group, starting the downloader if it isn't running.
     */
    fun resumeNovelGroup(mangaId: Long) {
        _pausedNovelMangaIds.update { it - mangaId }
        if (!isRunning && !isPaused) {
            DownloadJob.start(context)
        }
    }

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun launchDownloaderJob() {
        if (isRunning) return

        downloaderJob = scope.launch {
            val activeDownloadsFlow = combine(
                queueState,
                downloadPreferences.parallelSourceLimit.changes(),
                novelDownloadPreferences.parallelNovelDownloads().changes(),
                // Re-evaluate the active set whenever a group is paused/resumed.
                _pausedNovelMangaIds,
            ) { queue, parallelCount, parallelNovelCount, _ ->
                Triple(queue, parallelCount, parallelNovelCount)
            }.transformLatest { (queue, parallelCount, parallelNovelCount) ->
                while (true) {
                    val maxMangaActiveSources = parallelCount.coerceAtLeast(1)
                    val maxNovelActiveManga = parallelNovelCount.coerceAtLeast(1)

                    var mangaActiveCount = 0
                    var novelActiveCount = 0
                    val usedMangaSourceIds = HashSet<Long>(maxMangaActiveSources)
                    val usedNovelMangaIds = HashSet<Long>(maxNovelActiveManga)

                    val activeDownloads = buildList {
                        for (download in queue) {
                            // Ignore completed downloads, leave them in the queue
                            if (download.status.value > Download.State.DOWNLOADING.value) continue

                            if (download.source.isNovelSource()) {
                                if (download.mangaId in _pausedNovelMangaIds.value) continue
                                if (novelActiveCount >= maxNovelActiveManga) continue
                                if (usedNovelMangaIds.add(download.mangaId)) {
                                    add(download)
                                    novelActiveCount++
                                }
                            } else {
                                if (mangaActiveCount >= maxMangaActiveSources) continue
                                if (usedMangaSourceIds.add(download.source.id)) {
                                    add(download)
                                    mangaActiveCount++
                                }
                            }

                            if (mangaActiveCount >= maxMangaActiveSources && novelActiveCount >= maxNovelActiveManga) {
                                break
                            }
                        }
                    }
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
                val downloadJobs = mutableMapOf<Download, Job>()

                activeDownloadsFlow.collectLatest { activeDownloads ->
                    val downloadJobsToStop = downloadJobs.filter { it.key !in activeDownloads }
                    downloadJobsToStop.forEach { (download, job) ->
                        job.cancel()
                        downloadJobs.remove(download)
                    }

                    val downloadsToStart = activeDownloads.filter { it !in downloadJobs }
                    downloadsToStart.forEach { download ->
                        downloadJobs[download] = launchDownloadJob(download)
                    }
                }
            }
        }
    }

    private fun CoroutineScope.launchDownloadJob(download: Download) = launchIO {
        try {
            // Per-request pacing now happens in the shared OkHttp client
            // (see PerHostDynamicRateLimitInterceptor), not here.
            val host = download.source.rateLimitHost()
            if (download.bypassRateLimit) {
                InteractiveRateLimitBypass.bypassing(host) { downloadChapter(download) }
            } else {
                // Marks this host as having active background work so an unrelated interactive
                // bypass (e.g. the user browsing the same source) can't let this download's own
                // requests skip pacing too.
                BackgroundRateLimitGuard.active(host) { downloadChapter(download) }
            }

            // Remove successful download from queue
            if (download.status == Download.State.DOWNLOADED) {
                removeFromQueue(download)
            }
            if (areAllDownloadsFinished()) {
                stop()
            }
        } catch (e: Throwable) {
            if (e is CancellationException) {
                // Job cancelled (e.g. novel group paused) — reset to QUEUE so it isn't stranded
                // in DOWNLOADING with no active job. Done here to avoid racing with the coroutine.
                if (download.status == Download.State.DOWNLOADING) {
                    download.status = Download.State.QUEUE
                }
                throw e
            }
            logcat(LogPriority.ERROR, e)

            // Mark only this download as failed and continue the queue.
            download.setError(e)
            download.status = Download.State.ERROR

            // If nothing else is pending, stop so the queue doesn't sit "running" with only errors.
            if (areAllDownloadsFinished()) {
                stop()
            }
        } finally {
            // Clean up unconditionally (success, error, or early throw before any progress
            // event) so a chapter that fails before novelChapterProgress ever runs doesn't
            // leave a stale total behind for this manga.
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
        downloaderJob = null
    }

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     */
    fun queueChapters(
        manga: Manga,
        chapters: List<Chapter>,
        autoStart: Boolean,
        bypassRateLimitChapterIds: Set<Long> = emptySet(),
    ) {
        logcat { "queueChapters called: manga=${manga.title}, chapters=${chapters.size}, autoStart=$autoStart" }
        if (chapters.isEmpty()) {
            logcat { "queueChapters: No chapters to queue" }
            return
        }

        val source = sourceManager.get(manga.source) as? CatalogueSource
        if (source == null) {
            logcat { "queueChapters: Source is null or not CatalogueSource. sourceId=${manga.source}" }
            return
        }
        logcat { "queueChapters: Source is ${source.name}, isNovelSource=${source.isNovelSource()}" }

        // Use a background thread for the heavy lifting of checking file existence
        scope.launchIO {
            val (_, downloadedDirs) = provider.findChapterDirs(chapters, manga, source)
            val downloadedChapterIds = HashSet<Long>(downloadedDirs.size)
            for (i in downloadedDirs.indices) {
                if (downloadedDirs[i] != null) {
                    downloadedChapterIds.add(chapters[i].id)
                }
            }

            val queuedChapterIds = HashSet<Long>(queueState.value.size)
            for (queued in queueState.value) {
                queuedChapterIds.add(queued.chapterId)
                // bypassRateLimit is set on new Download objects below, but a chapter already
                // sitting in the queue never reaches that Download.from() call - set it here
                // instead, or the common case (e.g. the reader re-requesting bypass for the same
                // next chapter on every page turn, while it's still downloading from the
                // previous request) silently never applies. Only ever sets it, never clears it:
                // an unrelated queueChapters() call with no bypass intent of its own (the default
                // empty bypassRateLimitChapterIds) must not wipe out a bypass a different caller
                // is still relying on for this same chapter.
                if (queued.chapterId in bypassRateLimitChapterIds) {
                    queued.bypassRateLimit = true
                }
            }

            val chaptersToQueue = chapters.asSequence()
                // Filter out those already downloaded (using batch result)
                .filter { it.id !in downloadedChapterIds }
                // Add chapters to queue from the start.
                .sortedByDescending { it.sourceOrder }
                // Filter out those already enqueued.
                .filter { chapter -> chapter.id !in queuedChapterIds }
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

            logcat { "queueChapters: ${chaptersToQueue.size} chapters to queue after filtering" }

            if (chaptersToQueue.isNotEmpty()) {
                val wasEmpty = queueState.value.isEmpty()
                addAllToQueue(chaptersToQueue)

                // Start downloader if needed
                if (autoStart && wasEmpty) {
                    val queuedDownloads = queueState.value.count { it.source !is UnmeteredSource }
                    val maxDownloadsFromSource = queueState.value
                        .filter { it.source !is UnmeteredSource }
                        .groupBy { it.source.id }
                        .maxOfOrNull { it.value.size }
                        ?: 0
                    if (
                        queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD ||
                        maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
                    ) {
                        if (hasShownQueueSizeWarning.compareAndSet(false, true)) {
                            notifier.onWarning(
                                context.stringResource(
                                    MR.strings.download_queue_size_warning,
                                    context.stringResource(MR.strings.app_name),
                                ),
                                WARNING_NOTIF_TIMEOUT_MS,
                                NotificationHandler.openUrl(context, LibraryUpdateNotifier.HELP_WARNING_URL),
                            )
                        }
                    }
                    DownloadJob.start(context)
                } else if (!isRunning && novelDownloadPreferences.resumeQueueOnNewChapters().get()) {
                    // Resume paused/stopped queue when new chapters are added, if preference enabled.
                    logcat(LogPriority.INFO) { "Resuming download queue: new chapters added while not running" }
                    DownloadJob.start(context)
                }
            }
        }
    }

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     */
    private suspend fun downloadChapter(download: Download) {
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
            val isNovel = download.source.isNovelSource()
            pageList.asFlow().flatMapMerge(
                concurrency = if (isNovel) 1 else downloadPreferences.parallelPageLimit.get(),
            ) { page ->
                flow {
                    // For novel sources, skip image URL fetching - we'll get text content instead
                    if (!isNovel && page.imageUrl.isNullOrEmpty()) {
                        page.status = Page.State.LoadPage
                        try {
                            val httpSource = download.source as? HttpSource
                            if (httpSource != null && page.url.isNotBlank()) {
                                page.imageUrl = httpSource.getImageUrl(page)
                            }
                        } catch (e: Throwable) {
                            page.status = Page.State.Error(e)
                        }
                    }

                    withIOContext { getOrDownloadImage(page, download, tmpDir) }
                    emit(page)
                }
                    .flowOn(Dispatchers.IO)
            }
                .collect {
                    // Do when page is downloaded.
                    if (isNovel) {
                        notifier.onProgressChange(download, novelChapterProgress(download))
                    } else {
                        notifier.onProgressChange(download)
                    }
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
                archiveChapter(mangaDir, chapterDirname, tmpDir, isNovel = download.source.isNovelSource())
            } else {
                tmpDir.renameTo(chapterDirname)
            }

            val mangaForCache = manga ?: Manga.create().copy(
                id = download.mangaId,
                source = download.source.id,
                title = download.mangaTitle,
            )
            cache.addChapter(chapterDirname, mangaDir, mangaForCache)

            DiskUtil.createNoMediaFile(tmpDir, context)

            download.status = Download.State.DOWNLOADED

            // Queue for translation if enabled and is a novel source
            if (download.source.isNovelSource() &&
                translationPreferences.translationEnabled().get() &&
                translationPreferences.autoTranslateDownloads().get()
            ) {
                if (manga != null && chapter != null) {
                    translationService.enqueue(
                        manga = manga,
                        chapter = chapter,
                        priority = TranslationService.PRIORITY_LOW,
                    )
                    TranslationJob.start(context)
                }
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
                val embedder = ChapterImageEmbedder()
                embedder.processHtml(page.text!!, baseUrl, tmpDir)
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
        _queueState.update { current ->
            val alreadyQueued = current.mapTo(HashSet(current.size)) { it.chapterId }
            val toAdd = downloads.filter { it.chapterId !in alreadyQueued }
            toAdd.forEach { download -> download.status = Download.State.QUEUE }
            store.addAll(toAdd)
            current + toAdd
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

    fun removeFromQueue(chapters: List<Chapter>) {
        val chapterIds = chapters.map { it.id }
        removeFromQueueIf { it.chapterId in chapterIds }
    }

    fun removeFromQueue(manga: Manga) {
        removeFromQueueIf { it.mangaId == manga.id }
    }

    fun removeMangasFromQueue(mangas: List<Manga>) {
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

    fun updateQueue(downloads: List<Download>) {
        val wasRunning = isRunning

        if (downloads.isEmpty()) {
            clearQueue()
            stop()
            return
        }

        pause()
        internalClearQueue()
        addAllToQueue(downloads)

        if (wasRunning) {
            DownloadJob.start(context)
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
