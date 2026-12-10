package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * Cache where we dump the downloads directory from the filesystem. This class is needed because
 * directory checking is expensive and it slows down the app. The cache is invalidated by the time
 * defined in [renewInterval] as we don't have any control over the filesystem and the user can
 * delete the folders at any time without the app noticing.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadCache(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val sourceManager: SourceManager,
    private val storageManager: StorageManager,
    private val stubSourceRepository: StubSourceRepository,
) {

    private val _changes: Channel<Unit> = Channel(Channel.UNLIMITED)
    val changes = _changes.receiveAsFlow()
        .onStart { emit(Unit) }
        .shareIn(scope, SharingStarted.Lazily, 1)

    /**
     * The interval after which this cache should be invalidated. 1 hour shouldn't cause major
     * issues, as the cache is only used for UI feedback.
     */
    private val renewInterval = 1.hours.inWholeMilliseconds

    /**
     * The last time the cache was refreshed.
     */
    @Volatile
    private var lastRenew = 0L
    private var renewalJob: Job? = null

    @Volatile
    private var generation = 0
    private var rootGeneration = 0
    private val initJob: Job

    private val _isInitializing = MutableStateFlow(false)
    val isInitializing = _isInitializing
        .debounce(1.seconds) // Don't notify if it finishes quickly enough
        .stateIn(scope, SharingStarted.WhileSubscribed(), false)

    private val diskCacheFile: File
        get() = File(context.cacheDir, "dl_index_cache_v3")

    private val scanDispatcher = Dispatchers.IO.limitedParallelism(8)

    private val rootDownloadsDirMutex = Mutex()
    private val removalCounts = HashMap<Long, Int>()
    private val additionCounts = HashMap<Long, Int>()
    private val indexMutex = Mutex()

    @Volatile
    private var rootDownloadsDir = RootDirectory(storageManager.getDownloadsDirectory(), scanComplete = false)

    /** Latest loaded sources, for [currentSources]. Empty until extensions have loaded. */
    @Volatile
    private var loadedSources: List<Source> = emptyList()

    init {
        // Attempt to read cache file
        initJob = scope.launch(Dispatchers.IO) {
            val startGeneration = generation
            rootDownloadsDirMutex.withLock {
                try {
                    if (diskCacheFile.exists() && generation == startGeneration) {
                        val stored = diskCacheFile.inputStream().use {
                            ProtoBuf.decodeFromByteArray<RootDirectory>(it.readBytes())
                        }
                        // Legacy caches only list fully scanned sources
                        val diskCache = if (stored.scanComplete == null) {
                            RootDirectory(
                                stored.dir,
                                stored.sourceDirs,
                                stored.sourceDirs.mapNotNull { (id, dir) ->
                                    dir.dir?.name?.let { id to it.lowercase() }
                                }
                                    .toMap(),
                                scanComplete = true,
                            )
                        } else {
                            stored
                        }
                        if (diskCache.scanComplete != true) {
                            synchronized(this@DownloadCache) {
                                if (generation == startGeneration) {
                                    rootDownloadsDir = diskCache
                                    rootGeneration = startGeneration
                                }
                            }
                            return@withLock
                        }
                        publishIfCurrent(startGeneration) { rootDownloadsDir = diskCache }
                    }
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Failed to initialize from disk cache" }
                    diskCacheFile.delete()
                }
            }
        }

        storageManager.changes
            .onEach { invalidateCache() }
            .launchIn(scope)

        sourceManager.sources
            .onEach { loadedSources = it }
            .launchIn(scope)

        // A stub gaining its name only changes the stub table
        merge(
            sourceManager.sources
                .map { sources -> sources.filterIsInstance<CatalogueSource>().associate { it.id to dirKey(it) } }
                .distinctUntilChanged(),
            stubSourceRepository.subscribeAll()
                .map { stubs -> stubs.filterNot { it.isInvalid }.associate { it.id to dirKey(it) } }
                .distinctUntilChanged(),
        )
            .debounce(1.seconds)
            .onEach { indexNewSourcesSafely() }
            .launchIn(scope)
    }

    /**
     * Returns the ids of the downloaded chapters among the given chapters of one manga.
     *
     * @param chapters the chapters to query, all of the same manga.
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapters.
     */
    fun getDownloadedChapterIds(chapters: List<Chapter>, mangaTitle: String, sourceId: Long): Set<Long> {
        renewCache()

        val mangaDir = rootDownloadsDir.sourceDirs[sourceId]?.mangaDirs?.get(provider.getMangaDirName(mangaTitle))
        if (mangaDir == null || mangaDir.chapterDirs.isEmpty()) return emptySet()

        return chapters
            .filter { chapter ->
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                    .any { it in mangaDir.chapterDirs }
            }
            .mapTo(HashSet()) { it.id }
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param chapterUrl the url of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapter.
     */
    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
    ): Boolean {
        renewCache()

        val sourceDir = rootDownloadsDir.sourceDirs[sourceId]
        if (sourceDir != null) {
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(mangaTitle)]
            if (mangaDir != null) {
                return provider.getValidChapterDirNames(
                    chapterName,
                    chapterScanlator,
                    chapterUrl,
                ).any { it in mangaDir.chapterDirs }
            }
        }
        return false
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getTotalDownloadCount(): Int {
        renewCache()

        // The disk index stores a folder shared by several ids once per id
        return rootDownloadsDir.sourceDirs.values.distinctBy { it.dir?.uri }.sumOf { sourceDir ->
            sourceDir.mangaDirs.values.sumOf { mangaDir ->
                mangaDir.chapterDirs.size
            }
        }
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int {
        renewCache()

        val sourceDir = rootDownloadsDir.sourceDirs[manga.source]
        if (sourceDir != null) {
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)]
            if (mangaDir != null) {
                return mangaDir.chapterDirs.size
            }
        }
        return 0
    }

    /**
     * Populates the cache if needed and suspends until that scan ends. [renewCache] only schedules
     * it, so a caller that reads a zero count as "nothing downloaded" has to wait. Returns false if
     * the scan was cancelled or failed, i.e. the counts cannot be trusted.
     */
    suspend fun awaitReady(): Boolean {
        val (launched, job, startGeneration) = synchronized(this) { Triple(launchRenewal(), renewalJob, generation) }
        if (launched) notifyChanges()
        job?.join()
        if (job?.isCancelled == true) return false
        if (synchronized(this) { generation != startGeneration || lastRenew == 0L }) return false
        if (!indexNewSourcesSafely(waitForSources = false)) return false
        return synchronized(this) { generation == startGeneration && lastRenew != 0L }
    }

    /**
     * Returns downloaded chapter counts for multiple manga with a single cache refresh.
     */
    fun getDownloadCounts(mangaList: List<Manga>): Map<Long, Int> {
        renewCache()

        val sourceDirs = rootDownloadsDir.sourceDirs
        return mangaList.associate { manga ->
            val mangaDirs = sourceDirs[manga.source]?.mangaDirs
            // Building the directory name is the costly part, so it's skipped for sources without downloads
            val mangaDir = if (mangaDirs.isNullOrEmpty()) {
                null
            } else {
                mangaDirs[provider.getMangaDirName(manga.title)]
            }
            manga.id to (mangaDir?.chapterDirs?.size ?: 0)
        }
    }

    /**
     * Adds a chapter that has just been download to this cache.
     *
     * @param chapterDirName the downloaded chapter's directory name.
     * @param mangaUniFile the directory of the manga.
     * @param manga the manga of the chapter.
     */
    suspend fun addChapter(chapterDirName: String, mangaUniFile: UniFile, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            // Retrieve the cached source directory or cache a new one
            var sourceDir = rootDownloadsDir.sourceDirs[manga.source]
            if (sourceDir == null) {
                val source = sourceManager.get(manga.source) ?: return
                val sourceUniFile = provider.findSourceDir(source) ?: return
                sourceDir = SourceDirectory(sourceUniFile)
                rootDownloadsDir.sourceDirs += manga.source to sourceDir
            }

            // Retrieve the cached manga directory or cache a new one
            val mangaDirName = provider.getMangaDirName(manga.title)
            var mangaDir = sourceDir.mangaDirs[mangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += mangaDirName to mangaDir
            }

            // Save the chapter directory
            mangaDir.chapterDirs += chapterDirName
            additionCounts[manga.source] = (additionCounts[manga.source] ?: 0) + 1
        }

        notifyChanges()
    }

    /**
     * Removes a chapter that has been deleted from this cache.
     *
     * @param chapter the chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapter(chapter: Chapter, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            markRemoval(manga.source)
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)] ?: return
            mangaDir.chapterDirs -=
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).toSet()
        }

        notifyChanges()
    }

    /**
     * Removes a list of chapters that have been deleted from this cache.
     *
     * @param chapters the list of chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapters(chapters: List<Chapter>, manga: Manga) {
        rootDownloadsDirMutex.withLock {
            markRemoval(manga.source)
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val mangaDir = sourceDir.mangaDirs[provider.getMangaDirName(manga.title)] ?: return
            mangaDir.chapterDirs -= chapters
                .flatMap { provider.getValidChapterDirNames(it.name, it.scanlator, it.url) }
                .toSet()
        }

        notifyChanges()
    }

    /**
     * Removes a manga that has been deleted from this cache.
     *
     * @param manga the manga to remove.
     */
    suspend fun removeManga(manga: Manga) {
        removeMangas(listOf(manga))
    }

    /**
     * Removes several deleted manga from this cache, notifying observers once for the batch
     */
    suspend fun removeMangas(mangas: List<Manga>) {
        if (mangas.isEmpty()) return
        rootDownloadsDirMutex.withLock {
            mangas.forEach { manga ->
                markRemoval(manga.source)
                val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return@forEach
                val mangaDirName = provider.getMangaDirName(manga.title)
                if (sourceDir.mangaDirs.containsKey(mangaDirName)) {
                    sourceDir.mangaDirs -= mangaDirName
                }
            }
        }

        notifyChanges()
    }

    /**
     * Renames a manga in this cache.
     *
     * @param manga the manga being renamed.
     * @param mangaUniFile the manga's new directory.
     * @param newTitle the manga's new title.
     */
    suspend fun renameManga(manga: Manga, mangaUniFile: UniFile, newTitle: String) {
        rootDownloadsDirMutex.withLock {
            markRemoval(manga.source)
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val oldMangaDirName = provider.getMangaDirName(manga.title)
            var oldChapterDirs: Set<String>? = null
            // Save the old name's cached chapter dirs
            if (sourceDir.mangaDirs.containsKey(oldMangaDirName)) {
                oldChapterDirs = sourceDir.mangaDirs[oldMangaDirName]?.chapterDirs
                sourceDir.mangaDirs -= oldMangaDirName
            }

            // Retrieve/create the cached manga directory for new name
            val newMangaDirName = provider.getMangaDirName(newTitle)
            var mangaDir = sourceDir.mangaDirs[newMangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += newMangaDirName to mangaDir
            }

            // Add the old chapters to new name's cache
            if (!oldChapterDirs.isNullOrEmpty()) {
                mangaDir.chapterDirs += oldChapterDirs
            }
        }

        notifyChanges()
    }

    suspend fun removeSource(source: Source) {
        rootDownloadsDirMutex.withLock {
            markRemoval(source.id)
            rootDownloadsDir.sourceDirs -= source.id
        }

        notifyChanges()
    }

    private fun markRemoval(sourceId: Long) {
        removalCounts[sourceId] = (removalCounts[sourceId] ?: 0) + 1
    }

    fun invalidateCache() {
        val jobToCancel = synchronized(this) {
            generation++
            lastRenew = 0L
            updateDiskCacheJob?.cancel()
            diskCacheFile.delete()
            renewalJob.also { renewalJob = null }
        }
        scope.launch(Dispatchers.IO) {
            jobToCancel?.cancelAndJoin()
            renewCache()
        }
    }

    /**
     * Renews the downloads cache.
     */
    private fun renewCache() {
        if (!synchronized(this) { launchRenewal() }) return

        // Mainly to notify the indexing notifier UI
        notifyChanges()
    }

    private fun launchRenewal(): Boolean {
        // Avoid renewing cache if in the process nor too often
        if (lastRenew + renewInterval >= System.currentTimeMillis() || renewalJob?.isActive == true) {
            return false
        }

        val launchGeneration = generation
        renewalJob = scope.launch(Dispatchers.IO) {
            // Reading the disk index afterwards would replace this scan
            initJob.join()
            if (lastRenew + renewInterval >= System.currentTimeMillis()) return@launch
            val startGeneration = generation

            if (lastRenew == 0L) {
                _isInitializing.emit(true)
            }

            val sources = withTimeoutOrNull(30.seconds) { getSources() } ?: currentSources()

            // A stored stub can share its name with an installed source, so a folder can belong to several ids
            val sourceIdsByDirName = sources.groupBy({ provider.getSourceDirName(it).lowercase() }, { it.id })

            rootDownloadsDirMutex.withLock {
                val updatedRootDir = RootDirectory(storageManager.getDownloadsDirectory(), scanComplete = true)

                updatedRootDir.sourceDirs = findSourceDirs(updatedRootDir.dir, sourceIdsByDirName)

                updatedRootDir.sourceDirs.values.distinct()
                    .map { sourceDir -> async { scanSourceDir(sourceDir) } }
                    .awaitAll()

                updatedRootDir.checkedSourceDirs = checkedDirs(sources)
                publishIfCurrent(startGeneration) { rootDownloadsDir = updatedRootDir }
            }

            _isInitializing.emit(false)
            // Sources indexed after the snapshot above were dropped by this publish
            scope.launch(Dispatchers.IO) { indexNewSourcesSafely(waitForSources = false) }
        }.also {
            it.invokeOnCompletion(onCancelling = true) { exception ->
                if (exception != null && exception !is CancellationException) {
                    logcat(LogPriority.ERROR, exception) { "DownloadCache: failed to create cache" }
                    synchronized(this@DownloadCache) {
                        if (generation == launchGeneration) lastRenew = System.currentTimeMillis()
                    }
                }
                notifyChanges()
            }
        }
        return true
    }

    private inline fun publishIfCurrent(startGeneration: Int, publish: () -> Unit) {
        synchronized(this) {
            if (generation != startGeneration) return
            publish()
            rootGeneration = startGeneration
            lastRenew = System.currentTimeMillis()
        }
    }

    // A nameless stub has no folder name, so its real source still needs a scan
    private fun checkedDirs(sources: List<Source>): Map<Long, String> =
        sources.filterNot { it is StubSource && it.isInvalid }.associate { it.id to dirKey(it) }

    private fun dirKey(source: Source): String = provider.getSourceDirName(source).lowercase()

    private suspend fun indexNewSourcesSafely(waitForSources: Boolean = true): Boolean {
        return try {
            indexNewSources(waitForSources)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "DownloadCache: failed to index new sources" }
            false
        }
    }

    private suspend fun indexNewSources(waitForSources: Boolean) = indexMutex.withLock {
        var wait = waitForSources
        while (indexNewSourcesOnce(wait)) wait = false
    }

    private suspend fun indexNewSourcesOnce(waitForSources: Boolean): Boolean {
        initJob.join()
        renewalJob?.join()
        if (lastRenew == 0L) return false

        val sources = if (waitForSources) {
            withTimeoutOrNull(30.seconds) { getSources() } ?: currentSources()
        } else {
            currentSources()
        }
        var removalsAtStart = emptyMap<Long, Int?>()
        var additionsAtStart = emptyMap<Long, Int?>()
        var sharedDirs = emptySet<SourceDirectory>()
        val (root, newSources, newSourceDirs) = rootDownloadsDirMutex.withLock {
            val root = rootDownloadsDir
            // An entry from addChapter alone is not a scan
            val newSources = sources.filter {
                root.checkedSourceDirs[it.id] != dirKey(it) && !(it is StubSource && it.isInvalid)
            }
            if (newSources.isEmpty()) return false
            removalsAtStart = newSources.associate { it.id to removalCounts[it.id] }
            additionsAtStart = newSources.associate { it.id to additionCounts[it.id] }
            val sourceIdsByDirName = newSources.groupBy({ dirKey(it) }, { it.id })
            val newIds = newSources.mapTo(HashSet()) { it.id }

            // A folder another source already indexed is shared with it rather than scanned again
            val indexedByUri = root.sourceDirs.filterKeys { it !in newIds }.values.associateBy { it.dir?.uri }
            sharedDirs = indexedByUri.values.toSet()
            Triple(
                root,
                newSources,
                findSourceDirs(root.dir, sourceIdsByDirName).mapValues { (_, dir) ->
                    indexedByUri[dir.dir?.uri] ?: dir
                },
            )
        }

        coroutineScope {
            newSourceDirs.values.distinct()
                .filter { it !in sharedDirs }
                .map { sourceDir -> async { scanSourceDir(sourceDir) } }
                .awaitAll()
        }

        val (found, retry) = rootDownloadsDirMutex.withLock {
            if (root !== rootDownloadsDir) return true
            val (unchecked, changedDuringScan) = newSources
                .filter { root.checkedSourceDirs[it.id] != dirKey(it) }
                .partition {
                    removalCounts[it.id] == removalsAtStart[it.id] &&
                        (it.id !in root.checkedSourceDirs || additionCounts[it.id] == additionsAtStart[it.id])
                }
            val uncheckedIds = unchecked.mapTo(HashSet()) { it.id }
            val scannedDirs = newSourceDirs.filterKeys { it in uncheckedIds }
            val renamed = unchecked.filter { it.id in root.checkedSourceDirs }.mapTo(HashSet()) { it.id }
            val dropped = renamed.filter { it !in scannedDirs && it in root.sourceDirs }
            root.sourceDirs -= dropped.toSet()
            scannedDirs.forEach { (id, scanned) ->
                val partial = root.sourceDirs[id]
                root.sourceDirs += id to if (partial == null || id in renamed) scanned else partial.mergedWith(scanned)
            }
            root.checkedSourceDirs = root.checkedSourceDirs + checkedDirs(unchecked)
            (scannedDirs.isNotEmpty() || dropped.isNotEmpty()) to changedDuringScan.isNotEmpty()
        }

        if (found) notifyChanges()
        return retry
    }

    private fun findSourceDirs(
        rootDir: UniFile?,
        sourceIdsByDirName: Map<String, List<Long>>,
    ): Map<Long, SourceDirectory> {
        return rootDir?.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.isNullOrBlank() }
            .flatMap { dir ->
                val sourceDir = SourceDirectory(dir)
                sourceIdsByDirName[dir.name!!.lowercase()].orEmpty().map { it to sourceDir }
            }
            .toMap()
    }

    private suspend fun scanSourceDir(sourceDir: SourceDirectory) = coroutineScope {
        val mangaDirs = sourceDir.dir?.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.isNullOrBlank() }
            .associate { it.name!! to MangaDirectory(it) }

        mangaDirs.values
            .map { mangaDir ->
                async(scanDispatcher) {
                    mangaDir.chapterDirs = mangaDir.dir?.listFiles().orEmpty()
                        .mapNotNull {
                            when {
                                // Ignore incomplete downloads
                                it.name?.endsWith(Downloader.TMP_DIR_SUFFIX) == true -> null
                                // Folder of images
                                it.isDirectory -> it.name
                                // CBZ files
                                it.isFile && (it.extension == "cbz" || it.extension == "zip") ->
                                    it.nameWithoutExtension
                                // Anything else is irrelevant
                                else -> null
                            }
                        }
                        .toSet()
                }
            }
            .awaitAll()

        sourceDir.mangaDirs = mangaDirs
    }

    /**
     * Waits until the sources have loaded (the suspend [SourceManager] calls do the waiting).
     */
    private suspend fun getSources(): List<Source> {
        val catalogueSources = sourceManager.getAll().filterIsInstance<CatalogueSource>()
        val catalogueSourceIds = catalogueSources.mapTo(mutableSetOf()) { it.id }
        val offlineStubSources = sourceManager.getStubSources().filterNot { it.id in catalogueSourceIds }
        return catalogueSources + offlineStubSources
    }

    /**
     * Non-waiting snapshot: the sources loaded so far (none before the first emission of
     * [SourceManager.sources]) plus the stored stubs.
     */
    private suspend fun currentSources(): List<Source> {
        val catalogueSources = loadedSources.filterIsInstance<CatalogueSource>()
        val catalogueSourceIds = catalogueSources.mapTo(mutableSetOf()) { it.id }
        val offlineStubSources = stubSourceRepository.subscribeAll().first()
            .filterNot { it.id in catalogueSourceIds }
        return catalogueSources + offlineStubSources
    }

    private fun notifyChanges() {
        _changes.trySend(Unit)
        updateDiskCache()
    }

    private var updateDiskCacheJob: Job? = null
    private val diskWriteMutex = Mutex()
    private fun updateDiskCache() = synchronized(this) {
        updateDiskCacheJob?.cancel()
        updateDiskCacheJob = scope.launch(Dispatchers.IO) {
            delay(1.seconds)
            ensureActive()
            val (bytes, bytesGeneration) = rootDownloadsDirMutex.withLock {
                ProtoBuf.encodeToByteArray(rootDownloadsDir) to rootGeneration
            }
            diskWriteMutex.withLock {
                ensureActive()
                try {
                    val tmpFile = File(diskCacheFile.path + ".tmp")
                    tmpFile.writeBytes(bytes)
                    synchronized(this@DownloadCache) {
                        if (bytesGeneration == generation) tmpFile.renameTo(diskCacheFile) else tmpFile.delete()
                    }
                } catch (e: Throwable) {
                    logcat(
                        priority = LogPriority.ERROR,
                        throwable = e,
                        message = { "Failed to write disk cache file" },
                    )
                }
            }
        }
    }
}

