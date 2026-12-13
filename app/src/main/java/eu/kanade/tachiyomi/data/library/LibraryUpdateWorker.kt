package eu.kanade.tachiyomi.data.library

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.interceptor.BackgroundRateLimitGuard
import eu.kanade.tachiyomi.network.interceptor.withRateLimitWaitUpdates
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.rateLimitHost
import eu.kanade.tachiyomi.util.lang.chop
import eu.kanade.tachiyomi.util.source.getMangaUrlOrNull
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.download.service.NovelDownloadPreferences
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_NETWORK_NOT_METERED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_OUTSIDE_RELEASE_PERIOD
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceNotInstalledException
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.math.max
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Instant

private const val MEMORY_PRESSURE_THRESHOLD = 0.85

@OptIn(ExperimentalAtomicApi::class)
class LibraryUpdateWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var sourceManager: SourceManager

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var downloadManager: DownloadManager

    @Inject private lateinit var getLibraryManga: GetLibraryManga

    @Inject private lateinit var getManga: GetManga

    @Inject private lateinit var fetchInterval: FetchInterval

    @Inject private lateinit var filterChaptersForDownload: FilterChaptersForDownload

    @Inject private lateinit var updateMangaFromRemote: UpdateMangaFromRemote

    @Inject private lateinit var notifier: LibraryUpdateNotifier

    @Inject private lateinit var novelDownloadPreferences: NovelDownloadPreferences

    private var mangaToUpdate: List<tachiyomi.domain.library.model.LibraryManga> = mutableListOf()

    // Flags set from input data for "Update Selected" mode
    private var forceFetchDetails = false
    private var skipChapterFetch = false

    override suspend fun doWork(): Result {
        graph.inject(this)

        if (tags.contains(WORK_NAME_AUTO)) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                val restrictions = libraryPreferences.autoUpdateDeviceRestrictions.get()
                if ((DEVICE_ONLY_ON_WIFI in restrictions) && !context.isConnectedToWifi()) {
                    return Result.retry()
                }
            }

            // Find a running manual worker. If exists, try again later
            if (context.workManager.isRunning(WORK_NAME_MANUAL)) {
                return Result.retry()
            }
        }

        setForegroundSafely()

        libraryPreferences.lastUpdatedTimestamp.set(Clock.System.now().toEpochMilliseconds())

        val mangaIds = loadMangaIds()
        forceFetchDetails = inputData.getBoolean(KEY_FETCH_DETAILS, false)
        skipChapterFetch = !inputData.getBoolean(KEY_FETCH_CHAPTERS, true)
        val ignoreSkip = inputData.getBoolean(KEY_IGNORE_SKIP, false)

        if (mangaIds != null) {
            addSpecificMangaToQueue(mangaIds, ignoreSkip)
        } else {
            val categoryId = inputData.getLong(KEY_CATEGORY, -1L)
            val restrictToNovel = if (inputData.hasKeyWithValueOfType(
                    KEY_RESTRICT_TO_NOVEL,
                    Boolean::class.javaObjectType,
                )
            ) {
                inputData.getBoolean(KEY_RESTRICT_TO_NOVEL, false)
            } else {
                null
            }
            addMangaToQueue(categoryId, restrictToNovel)
        }

        return withContext(Dispatchers.IO) {
            try {
                updateChapterList()
                Result.success()
            } catch (e: Exception) {
                if (e is CancellationException) {
                    // Assume success although cancelled
                    Result.success()
                } else {
                    logcat(LogPriority.ERROR, e)
                    Result.failure()
                }
            } finally {
                notifier.cancelProgressNotification()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_LIBRARY_PROGRESS,
            notifier.progressNotificationBuilder.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    /**
     * Adds specific manga to the update queue by ID.
     * Used by "Update Selected" to update a user-chosen subset.
     */
    private suspend fun addSpecificMangaToQueue(mangaIds: LongArray, ignoreSkipRecentlyUpdated: Boolean) {
        val mangaIdSet = mangaIds.toSet()
        val skipUpdateTime = if (ignoreSkipRecentlyUpdated) {
            0
        } else {
            try {
                libraryPreferences.skipUpdateTime.get()
            } catch (_: Exception) {
                0
            }
        }
        val currentTime = Clock.System.now()

        val libraryManga = getLibraryManga.awaitForUpdate()

        mangaToUpdate = libraryManga
            .filter { it.id in mangaIdSet }
            .filter {
                val lastUpdate = it.lastUpdate
                if (skipUpdateTime > 0 && lastUpdate != null) {
                    val daysSinceUpdate = (currentTime - lastUpdate).inWholeDays
                    daysSinceUpdate >= skipUpdateTime
                } else {
                    true
                }
            }
            .sortedBy { it.title }
            .map { it.toLibraryManga() }
    }

    /**
     * Adds list of manga to be updated.
     *
     * @param categoryId the ID of the category to update, or -1 if no category specified.
     */
    private suspend fun addMangaToQueue(categoryId: Long, restrictToNovel: Boolean? = null) {
        // Defer library loading - just set filter criteria
        val includedCategories = if (categoryId != -1L) {
            listOf(categoryId)
        } else {
            libraryPreferences.updateCategories.get().map { it.toLong() }
        }
        val excludedCategories = if (categoryId == -1L) {
            libraryPreferences.updateCategoriesExclude.get().map { it.toLong() }
        } else {
            emptyList()
        }

        val restrictions = libraryPreferences.autoUpdateMangaRestrictions.get()
        val skipUpdateTime = libraryPreferences.skipUpdateTime.get()
        val skippedUpdates = mutableListOf<Pair<Manga, String?>>()
        val timeZone = TimeZone.currentSystemDefault()
        val fetchWindowUpperBound = fetchInterval.getWindow(
            Clock.System.now().toLocalDateTime(timeZone).date,
            timeZone,
        ).endInclusive
        val currentTime = Clock.System.now()

        val libraryManga = getLibraryManga.awaitForUpdate()

        val listByCategory = if (categoryId != -1L) {
            libraryManga.filter { categoryId in it.categories }
        } else {
            libraryManga.filter {
                val included = includedCategories.isEmpty() || it.categories.intersect(includedCategories).isNotEmpty()
                val excluded = it.categories.intersect(excludedCategories).isNotEmpty()
                included && !excluded
            }
        }
        val listToUpdate = if (restrictToNovel != null) {
            listByCategory.filter { manga ->
                // The stored flag can be stale when a source was unavailable at backfill; prefer the live source.
                val isNovel = sourceManager.get(manga.source)?.isNovelSource ?: manga.isNovel
                isNovel == restrictToNovel
            }
        } else {
            listByCategory
        }

        mangaToUpdate = listToUpdate
            .filter {
                when {
                    it.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && it.totalChapters > 0L -> {
                        skippedUpdates.add(
                            it.toManga() to context.stringResource(MR.strings.skipped_reason_not_always_update),
                        )
                        false
                    }

                    MANGA_NON_COMPLETED in restrictions && it.status.toInt() == SManga.COMPLETED -> {
                        skippedUpdates.add(it.toManga() to context.stringResource(MR.strings.skipped_reason_completed))
                        false
                    }

                    MANGA_HAS_UNREAD in restrictions && it.unreadCount != 0L -> {
                        skippedUpdates.add(
                            it.toManga() to context.stringResource(MR.strings.skipped_reason_not_caught_up),
                        )
                        false
                    }

                    MANGA_NON_READ in restrictions && it.totalChapters > 0L && !it.hasStarted -> {
                        skippedUpdates.add(
                            it.toManga() to context.stringResource(MR.strings.skipped_reason_not_started),
                        )
                        false
                    }

                    MANGA_OUTSIDE_RELEASE_PERIOD in restrictions &&
                        it.nextUpdate.let { next -> next != null && next > fetchWindowUpperBound } -> {
                        skippedUpdates.add(
                            it.toManga() to context.stringResource(MR.strings.skipped_reason_not_in_release_period),
                        )
                        false
                    }

                    // Explicitly define parameters to fix compiler ambiguity
                    skipUpdateTime > 0 && it.lastUpdate != null -> {
                        val daysSinceUpdate = (currentTime - it.lastUpdate!!).inWholeDays
                        if (daysSinceUpdate < skipUpdateTime) {
                            skippedUpdates.add(
                                it.toManga() to "Skipped: Updated $daysSinceUpdate day(s) ago",
                            )
                            false
                        } else {
                            true
                        }
                    }

                    else -> true
                }
            }
            .sortedBy { it.title }
            .map { it.toLibraryManga() }

        notifier.showQueueSizeWarningNotificationIfNeeded(mangaToUpdate.map { it.manga })

        if (skippedUpdates.isNotEmpty()) {
            // TODO: surface skipped reasons to user?
            logcat {
                skippedUpdates
                    .groupBy { it.second }
                    .map { (reason, entries) -> "$reason: [${entries.map { it.first.title }.sorted().joinToString()}]" }
                    .joinToString()
            }
        }
    }

    /**
     * Method that updates manga in [mangaToUpdate]. It's called in a background thread, so it's safe
     * to do heavy operations or network calls here.
     * For each manga it calls [updateManga] and updates the notification showing the current
     * progress.
     *
     * @return an observable delivering the progress of each update.
     */
    private suspend fun updateChapterList() {
        val defaultSemaphore = Semaphore(5)
        val novelSemaphore = Semaphore(max(1, novelDownloadPreferences.parallelNovelUpdates().get()))
        val progressCount = AtomicInt(0)
        val currentlyUpdatingManga = CopyOnWriteArrayList<Manga>()
        val newUpdates = CopyOnWriteArrayList<Pair<Manga, Array<Chapter>>>()
        val failedUpdates = CopyOnWriteArrayList<Pair<Manga, String?>>()
        val hasDownloads = AtomicBoolean(false)
        val libraryCacheUpdates = ConcurrentHashMap<Long, (Manga) -> Manga>()
        val timeZone = TimeZone.currentSystemDefault()
        val fetchWindow = fetchInterval.getWindow(Clock.System.now().toLocalDateTime(timeZone).date, timeZone)
        val globalUpdateThrottlingMs = libraryPreferences.autoUpdateThrottle.get().toLong()
        val updateStagger = novelDownloadPreferences.enableUpdateStaggering().get()

        coroutineScope {
            mangaToUpdate.groupBy { it.manga.source }.values
                .sortedByDescending { it.size }
                .map { mangaInSource ->
                    async {
                        val source = sourceManager.get(mangaInSource.first().manga.source)
                        val host = source.rateLimitHost()
                        val semaphore = if (source?.isNovelSource == true) novelSemaphore else defaultSemaphore

                        // Novel sources are paced per-request by the shared OkHttp client's
                        // rate-limit interceptor now, not here. Non-novel sources keep the
                        // existing global library-update throttle.
                        val updateThrottlingMs = if (source?.isNovelSource == true) {
                            0L
                        } else {
                            globalUpdateThrottlingMs
                        }

                        semaphore.withPermit {
                            mangaInSource.forEachIndexed { index, libraryManga ->
                                val manga = libraryManga.manga
                                ensureActive()

                                // Check memory pressure before each manga update
                                checkMemoryPressure()

                                // Apply an additional delay of 3-8 minutes every 5 sources
                                if ((index + 1) % 5 == 0 && updateStagger) {
                                    // Randomly select minutes, convert to ms
                                    // Add a random number to appear more typical
                                    val stagger = (Random.nextLong(3, 8) * 60000L) + Random.nextLong(23, 999)
                                    Log.d("LibraryUpdate", "Staggering for ${stagger}ms")
                                    delay(stagger)
                                }

                                Log.v("LibraryUpdate", "Index $index throttle $updateThrottlingMs")
                                // Apply per-source throttling: delay only between updates from SAME source
                                if (index > 0 && updateThrottlingMs != 0L) {
                                    Log.d("LibraryUpdate", "Throttling for ${updateThrottlingMs}ms")
                                    delay(updateThrottlingMs)
                                }

                                // Don't continue to update if manga is not in library
                                if (getManga.await(manga.id)?.favorite != true) {
                                    return@forEachIndexed
                                }

                                withUpdateNotification(
                                    currentlyUpdatingManga,
                                    progressCount,
                                    manga,
                                    host,
                                ) {
                                    // Scoped to just the actual network-triggering work, not the
                                    // surrounding staggering delays/notification bookkeeping - an
                                    // interactive fetch on this host between manga (e.g. during a
                                    // multi-minute staggering pause) should still get the fast
                                    // path, not pay for a background job that isn't even making
                                    // requests right now.
                                    BackgroundRateLimitGuard.active(host) {
                                        try {
                                            val newChapters = updateManga(manga, fetchWindow, libraryCacheUpdates)
                                                .sortedByDescending { it.sourceOrder }

                                            if (newChapters.isNotEmpty()) {
                                                val chaptersToDownload =
                                                    filterChaptersForDownload.await(manga, newChapters)

                                                if (chaptersToDownload.isNotEmpty()) {
                                                    downloadChapters(manga, chaptersToDownload)
                                                    hasDownloads.store(true)
                                                }

                                                // Sources update concurrently, and getAndSet is a separate read and write
                                                synchronized(libraryPreferences.newUpdatesCount) {
                                                    libraryPreferences.newUpdatesCount.getAndSet {
                                                        it + newChapters.size
                                                    }
                                                }

                                                // Convert to the manga that contains new chapters
                                                newUpdates.add(manga to newChapters.toTypedArray())
                                            }
                                        } catch (e: Throwable) {
                                            val errorMessage = when (e) {
                                                is NoChaptersException -> context.stringResource(
                                                    MR.strings.no_chapters_error,
                                                )
                                                // failedUpdates will already have the source, don't need to copy it into the message
                                                is SourceNotInstalledException -> context.stringResource(
                                                    MR.strings.loader_not_implemented_error,
                                                )
                                                else -> e.message
                                            }
                                            failedUpdates.add(manga to errorMessage)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .awaitAll()
        }

        notifier.cancelProgressNotification()

        if (libraryCacheUpdates.isNotEmpty()) {
            getLibraryManga.applyBatchMangaDetailUpdates(libraryCacheUpdates)
        }

        // Update the in-memory library state so badges (unread/total) reflect the new chapters
        // discovered during this update run — without this, users need a full app restart to
        // see updated counts in the library grid.
        if (newUpdates.isNotEmpty()) {
            val batchUpdates = newUpdates.associate { (manga, newChapters) ->
                manga.id to { m: LibraryManga ->
                    m.copy(totalChapters = m.totalChapters + newChapters.size)
                }
            }
            getLibraryManga.applyBatchChapterUpdates(batchUpdates)
        }

        if (newUpdates.isNotEmpty()) {
            notifier.showUpdateNotifications(newUpdates)
            if (hasDownloads.load()) {
                downloadManager.startDownloads()
            }
        }

        if (failedUpdates.isNotEmpty()) {
            val errorFile = writeErrorFile(failedUpdates)
            notifier.showUpdateErrorNotification(
                failedUpdates.size,
                errorFile.getUriCompat(context),
            )
        }
    }

    private suspend fun downloadChapters(manga: Manga, chapters: List<Chapter>) {
        // We don't want to start downloading while the library is updating, because websites
        // may don't like it and they could ban the user.
        downloadManager.downloadChapters(manga, chapters, false)
    }

    /**
     * Updates the chapters for the given manga and adds them to the database.
     *
     * @param manga the manga to update.
     * @return a pair of the inserted and removed chapters.
     */
    private suspend fun updateManga(
        manga: Manga,
        fetchWindow: ClosedRange<Instant>,
        libraryCacheUpdates: ConcurrentHashMap<Long, (Manga) -> Manga>,
    ): List<Chapter> {
        val source = sourceManager.getOrStub(manga.source)

        val update = updateMangaFromRemote(
            source = source,
            manga = manga,
            fetchDetails = forceFetchDetails || libraryPreferences.autoUpdateMetadata.get(),
            fetchChapters = !skipChapterFetch,
            manualFetch = forceFetchDetails,
            fetchWindow = fetchWindow,
            onLibraryCacheUpdate = { id, updater -> libraryCacheUpdates[id] = updater },
        )
            .getOrThrow()

        return if (update.manga.favorite) update.newChapters else emptyList()
    }

    private suspend fun withUpdateNotification(
        updatingManga: CopyOnWriteArrayList<Manga>,
        completed: AtomicInt,
        manga: Manga,
        host: String?,
        block: suspend () -> Unit,
    ) = coroutineScope {
        ensureActive()

        updatingManga.add(manga)
        notifier.showProgressNotification(
            updatingManga,
            completed.load(),
            mangaToUpdate.size,
        )

        withRateLimitWaitUpdates(
            host = host,
            onWaitChanged = { remainingMillis ->
                val waitingMessage = remainingMillis?.let {
                    "Waiting %.1fs for rate limit (${manga.title.chop(30)})".format(it / 1000.0)
                }
                notifier.showProgressNotification(
                    updatingManga,
                    completed.load(),
                    mangaToUpdate.size,
                    waitingMessage,
                )
            },
        ) {
            block()
        }

        ensureActive()

        updatingManga.remove(manga)
        completed.incrementAndFetch()
        notifier.showProgressNotification(
            updatingManga,
            completed.load(),
            mangaToUpdate.size,
        )
    }

    /**
     * Wait if memory usage exceeds the threshold to let GC reclaim before continuing.
     * This prevents OOM when updating many sources concurrently.
     */
    private suspend fun checkMemoryPressure() {
        val runtime = Runtime.getRuntime()
        val maxMem = runtime.maxMemory()
        val usedMem = runtime.totalMemory() - runtime.freeMemory()
        if (usedMem.toDouble() / maxMem > MEMORY_PRESSURE_THRESHOLD) {
            logcat(LogPriority.WARN) {
                "LibraryUpdate: Memory pressure ${usedMem / 1024 / 1024}MB / ${maxMem / 1024 / 1024}MB, pausing..."
            }
            System.gc()
            delay(2000)
        }
    }

    /**
     * Writes basic file of update errors to cache dir.
     * Includes full URLs for easy re-import or debugging.
     */
    private suspend fun writeErrorFile(errors: List<Pair<Manga, String?>>): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("tsundoku_update_errors.txt")
                file.bufferedWriter().use { out ->
                    out.write(context.stringResource(MR.strings.library_errors_help, ERROR_LOG_HELP_URL) + "\n\n")

                    // Error file format:
                    // ! Error
                    //   # Source
                    //     - Manga Title
                    //       URL: https://full.url/to/manga
                    errors.groupBy({ it.second }, { it.first }).forEach { (error, mangas) ->
                        out.write("\n! ${error}\n")
                        mangas.groupBy { it.source }.forEach { (srcId, mangas) ->
                            val source = sourceManager.getOrStub(srcId)
                            out.write("  # $source\n")
                            mangas.forEach { manga ->
                                out.write("    - ${manga.title}\n")
                                // Get full URL if possible
                                val fullUrl = try {
                                    source.getMangaUrlOrNull(manga.toSManga()) ?: manga.url
                                } catch (_: Exception) {
                                    manga.url
                                }
                                out.write("      URL: $fullUrl\n")
                            }
                        }
                    }

                    // Add a summary section with just URLs for easy copy-paste/re-import
                    out.write("\n\n=== Failed URLs (for re-import) ===\n")
                    errors.forEach { (manga, _) ->
                        val source = sourceManager.getOrStub(manga.source)
                        val fullUrl = try {
                            source.getMangaUrlOrNull(manga.toSManga()) ?: manga.url
                        } catch (_: Exception) {
                            manga.url
                        }
                        out.write("$fullUrl\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {}
        return File("")
    }

    private fun loadMangaIds(): LongArray? {
        inputData.getLongArray(KEY_MANGA_IDS)?.let { return it }
        val filePath = inputData.getString(KEY_IDS_FILE) ?: return null
        return try {
            val file = java.io.File(filePath)
            val ids = file.readText().split(",").mapNotNull { it.trim().toLongOrNull() }.toLongArray()
            file.delete()
            ids
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read manga IDs from file: $filePath" }
            null
        }
    }

    companion object {
        private const val TAG = "LibraryUpdate"
        private const val WORK_NAME_AUTO = "LibraryUpdate-auto"
        private const val WORK_NAME_MANUAL = "LibraryUpdate-manual"

        private const val ERROR_LOG_HELP_URL = "https://tsundoku-otaku.github.io/docs/guides/troubleshooting/"

        private const val MANGA_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 60

        /**
         * Key for category to update.
         */
        private const val KEY_CATEGORY = "category"

        /**
         * Keys for "Update Selected" mode — specific manga IDs with options.
         */
        private const val KEY_MANGA_IDS = "manga_ids"
        private const val KEY_IDS_FILE = "ids_file"
        private const val KEY_FETCH_DETAILS = "fetch_details"
        private const val KEY_FETCH_CHAPTERS = "fetch_chapters"
        private const val KEY_IGNORE_SKIP = "ignore_skip"

        private const val KEY_RESTRICT_TO_NOVEL = "restrict_to_novel"

        fun setupTask(
            context: Context,
            prefInterval: Int? = null,
        ) {
            val preferences = context.appGraph.libraryPreferences
            val interval = prefInterval ?: preferences.autoUpdateInterval.get()
            if (interval > 0) {
                val restrictions = preferences.autoUpdateDeviceRestrictions.get()
                val networkType = if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                    NetworkType.UNMETERED
                } else {
                    NetworkType.CONNECTED
                }
                val networkRequest = NetworkRequest.Builder().apply {
                    removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    if (DEVICE_ONLY_ON_WIFI in restrictions) {
                        addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    }
                    if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    }
                }
                    .build()
                val constraints = Constraints.Builder()
                    // 'networkRequest' only applies to Android 9+, otherwise 'networkType' is used
                    .setRequiredNetworkRequest(networkRequest, networkType)
                    .setRequiresCharging(DEVICE_CHARGING in restrictions)
                    .setRequiresBatteryNotLow(true)
                    .build()

                val request = PeriodicWorkRequestBuilder<LibraryUpdateWorker>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .addTag(TAG)
                    .addTag(WORK_NAME_AUTO)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(
                    WORK_NAME_AUTO,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            } else {
                context.workManager.cancelUniqueWork(WORK_NAME_AUTO)
            }
        }

        suspend fun startNow(
            context: Context,
            category: Category? = null,
            mangaIds: LongArray? = null,
            fetchChapters: Boolean = true,
            fetchDetails: Boolean = false,
            ignoreSkipRecentlyUpdated: Boolean = false,
            restrictToNovel: Boolean? = null,
        ): Boolean = startNow(
            workManager = context.workManager,
            category = category,
            mangaIds = mangaIds,
            fetchChapters = fetchChapters,
            fetchDetails = fetchDetails,
            ignoreSkipRecentlyUpdated = ignoreSkipRecentlyUpdated,
            restrictToNovel = restrictToNovel,
            cacheDir = context.cacheDir,
        )

        /**
         * @param cacheDir where large [mangaIds] lists are spilled to a file (WorkManager input data
         * is size-limited). Without it the ids are always passed inline.
         */
        suspend fun startNow(
            workManager: WorkManager,
            category: Category? = null,
            mangaIds: LongArray? = null,
            fetchChapters: Boolean = true,
            fetchDetails: Boolean = false,
            ignoreSkipRecentlyUpdated: Boolean = false,
            restrictToNovel: Boolean? = null,
            cacheDir: File? = null,
        ): Boolean {
            val manualPending = workManager.getWorkInfosForUniqueWorkFlow(WORK_NAME_MANUAL).first()
                .any { !it.state.isFinished }
            if (workManager.isRunning(TAG) || manualPending) {
                // Already running either as a scheduled or manual job, or a manual request is still queued
                return false
            }

            val inputDataBuilder = androidx.work.Data.Builder().apply {
                if (category != null) putLong(KEY_CATEGORY, category.id)
                putBoolean(KEY_FETCH_DETAILS, fetchDetails)
                putBoolean(KEY_FETCH_CHAPTERS, fetchChapters)
                putBoolean(KEY_IGNORE_SKIP, ignoreSkipRecentlyUpdated)
                if (restrictToNovel != null) putBoolean(KEY_RESTRICT_TO_NOVEL, restrictToNovel)

                if (mangaIds != null) {
                    if (mangaIds.size <= 500 || cacheDir == null) {
                        putLongArray(KEY_MANGA_IDS, mangaIds)
                    } else {
                        val idsFile = File(cacheDir, "update_job_ids_${System.currentTimeMillis()}.txt")
                        idsFile.writeText(mangaIds.joinToString(","))
                        putString(KEY_IDS_FILE, idsFile.absolutePath)
                    }
                }
            }

            val request = OneTimeWorkRequestBuilder<LibraryUpdateWorker>()
                .addTag(TAG)
                .addTag(WORK_NAME_MANUAL)
                .setInputData(inputDataBuilder.build())
                .build()
            workManager.enqueueUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.KEEP, request)

            return true
        }

        fun isRunningFlow(context: Context): Flow<Boolean> =
            context.workManager.getWorkInfosByTagFlow(TAG)
                .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
                .distinctUntilChanged()

        suspend fun stop(context: Context) {
            val workManager = context.workManager
            val workQuery = WorkQuery.Builder.fromTags(listOf(TAG))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            workManager.getWorkInfosFlow(workQuery).first()
                // Should only return one work but just in case
                .forEach {
                    workManager.cancelWorkById(it.id)

                    // Re-enqueue cancelled scheduled work
                    if (it.tags.contains(WORK_NAME_AUTO)) {
                        setupTask(context)
                    }
                }
        }
    }
}
