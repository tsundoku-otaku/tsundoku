package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.isLocalNovel
import java.io.IOException

/**
 * This class is used to manage chapter downloads in the application. It must be instantiated once
 * and retrieved through dependency injection. You can use this class to queue new chapters or query
 * downloaded chapters.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadManager(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val getCategories: GetCategories,
    private val getManga: GetManga,
    private val getChapter: GetChapter,
    private val sourceManager: SourceManager,
    private val downloadPreferences: DownloadPreferences,
    private val getLibraryManga: GetLibraryManga,
    private val downloader: Downloader,
    private val pendingDeleter: DownloadPendingDeleter,
) {

    init {
        // Keep in-memory library download badges in sync when downloads complete or are deleted
        scope.launch(Dispatchers.IO) {
            statusFlow()
                .filter { it.status == Download.State.DOWNLOADED }
                .collect { download ->
                    getLibraryManga.applyBatchChapterUpdates(
                        mapOf(download.mangaId to { copy(downloadCount = downloadCount + 1) }),
                    )
                }
        }
    }

    val isRunning: Boolean
        get() = downloader.isRunning

    val queueState
        get() = downloader.queueState

    val isDownloaderRunning
        get() = DownloadWorker.isRunningFlow(context)

    /**
     * Starts the download worker, which runs the downloader.
     */
    fun startDownloads() {
        if (downloader.isRunning) return

        DownloadWorker.start(context)
    }

    /**
     * Tells the downloader to pause downloads.
     */
    suspend fun pauseDownloads() {
        downloader.pause()
    }

    /**
     * Novel groups that are individually paused.
     */
    val pausedNovelMangaIds get() = downloader.pausedNovelMangaIds

    /**
     * Pauses downloads for a single novel group.
     */
    fun pauseNovelGroup(mangaId: Long) {
        downloader.pauseNovelGroup(mangaId)
    }

    /**
     * Resumes downloads for a single novel group.
     */
    fun resumeNovelGroup(mangaId: Long) {
        downloader.resumeNovelGroup(mangaId)
    }

    /**
     * Empties the download queue.
     */
    suspend fun clearQueue() {
        downloader.clearQueue()
        downloader.stop()
    }

    /**
     * Returns the download from queue if the chapter is queued for download
     * else it will return null which means that the chapter is not queued for download
     *
     * @param chapterId the chapter to check.
     */
    fun getQueuedDownloadOrNull(chapterId: Long): Download? {
        return queueState.value.find { it.chapterId == chapterId }
    }

    /**
     * Returns the queued downloads by chapter id, for looking up many chapters at once.
     */
    fun getQueuedDownloadsByChapterId(): Map<Long, Download> {
        return queueState.value.associateBy { it.chapterId }
    }

    suspend fun startDownloadNow(chapterId: Long) {
        // If not in queue try to start a new download
        val toAdd = getQueuedDownloadOrNull(chapterId) ?: downloadFromChapterId(chapterId) ?: return
        downloader.updateQueue { queue ->
            val (existing, others) = queue.partition { it.chapterId == chapterId }
            listOf(existing.firstOrNull() ?: toAdd) + others
        }
        startDownloads()
    }

    private suspend fun downloadFromChapterId(chapterId: Long): Download? {
        val chapter = getChapter.await(chapterId) ?: return null
        val manga = getManga.await(chapter.mangaId) ?: return null
        val source = sourceManager.get(manga.source) as? CatalogueSource ?: return null

        return Download.from(manga = manga, chapter = chapter, source = source)
    }

    /**
     * Reorders the download queue.
     *
     * @param downloads the queue in its new order. Downloads that left the queue since are dropped, and ones
     * that joined it are kept at the end.
     */
    suspend fun reorderQueue(downloads: List<Download>) {
        downloader.updateQueue { queue ->
            val queueById = queue.associateBy { it.chapterId }
            val orderedIds = downloads.mapTo(HashSet()) { it.chapterId }
            downloads.mapNotNull { queueById[it.chapterId] } + queue.filter { it.chapterId !in orderedIds }
        }
    }

    /**
     * Tells the downloader to enqueue the given list of chapters.
     *
     * @param manga the manga of the chapters.
     * @param chapters the list of chapters to enqueue.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     * @param bypassRateLimitChapterIds chapter ids that should skip rate limiting entirely, e.g.
     * the immediate-next chapter during reader download-ahead.
     */
    suspend fun downloadChapters(
        manga: Manga,
        chapters: List<Chapter>,
        autoStart: Boolean = true,
        bypassRateLimitChapterIds: Set<Long> = emptySet(),
    ) {
        if (manga.isLocalNovel()) return
        if (downloader.queueChapters(manga, chapters, autoStart, bypassRateLimitChapterIds)) {
            startDownloads()
        }
    }

    /**
     * Tells the downloader to enqueue the given list of downloads at the start of the queue.
     *
     * @param downloads the list of downloads to enqueue.
     */
    suspend fun addDownloadsToStartOfQueue(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        downloader.updateQueue { queue ->
            val chapterIds = downloads.mapTo(HashSet()) { it.chapterId }
            downloads + queue.filter { it.chapterId !in chapterIds }
        }
        startDownloads()
    }

    /**
     * Builds the page list of a downloaded chapter.
     *
     * @param source the source of the chapter.
     * @param manga the manga of the chapter.
     * @param chapter the downloaded chapter.
     * @return the list of pages from the chapter.
     */
    suspend fun buildPageList(source: Source, manga: Manga, chapter: Chapter): List<Page> {
        val chapterDir = provider.findChapterDir(chapter.name, chapter.scanlator, chapter.url, manga.title, source)
        val files = withContext(Dispatchers.IO) {
            chapterDir?.listFiles().orEmpty()
                .filter { file ->
                    val fileName = file.name
                    file.isFile && (
                        fileName.isHtmlContentFileName() ||
                            ImageUtil.isImage(fileName) { file.openInputStream() }
                        )
                }
        }

        if (files.isEmpty()) {
            throw Exception(context.stringResource(MR.strings.page_list_empty_error))
        }

        return files.sortedBy { it.name }
            .mapIndexed { i, file ->
                Page(i, uri = file.uri).apply { status = Page.State.Ready }
            }
    }

    private fun String?.isHtmlContentFileName(): Boolean {
        val name = this?.lowercase() ?: return false
        return name.endsWith(".html") || name.endsWith(".htm") || name.endsWith(".xhtml")
    }

    /**
     * Returns the ids of the downloaded chapters among the given chapters of the manga.
     *
     * @param chapters the chapters to query, all of [manga].
     * @param manga the manga of the chapters.
     */
    fun getDownloadedChapterIds(chapters: List<Chapter>, manga: Manga): Set<Long> {
        return cache.getDownloadedChapterIds(chapters, manga.title, manga.source)
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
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
        return cache.isChapterDownloaded(chapterName, chapterScanlator, chapterUrl, mangaTitle, sourceId)
    }

    /**
     * Returns true if the chapter is present on disk, bypassing the directory cache.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the chapter.
     */
    suspend fun isChapterDownloadedOnDisk(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        source: Source,
    ): Boolean {
        return provider.findChapterDir(chapterName, chapterScanlator, chapterUrl, mangaTitle, source) != null
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getDownloadCount(): Int {
        return cache.getTotalDownloadCount()
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int {
        return cache.getDownloadCount(manga)
    }

    /**
     * Batch fetch download counts for multiple manga.
     * More efficient than calling getDownloadCount() separately for each manga.
     *
     * @param mangaList the list of manga to check.
     * @return a map of manga ID to download count.
     */
    fun getDownloadCounts(mangaList: List<Manga>): Map<Long, Int> {
        return cache.getDownloadCounts(mangaList)
    }

    /** Returns false if the scan did not complete, i.e. a count of zero means nothing. */
    suspend fun awaitDownloadCacheReady(): Boolean = cache.awaitReady()

    fun invalidateDownloadCache() {
        cache.invalidateCache()
    }

    suspend fun cancelQueuedDownloads(downloads: List<Download>) {
        downloader.dequeue(downloads.map { it.toDomainChapter() })
    }

    /**
     * Deletes the directories of a list of downloaded chapters.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    suspend fun deleteChapters(chapters: List<Chapter>, manga: Manga, source: Source) {
        withContext(Dispatchers.IO) {
            val filteredChapters = getChaptersToDelete(chapters, manga)
            if (filteredChapters.isEmpty()) {
                return@withContext
            }

            downloader.dequeue(filteredChapters)

            val (mangaDir, chapterDirs) = provider.findChapterDirs(filteredChapters, manga, source)
            chapterDirs.forEach { it.delete() }
            cache.removeChapters(filteredChapters, manga)
            // Decrement in-memory badge count so library reflects the deletion immediately
            getLibraryManga.applyBatchChapterUpdates(
                mapOf(manga.id to { copy(downloadCount = maxOf(0, downloadCount - filteredChapters.size)) }),
            )

            // Delete manga directory if empty
            if (mangaDir?.listFiles()?.isEmpty() == true) {
                deleteManga(manga, source, removeQueued = false)
            }
        }
    }

    /**
     * Deletes the directory of a downloaded manga.
     *
     * @param manga the manga to delete.
     * @param source the source of the manga.
     * @param removeQueued whether to also remove queued downloads.
     */
    suspend fun deleteManga(manga: Manga, source: Source, removeQueued: Boolean = true) {
        withContext(Dispatchers.IO) {
            deleteMangas(listOf(manga), source, removeQueued)
        }
    }

    /**
     * Deletes the directories of several downloaded manga from the same source. Manga belonging to
     * another source are ignored.
     *
     * @return false if a download folder of [mangas] could not be deleted.
     */
    suspend fun deleteMangas(mangas: List<Manga>, source: Source, removeQueued: Boolean = true): Boolean {
        val (fromSource, otherSources) = mangas.partition { it.source == source.id }
        if (otherSources.isNotEmpty()) {
            logcat(LogPriority.ERROR) {
                "Skipped ${otherSources.size} manga not belonging to source ${source.id}"
            }
        }
        if (fromSource.isEmpty()) return otherSources.isEmpty()
        if (removeQueued) {
            downloader.removeMangasFromQueue(fromSource)
        }
        val sourceDir = provider.findSourceDir(source)
        val dirsByName = sourceDir?.listFiles().orEmpty()
            .mapNotNull { file -> file.name?.let { it to file } }
            .toMap()
        val deleted = fromSource.filter { manga ->
            try {
                val dir = dirsByName[provider.getMangaDirName(manga.title)]
                if (dir != null) dir.delete() else cache.awaitReady() && cache.getDownloadCount(manga) == 0
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to delete download folder for ${manga.title}" }
                false
            }
        }
        cache.removeMangas(deleted)
        if (sourceDir?.listFiles()?.isEmpty() == true) {
            sourceDir.delete()
            cache.removeSource(source)
        }
        return otherSources.isEmpty() && deleted.size == fromSource.size
    }

    /**
     * Adds a list of chapters to be deleted later.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     */
    suspend fun enqueueChaptersToDelete(chapters: List<Chapter>, manga: Manga) {
        pendingDeleter.addChapters(getChaptersToDelete(chapters, manga), manga)
    }

    /**
     * Triggers the execution of the deletion of pending chapters.
     */
    suspend fun deletePendingChapters() {
        val pendingChapters = pendingDeleter.getPendingChapters()
        for ((manga, chapters) in pendingChapters) {
            val source = sourceManager.get(manga.source) ?: continue
            deleteChapters(chapters, manga, source)
        }
    }

    /**
     * Renames source download folder
     *
     * @param oldSource the old source.
     * @param newSource the new source.
     */
    suspend fun renameSource(oldSource: Source, newSource: Source) = withContext(Dispatchers.IO) {
        val oldFolder = provider.findSourceDir(oldSource) ?: return@withContext
        val newName = provider.getSourceDirName(newSource)

        if (oldFolder.name == newName) return@withContext

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
                return@withContext
            }
        }

        if (!oldFolder.renameTo(newName)) {
            logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
        }
    }

    /**
     * Renames manga download folder
     *
     * @param manga the manga
     * @param newTitle the new manga title.
     */
    suspend fun renameManga(manga: Manga, newTitle: String) = withContext(Dispatchers.IO) {
        val source = sourceManager.getOrStub(manga.source)
        val oldFolder = provider.findMangaDir(manga.title, source) ?: return@withContext
        val newName = provider.getMangaDirName(newTitle)

        if (oldFolder.name == newName) return@withContext

        // just to be safe, don't allow downloads for this manga while renaming it
        downloader.removeFromQueue(manga)

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
                return@withContext
            }
        }

        if (oldFolder.renameTo(newName)) {
            cache.renameManga(manga, oldFolder, newTitle)
        } else {
            logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
        }
    }

    /**
     * Moves a manga's downloads from one source folder to another (e.g. on migration). SAF renameTo
     * only renames within the same parent, so this copies the tree then deletes the original. Denies
     * the move if the destination already holds downloads.
     *
     * @param invalidateCache rebuild the download index after the move. Pass false when moving many
     * manga in a row and invalidate once at the end: each rebuild restarts the full SAF scan.
     * @return true if the move succeeded or there was nothing to move.
     */
    suspend fun moveMangaToNewSource(
        manga: Manga,
        oldSource: Source,
        newSource: Source,
        invalidateCache: Boolean = true,
    ): Boolean {
        if (oldSource.id == newSource.id) return true
        val oldFolder = provider.findMangaDir(manga.title, oldSource) ?: return true

        val existingNew = provider.findMangaDir(manga.title, newSource)
        if (existingNew != null && !existingNew.listFiles().isNullOrEmpty()) {
            logcat(LogPriority.WARN) { "Downloads already exist for ${manga.title} under new source; not moving" }
            return false
        }

        downloader.removeFromQueue(manga)
        val destFolder = provider.getMangaDir(manga.title, newSource).getOrElse {
            logcat(LogPriority.ERROR, it) { "Failed to create destination download folder for ${manga.title}" }
            return false
        }
        if (!copyContentsRecursive(oldFolder, destFolder)) {
            // Keep the source (it still holds every chapter) but drop the half-copied destination,
            // otherwise the non-empty-destination guard above would block every future retry.
            logcat(LogPriority.ERROR) { "Copy incomplete moving downloads for ${manga.title}; reverting" }
            deleteRecursive(destFolder)
            if (invalidateCache) cache.invalidateCache()
            return false
        }
        deleteRecursive(oldFolder)
        if (invalidateCache) cache.invalidateCache()
        return true
    }

    /**
     * Whether [source] holds a non-empty download folder for [mangaTitle]. Enumerates the source
     * directory, so prefer [getDownloadCounts] where the cache can answer.
     */
    suspend fun hasDownloadedChapters(mangaTitle: String, source: Source): Boolean {
        val dir = provider.findMangaDir(mangaTitle, source) ?: return false
        return !dir.listFiles().isNullOrEmpty()
    }

    // Returns true only if every child copied; a false result must prevent deleting the source.
    private fun copyContentsRecursive(src: UniFile, dest: UniFile): Boolean {
        var ok = true
        src.listFiles()?.forEach { child ->
            val name = child.name
            if (name == null) {
                ok = false
                return@forEach
            }
            if (child.isDirectory) {
                val destChild = dest.findFile(name)?.takeIf { it.isDirectory } ?: dest.createDirectory(name)
                if (destChild == null || !copyContentsRecursive(child, destChild)) ok = false
            } else {
                val out = dest.createFile(name)
                if (out == null) {
                    ok = false
                } else {
                    try {
                        child.openInputStream().use { input -> out.openOutputStream().use { input.copyTo(it) } }
                    } catch (e: IOException) {
                        logcat(LogPriority.ERROR) { "Failed to copy download '$name': ${e.message}" }
                        ok = false
                    }
                }
            }
        }
        return ok
    }

    private fun deleteRecursive(file: UniFile) {
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursive(it) }
        file.delete()
    }

    /**
     * Renames an already downloaded chapter
     *
     * @param source the source of the manga.
     * @param manga the manga of the chapter.
     * @param oldChapter the existing chapter with the old name.
     * @param newChapter the target chapter with the new name.
     */
    suspend fun renameChapter(source: Source, manga: Manga, oldChapter: Chapter, newChapter: Chapter) =
        withContext(Dispatchers.IO) {
            val oldNames = provider.getValidChapterDirNames(oldChapter.name, oldChapter.scanlator, oldChapter.url)
            val mangaDir = provider.getMangaDir(manga.title, source).getOrElse { e ->
                logcat(LogPriority.ERROR, e) {
                    "Manga download folder doesn't exist. Skipping renaming after source sync"
                }
                return@withContext
            }

            // Assume there's only 1 version of the chapter name formats present
            val oldDownload = oldNames.asSequence()
                .mapNotNull { mangaDir.findFile(it) }
                .firstOrNull() ?: return@withContext

            val newDirName = provider.getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
            var newName = newDirName
            if (oldDownload.isFile && (oldDownload.extension == "cbz" || oldDownload.extension == "zip")) {
                newName += ".${oldDownload.extension}"
            }

            if (oldDownload.name == newName) return@withContext

            if (oldDownload.renameTo(newName)) {
                cache.removeChapter(oldChapter, manga)
                cache.addChapter(newDirName, mangaDir, manga)
            } else {
                logcat(LogPriority.ERROR) { "Could not rename downloaded chapter: ${oldNames.joinToString()}" }
            }
        }

    private suspend fun getChaptersToDelete(chapters: List<Chapter>, manga: Manga): List<Chapter> {
        // Retrieve the categories that are set to exclude from being deleted on read
        val categoriesToExclude = downloadPreferences.removeExcludeCategories.get().map(String::toLong)

        val categoriesForManga = getCategories.await(manga.id)
            .map { it.id }
            .ifEmpty { listOf(0) }
        val filteredCategoryManga = if (categoriesForManga.intersect(categoriesToExclude).isNotEmpty()) {
            chapters.filterNot { it.read }
        } else {
            chapters
        }

        return if (!downloadPreferences.removeBookmarkedChapters.get()) {
            filteredCategoryManga.filterNot { it.bookmark }
        } else {
            filteredCategoryManga
        }
    }

    fun statusFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.statusFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }.asFlow(),
            )
        }

    fun progressFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.progressFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }
                    .asFlow(),
            )
        }
}