/**
 * Class to store the files under the root downloads directory.
 */
@Serializable
private class RootDirectory(
    @Serializable(with = UniFileAsStringSerializer::class)
    val dir: UniFile?,
    @Volatile
    var sourceDirs: Map<Long, SourceDirectory> = mapOf(),
    // Sources whose folder was looked for, found or not
    var checkedSourceDirs: Map<Long, String> = emptyMap(),
    // Null in legacy caches
    val scanComplete: Boolean? = null,
)

/**
 * Class to store the files under a source directory.
 */
@Serializable
private class SourceDirectory(
    @Serializable(with = UniFileAsStringSerializer::class)
    val dir: UniFile?,
    @Volatile
    var mangaDirs: Map<String, MangaDirectory> = mapOf(),
) {
    fun mergedWith(scanned: SourceDirectory): SourceDirectory {
        val merged = scanned.mangaDirs.toMutableMap()
        mangaDirs.forEach { (name, partial) ->
            val found = merged[name]
            if (found == null) merged[name] = partial else found.chapterDirs += partial.chapterDirs
        }
        return SourceDirectory(scanned.dir ?: dir, merged)
    }
}

/**
 * Class to store the files under a manga directory.
 */
@Serializable
private class MangaDirectory(
    @Serializable(with = UniFileAsStringSerializer::class)
    val dir: UniFile?,
    // Replaced rather than changed in place, so the lock-free lookups always read a consistent set
    @Volatile
    var chapterDirs: Set<String> = emptySet(),
)

private object UniFileAsStringSerializer : KSerializer<UniFile?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UniFile", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UniFile?) {
        return if (value == null) {
            encoder.encodeNull()
        } else {
            encoder.encodeString(value.uri.toString())
        }
    }

    override fun deserialize(decoder: Decoder): UniFile? {
        return if (decoder.decodeNotNullMark()) {
            UniFile.fromUri(Injekt.get<Context>(), decoder.decodeString().toUri())
        } else {
            decoder.decodeNull()
        }
    }
}
