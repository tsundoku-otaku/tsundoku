package eu.kanade.tachiyomi.data.epub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.presentation.reader.settings.CodeSnippet
import eu.kanade.presentation.reader.settings.SnippetJson
import eu.kanade.presentation.reader.settings.categoryGatePasses
import eu.kanade.presentation.reader.settings.decodeCategoriesOrEmpty
import eu.kanade.presentation.reader.settings.inDisplayOrder
import eu.kanade.tachiyomi.data.download.ChapterContentReader
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.narration.copyLimited
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.epub.EpubExportNaming
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.archive.EpubWriter
import mihon.core.archive.epubReader
import mihon.core.archive.narrationAudioFileExtension
import org.jsoup.Jsoup
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.download.service.NovelDownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.model.TranslationLocator
import tachiyomi.domain.translation.model.TranslationMode
import tachiyomi.domain.translation.repository.TranslatedChapterRepository
import tachiyomi.i18n.novel.TDMR
import tachiyomi.source.local.LocalNovelSource
import tachiyomi.source.local.groupChaptersByVolume
import tachiyomi.source.local.io.LocalNovelSourceFileSystem
import tachiyomi.source.local.isLocal
import tachiyomi.source.local.isLocalNovel
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubExportJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val sourceManager: SourceManager = context.appGraph.sourceManager
    private val mangaRepository: MangaRepository = context.appGraph.mangaRepository
    private val getChaptersByMangaId: GetChaptersByMangaId = context.appGraph.getChaptersByMangaId
    private val downloadManager: DownloadManager = context.appGraph.downloadManager
    private val downloadProvider: DownloadProvider = context.appGraph.downloadProvider
    private val networkHelper: NetworkHelper = context.appGraph.networkHelper
    private val translatedChapterRepository: TranslatedChapterRepository = context.appGraph.translatedChapterRepository
    private val downloadPreferences: DownloadPreferences = context.appGraph.downloadPreferences
    private val novelDownloadPreferences: NovelDownloadPreferences = context.appGraph.novelDownloadPreferences
    private val localNovelFileSystem: LocalNovelSourceFileSystem = context.appGraph.localNovelSourceFileSystem
    private val readerPreferences: ReaderPreferences = context.appGraph.readerPreferences

    private val notificationBuilder = context.notificationBuilder(Notifications.CHANNEL_EPUB_EXPORT) {
        setSmallIcon(android.R.drawable.ic_menu_save)
        setContentTitle(context.stringResource(TDMR.strings.epub_export_job_title))
        setContentText(context.stringResource(TDMR.strings.epub_export_job_starting))
        setProgress(0, 0, true)
        setOngoing(true)
        setOnlyAlertOnce(true)
    }

    override suspend fun doWork(): Result {
        val mangaIds = inputData.getLongArray(KEY_MANGA_IDS)?.toList() ?: return Result.failure()
        val uriString = inputData.getString(KEY_OUTPUT_URI) ?: return Result.failure()
        val downloadedOnly = inputData.getBoolean(KEY_DOWNLOADED_ONLY, false)
        val translationMode = TranslationMode.fromKey(
            inputData.getString(KEY_TRANSLATION_MODE) ?: TranslationMode.ORIGINAL.key,
        )
        val includeChapterCount = inputData.getBoolean(KEY_INCLUDE_CHAPTER_COUNT, false)
        val includeChapterRange = inputData.getBoolean(KEY_INCLUDE_CHAPTER_RANGE, false)
        val includeStatus = inputData.getBoolean(KEY_INCLUDE_STATUS, false)
        val joinVolumes = inputData.getBoolean(KEY_JOIN_VOLUMES, true)
        val includeVolumeNumber = inputData.getBoolean(KEY_INCLUDE_VOLUME_NUMBER, false)
        val includeCustomCss = inputData.getBoolean(KEY_INCLUDE_CUSTOM_CSS, false)
        val includeCustomJs = inputData.getBoolean(KEY_INCLUDE_CUSTOM_JS, false)

        logcat(LogPriority.INFO) {
            "EPUB Export starting: ${mangaIds.size} novels, downloadedOnly=$downloadedOnly, " +
                "translationMode=$translationMode, joinVolumes=$joinVolumes, " +
                "includeVolumeNumber=$includeVolumeNumber, includeCustomCss=$includeCustomCss, " +
                "includeCustomJs=$includeCustomJs"
        }

        try {
            setForegroundSafely()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to set foreground service" }
        }

        return withContext(Dispatchers.IO) {
            try {
                performExport(
                    mangaIds = mangaIds,
                    outputUri = uriString.toUri(),
                    downloadedOnly = downloadedOnly,
                    translationMode = translationMode,
                    includeChapterCount = includeChapterCount,
                    includeChapterRange = includeChapterRange,
                    includeStatus = includeStatus,
                    joinVolumes = joinVolumes,
                    includeVolumeNumber = includeVolumeNumber,
                    includeCustomCss = includeCustomCss,
                    includeCustomJs = includeCustomJs,
                )
                Result.success()
            } catch (e: Exception) {
                if (e is CancellationException) {
                    Result.success()
                } else {
                    logcat(LogPriority.ERROR, e) { "EPUB export failed" }
                    showErrorNotification(
                        e.message ?: context.stringResource(TDMR.strings.epub_export_job_error_unknown),
                    )
                    Result.failure()
                }
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_EPUB_EXPORT_PROGRESS,
            notificationBuilder.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private suspend fun performExport(
        mangaIds: List<Long>,
        outputUri: Uri,
        downloadedOnly: Boolean,
        translationMode: TranslationMode,
        includeChapterCount: Boolean,
        includeChapterRange: Boolean,
        includeStatus: Boolean,
        joinVolumes: Boolean,
        includeVolumeNumber: Boolean,
        includeCustomCss: Boolean,
        includeCustomJs: Boolean,
    ) {
        logcat(LogPriority.INFO) {
            "performExport called with ${mangaIds.size} manga IDs, outputUri=$outputUri, translationMode=$translationMode, joinVolumes=$joinVolumes"
        }

        val bundledCss = if (includeCustomCss) collectActiveCustomCss() else null
        val bundledJs = if (includeCustomJs) collectActiveCustomJs() else null

        val mangaList = mangaIds.mapNotNull { mangaRepository.getMangaById(it) }
        if (mangaList.isEmpty()) {
            logcat(LogPriority.ERROR) { "No manga found for IDs: $mangaIds" }
            showErrorNotification(context.stringResource(TDMR.strings.epub_export_job_error_no_novels))
            return
        }

        logcat(LogPriority.INFO) { "Found ${mangaList.size} manga to export" }

        val tempDir = File(context.cacheDir, "epub_export_${System.currentTimeMillis()}")
        tempDir.mkdirs()

        var successCount = 0
        var skippedCount = 0
        var narrationAudioFailures = 0
        val totalCount = mangaList.size
        val deflateLevel = downloadPreferences.epubCompressionLevel.get()

        try {
            for ((index, manga) in mangaList.withIndex()) {
                updateProgress(index + 1, totalCount, manga.title)

                try {
                    val source = resolveExportSource(manga)
                    if (source == null || !source.isNovelSource()) {
                        logcat(LogPriority.WARN) { "${manga.title}: Not a novel source" }
                        skippedCount++
                        continue
                    }

                    val chapters = getChaptersByMangaId.await(manga.id)
                        .sortedBy { it.chapterNumber }

                    if (chapters.isEmpty()) {
                        logcat(LogPriority.WARN) { "${manga.title}: No chapters found" }
                        skippedCount++
                        continue
                    }

                    val chapterContents = mutableListOf<ChapterContent>()
                    val isLocalSource = source.isLocal() || manga.isLocalNovel()
                    val localEpubContexts = mutableMapOf<String, LocalEpubContext>()
                    val localVolumePositions = mutableMapOf<String, Int>()
                    val extractedNarrationAudio = mutableMapOf<NarrationAudioKey, File>()
                    val failedNarrationAudio = mutableSetOf<NarrationAudioKey>()

                    try {
                        for ((chapterIndex, chapter) in chapters.withIndex()) {
                            val isDownloaded = if (isLocalSource) {
                                true
                            } else {
                                downloadManager.isChapterDownloaded(
                                    chapter.name,
                                    chapter.scanlator,
                                    chapter.url,
                                    manga.title,
                                    manga.source,
                                )
                            }

                            val chapterTranslations = if (translationMode != TranslationMode.ORIGINAL) {
                                try {
                                    translatedChapterRepository.getAllTranslationsForChapter(
                                        TranslationLocator(source.toString(), manga.title, chapter.name, chapter.url),
                                    )
                                } catch (e: Exception) {
                                    logcat(LogPriority.WARN, e) {
                                        "Failed to get translations for chapter: ${chapter.name}"
                                    }
                                    emptyList()
                                }
                            } else {
                                emptyList()
                            }
                            val hasTranslation = chapterTranslations.isNotEmpty()
                            val localReference = if (isLocalSource) parseLocalEpubReference(chapter.url) else null
                            val localContext = localReference?.let {
                                getOrCreateLocalEpubContext(it, localEpubContexts)
                            }
                            val localChapterHref = localReference?.chapterHref
                            val localOrderInVolume = localContext?.let { context ->
                                val current = localVolumePositions[context.key] ?: 0
                                localVolumePositions[context.key] = current + 1
                                current
                            }
                            val resolvedLocalChapterHref = if (localContext != null) {
                                findBestTocEntry(localContext.toc, localChapterHref, localOrderInVolume)?.href
                                    ?: localChapterHref
                            } else {
                                null
                            }

                            if (chapterIndex == 0) {
                                logcat(LogPriority.DEBUG) {
                                    "${manga.title} ch ${chapter.name}: isDownloaded=$isDownloaded, hasTranslation=$hasTranslation, localRef=${localReference?.key}"
                                }
                            }

                            // Skip undownloaded chapters if downloadedOnly and no translation available
                            if (downloadedOnly && !isDownloaded && !hasTranslation) {
                                if (chapterIndex < 3) {
                                    logcat(LogPriority.DEBUG) {
                                        "${manga.title} ch ${chapter.name}: skipping - not downloaded and downloadedOnly=true"
                                    }
                                }
                                continue
                            }

                            // Original content
                            var originalContent: String? = null
                            var originalImages: Map<String, ByteArray> = emptyMap()
                            var originalNarration: EpubWriter.Narration? = null
                            if (translationMode != TranslationMode.TRANSLATED && isDownloaded) {
                                if (localContext != null) {
                                    val localExport = readLocalEpubChapterForExport(
                                        localContext = localContext,
                                        chapterHref = resolvedLocalChapterHref,
                                        fallbackOrder = localOrderInVolume,
                                    )
                                    if (localExport != null) {
                                        originalContent = localExport.html
                                        originalImages = localExport.images
                                        originalNarration = extractNarrationForExport(
                                            localContext = localContext,
                                            chapterHref = resolvedLocalChapterHref,
                                            chapterHtml = localExport.html,
                                            audioDir = File(tempDir, "narration-audio"),
                                            extracted = extractedNarrationAudio,
                                            failed = failedNarrationAudio,
                                            onAudioFailed = { narrationAudioFailures++ },
                                        )
                                    } else {
                                        originalContent = readOriginalContent(manga, chapter, source)
                                    }
                                } else {
                                    originalContent = readOriginalContent(manga, chapter, source)
                                }
                                if (!isLocalSource && originalContent != null &&
                                    originalContent.contains("tsundoku-novel-image://")
                                ) {
                                    originalImages = readOriginalImages(manga, chapter, source)
                                }
                            }

                            // Translated content
                            var translatedContent: String? = null
                            if (translationMode != TranslationMode.ORIGINAL && hasTranslation) {
                                translatedContent = chapterTranslations.firstOrNull()?.translatedContent
                            }

                            val keepLocalOriginalSlot = isLocalSource && isDownloaded

                            val hasUsableContent = when (translationMode) {
                                TranslationMode.ORIGINAL ->
                                    (originalContent != null && originalContent.isNotBlank()) || keepLocalOriginalSlot
                                TranslationMode.TRANSLATED ->
                                    translatedContent != null &&
                                        translatedContent.isNotBlank()
                                TranslationMode.BOTH ->
                                    (originalContent != null && originalContent.isNotBlank()) ||
                                        keepLocalOriginalSlot ||
                                        (translatedContent != null && translatedContent.isNotBlank())
                            }

                            if (hasUsableContent) {
                                chapterContents.add(
                                    ChapterContent(
                                        name = resolveExportChapterTitle(
                                            chapterName = chapter.name,
                                            localContext = localContext,
                                            chapterHref = resolvedLocalChapterHref,
                                            fallbackOrder = localOrderInVolume,
                                        ),
                                        chapterNumber = chapter.chapterNumber,
                                        order = chapterIndex,
                                        originalContent = originalContent?.takeIf { it.isNotBlank() },
                                        translatedContent = translatedContent?.takeIf { it.isNotBlank() },
                                        volumeKey = localContext?.key,
                                        volumeLabel = localContext?.volumeLabel,
                                        volumeNumber = localContext?.volumeNumber,
                                        chapterHref = resolvedLocalChapterHref,
                                        images = originalImages,
                                        narration = originalNarration,
                                    ),
                                )
                            }
                        }

                        if (isLocalSource) {
                            rebuildLocalChapterContentsFromToc(chapterContents, localEpubContexts.values)
                        }
                    } finally {
                        localEpubContexts.values.forEach { localContext ->
                            runCatching { localContext.reader.close() }
                        }
                    }

                    if (chapterContents.isEmpty()) {
                        logcat(LogPriority.WARN) {
                            "${manga.title}: No chapters could be exported (chapters=${chapters.size}, downloadedOnly=$downloadedOnly, translationMode=$translationMode)"
                        }
                        skippedCount++
                        continue
                    }

                    logcat(LogPriority.INFO) {
                        "${manga.title}: Exporting ${chapterContents.size} chapters (mode=$translationMode)"
                    }

                    val volumeUnits = buildVolumeUnits(chapterContents, joinVolumes)
                    if (volumeUnits.isEmpty()) {
                        skippedCount++
                        continue
                    }
                    val splitByVolume = !joinVolumes && volumeUnits.size > 1
                    val joinedVolumeSuffix = if (!splitByVolume) {
                        buildJoinedVolumeSuffix(chapterContents, includeVolumeNumber)
                    } else {
                        null
                    }

                    val statusLabel = EpubExportNaming.mangaStatusLabel(manga.status)

                    // Get cover image
                    val coverImage = readCoverImage(manga.thumbnailUrl)

                    // Create EPUB metadata
                    val metadata = EpubWriter.Metadata(
                        title = manga.title.trim().ifBlank { manga.url },
                        author = manga.author?.trim()?.takeIf { it.isNotBlank() }
                            ?: manga.artist?.trim()?.takeIf { it.isNotBlank() },
                        description = buildMetadataDescription(
                            baseDescription = manga.description,
                            statusLabel = statusLabel,
                            includeStatus = includeStatus,
                        ),
                        language = source.lang.ifBlank { "en" },
                        genres = normalizeGenres(manga.genre),
                        publisher = source.name.takeIf { it.isNotBlank() },
                    )

                    fun writeEpub(
                        filename: String,
                        epubMetadata: EpubWriter.Metadata,
                        outputChapters: List<EpubWriter.Chapter>,
                        cover: ByteArray?,
                    ) {
                        val tempFile = File(tempDir, filename)
                        tempFile.outputStream().use { outputStream ->
                            EpubWriter(deflateLevel).write(
                                outputStream = outputStream,
                                metadata = epubMetadata,
                                chapters = outputChapters,
                                coverImage = cover,
                                customCss = bundledCss,
                                customJs = bundledJs,
                            )
                        }
                    }

                    var writtenFilesForManga = 0

                    for ((unitIndex, volumeUnit) in volumeUnits.withIndex()) {
                        val volumeSuffix = if (splitByVolume) {
                            buildVolumeSuffix(
                                unit = volumeUnit,
                                includeVolumeNumber = includeVolumeNumber,
                                fallbackIndex = unitIndex + 1,
                            )
                        } else {
                            joinedVolumeSuffix
                        }

                        val metadataForUnit = if (!volumeUnit.label.isNullOrBlank() && splitByVolume) {
                            metadata.copy(title = "${metadata.title} - ${volumeUnit.label}")
                        } else {
                            metadata
                        }

                        when (translationMode) {
                            TranslationMode.ORIGINAL -> {
                                val originalSourceChapters = if (isLocalSource) {
                                    volumeUnit.chapters
                                } else {
                                    volumeUnit.chapters.filter { !it.originalContent.isNullOrBlank() }
                                }
                                val originalEpubChapters = originalSourceChapters.map { ch ->
                                    EpubWriter.Chapter(
                                        title = ch.name,
                                        content = ch.originalContent.orEmpty(),
                                        order = ch.order,
                                        images = toEmbeddedImages(ch.images),
                                        narration = ch.narration,
                                    )
                                }

                                if (originalEpubChapters.isNotEmpty()) {
                                    writeEpub(
                                        filename = buildExportFilename(
                                            mangaTitle = manga.title,
                                            chapterContents = originalSourceChapters,
                                            includeChapterCount = includeChapterCount,
                                            includeChapterRange = includeChapterRange,
                                            includeStatus = includeStatus,
                                            statusLabel = statusLabel,
                                            volumeSuffix = volumeSuffix,
                                        ),
                                        epubMetadata = metadataForUnit,
                                        outputChapters = originalEpubChapters,
                                        cover = coverImage,
                                    )
                                    writtenFilesForManga++
                                }
                            }

                            TranslationMode.TRANSLATED -> {
                                val translatedSourceChapters = volumeUnit.chapters
                                    .filter { !it.translatedContent.isNullOrBlank() }
                                val translatedEpubChapters = translatedSourceChapters.map { ch ->
                                    EpubWriter.Chapter(
                                        title = ch.name,
                                        content = ch.translatedContent.orEmpty(),
                                        order = ch.order,
                                    )
                                }

                                if (translatedEpubChapters.isNotEmpty()) {
                                    writeEpub(
                                        filename = buildExportFilename(
                                            mangaTitle = manga.title,
                                            chapterContents = translatedSourceChapters,
                                            includeChapterCount = includeChapterCount,
                                            includeChapterRange = includeChapterRange,
                                            includeStatus = includeStatus,
                                            statusLabel = statusLabel,
                                            volumeSuffix = volumeSuffix,
                                        ),
                                        epubMetadata = metadataForUnit,
                                        outputChapters = translatedEpubChapters,
                                        cover = coverImage,
                                    )
                                    writtenFilesForManga++
                                }
                            }

                            TranslationMode.BOTH -> {
                                val originalSourceChapters = if (isLocalSource) {
                                    volumeUnit.chapters
                                } else {
                                    volumeUnit.chapters.filter { !it.originalContent.isNullOrBlank() }
                                }
                                val originalEpubChapters = originalSourceChapters.map { ch ->
                                    EpubWriter.Chapter(
                                        title = ch.name,
                                        content = ch.originalContent.orEmpty(),
                                        order = ch.order,
                                        images = toEmbeddedImages(ch.images),
                                        narration = ch.narration,
                                    )
                                }
                                if (originalEpubChapters.isNotEmpty()) {
                                    writeEpub(
                                        filename = buildExportFilename(
                                            mangaTitle = manga.title,
                                            chapterContents = originalSourceChapters,
                                            includeChapterCount = includeChapterCount,
                                            includeChapterRange = includeChapterRange,
                                            includeStatus = includeStatus,
                                            statusLabel = statusLabel,
                                            volumeSuffix = volumeSuffix,
                                            translationSuffix = "Original",
                                        ),
                                        epubMetadata = metadataForUnit,
                                        outputChapters = originalEpubChapters,
                                        cover = coverImage,
                                    )
                                    writtenFilesForManga++
                                }

                                val translatedSourceChapters = volumeUnit.chapters
                                    .filter { !it.translatedContent.isNullOrBlank() }
                                val translatedEpubChapters = translatedSourceChapters.map { ch ->
                                    EpubWriter.Chapter(
                                        title = ch.name,
                                        content = ch.translatedContent.orEmpty(),
                                        order = ch.order,
                                    )
                                }
                                if (translatedEpubChapters.isNotEmpty()) {
                                    val translatedMetadata = metadataForUnit.copy(
                                        title = "${metadataForUnit.title} [Translated]",
                                    )
                                    writeEpub(
                                        filename = buildExportFilename(
                                            mangaTitle = manga.title,
                                            chapterContents = translatedSourceChapters,
                                            includeChapterCount = includeChapterCount,
                                            includeChapterRange = includeChapterRange,
                                            includeStatus = includeStatus,
                                            statusLabel = statusLabel,
                                            volumeSuffix = volumeSuffix,
                                            translationSuffix = "Translated",
                                        ),
                                        epubMetadata = translatedMetadata,
                                        outputChapters = translatedEpubChapters,
                                        cover = coverImage,
                                    )
                                    writtenFilesForManga++
                                }
                            }
                        }
                    }

                    if (writtenFilesForManga > 0) {
                        logcat(LogPriority.INFO) {
                            "Exported ${manga.title}: ${chapterContents.size} chapters into $writtenFilesForManga file(s)"
                        }
                        successCount++
                    } else {
                        logcat(LogPriority.WARN) {
                            "${manga.title}: No EPUB output generated after filtering"
                        }
                        skippedCount++
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to export ${manga.title}" }
                    skippedCount++
                }
            }

            // Write to output
            val tempFiles = tempDir.listFiles()
                ?.filter { it.name.endsWith(".epub") }
                ?.sortedBy { it.name }
                ?: emptyList()

            logcat(LogPriority.INFO) {
                "Export complete: ${tempFiles.size} EPUB files in temp dir, successCount=$successCount, skippedCount=$skippedCount"
            }

            if (tempFiles.isEmpty()) {
                logcat(LogPriority.ERROR) { "No EPUB files were created in temp dir" }
                showErrorNotification(context.stringResource(TDMR.strings.epub_export_job_error_no_files))
                return
            }

            val shouldZipOutput = tempFiles.size > 1 || totalCount > 1 || !joinVolumes
            if (shouldZipOutput) {
                // Create ZIP for multiple files (multiple novels OR both-mode producing two files)
                logcat(LogPriority.INFO) { "Writing ${tempFiles.size} EPUBs to ZIP at $outputUri" }
                context.contentResolver.openOutputStream(outputUri)?.use { outputStream ->
                    ZipOutputStream(outputStream).use { zipOut ->
                        zipOut.setLevel(deflateLevel)
                        tempFiles.forEach { file ->
                            val entry = ZipEntry(file.name)
                            zipOut.putNextEntry(entry)
                            file.inputStream().use { input ->
                                input.copyTo(zipOut)
                            }
                            zipOut.closeEntry()
                        }
                    }
                } ?: run {
                    logcat(LogPriority.ERROR) { "Failed to open output stream for URI: $outputUri" }
                    showErrorNotification(context.stringResource(TDMR.strings.epub_export_job_error_write_output))
                    return
                }
            } else {
                // Single file, copy directly
                logcat(LogPriority.INFO) {
                    "Writing single EPUB to $outputUri (size=${tempFiles.first().length()} bytes)"
                }
                context.contentResolver.openOutputStream(outputUri)?.use { outputStream ->
                    tempFiles.first().inputStream().use { input ->
                        input.copyTo(outputStream)
                    }
                } ?: run {
                    logcat(LogPriority.ERROR) { "Failed to open output stream for URI: $outputUri" }
                    showErrorNotification(context.stringResource(TDMR.strings.epub_export_job_error_write_output))
                    return
                }
            }

            showCompleteNotification(successCount, skippedCount, narrationAudioFailures)
        } finally {
            // Cleanup
            tempDir.deleteRecursively()
        }
    }

    private suspend fun resolveExportSource(manga: Manga): Source? {
        // SourceManager.get waits for extensions to finish loading.
        sourceManager.get(manga.source)?.let { return it }

        if (manga.isLocalNovel()) {
            sourceManager.get(LocalNovelSource.ID)?.let { return it }
        }

        return null
    }

    private data class ChapterContent(
        val name: String,
        val chapterNumber: Double,
        val order: Int,
        val originalContent: String?,
        val translatedContent: String?,
        val volumeKey: String?,
        val volumeLabel: String?,
        val volumeNumber: Int?,
        val chapterHref: String?,
        val images: Map<String, ByteArray> = emptyMap(),
        val narration: EpubWriter.Narration? = null,
    )

    private data class LocalEpubReference(
        val key: String,
        val chapterHref: String?,
    )

    /** One audio entry of one source EPUB; [durationOnly] marks a failed duration probe, not a failed extraction. */
    private data class NarrationAudioKey(val source: String, val href: String, val durationOnly: Boolean = false)

    private data class LocalEpubContext(
        val key: String,
        val volumeLabel: String,
        val volumeNumber: Int?,
        val reader: mihon.core.archive.EpubReader,
        val toc: List<mihon.core.archive.EpubReader.EpubChapter>,
    ) {
        val hasMediaOverlays: Boolean by lazy { runCatching { reader.hasMediaOverlayItems() }.getOrDefault(true) }
    }

    private data class VolumeUnit(
        val key: String,
        val label: String?,
        val number: Int?,
        val chapters: List<ChapterContent>,
    )

    private fun parseLocalEpubReference(chapterUrl: String): LocalEpubReference? {
        val filePath = chapterUrl.substringBefore("#").trim()
        val chapterHref = chapterUrl.substringAfter("#", "").trim().takeIf { it.isNotBlank() }

        val pathParts = filePath.split('/', limit = 2)
        if (pathParts.size != 2) return null

        val novelDirName = pathParts[0].trim()
        val epubFileName = pathParts[1].trim()
        if (
            novelDirName.isBlank() ||
            epubFileName.isBlank() ||
            !epubFileName.endsWith(".epub", ignoreCase = true)
        ) {
            return null
        }

        return LocalEpubReference(
            key = "$novelDirName/$epubFileName",
            chapterHref = chapterHref,
        )
    }

    private fun getOrCreateLocalEpubContext(
        reference: LocalEpubReference,
        cache: MutableMap<String, LocalEpubContext>,
    ): LocalEpubContext? {
        cache[reference.key]?.let { return it }

        val pathParts = reference.key.split('/', limit = 2)
        if (pathParts.size != 2) return null
        val novelDirName = pathParts[0]
        val epubFileName = pathParts[1]

        val baseDir = localNovelFileSystem.getBaseDirectory() ?: return null
        val novelEntry = baseDir.findFile(novelDirName)
            ?: baseDir.listFiles().orEmpty().firstOrNull {
                !it.isDirectory && it.nameWithoutExtension.orEmpty().equals(novelDirName, ignoreCase = true)
            }
            ?: return null
        // A single-file novel's chapters name the file itself as both parts of the key.
        val epubFile = (if (novelEntry.isFile) novelEntry else novelEntry.findFile(epubFileName)) ?: return null

        val reader = runCatching { epubFile.epubReader(context) }
            .onFailure { error ->
                logcat(LogPriority.WARN, error) {
                    "Failed to open local EPUB for export: ${reference.key}"
                }
            }
            .getOrNull() ?: return null

        val toc = runCatching { reader.getNormalizedTableOfContents() }
            .getOrElse {
                logcat(LogPriority.WARN, it) {
                    "Failed to parse TOC for local EPUB: ${reference.key}"
                }
                emptyList()
            }

        val volumeLabel = epubFileName.substringBeforeLast('.', epubFileName)
        val context = LocalEpubContext(
            key = reference.key,
            volumeLabel = volumeLabel,
            volumeNumber = extractVolumeNumber(volumeLabel),
            reader = reader,
            toc = toc,
        )

        cache[reference.key] = context
        return context
    }

    /**
     * Reads a single chapter from a local EPUB into the export pipeline. Returns the body
     * HTML plus the raw bytes of every internal image it references
     */
    private fun readLocalEpubChapterForExport(
        localContext: LocalEpubContext,
        chapterHref: String?,
        fallbackOrder: Int?,
    ): mihon.core.archive.EpubReader.ChapterExportData? {
        val reader = localContext.reader
        val tocEntry = findBestTocEntry(localContext.toc, chapterHref, fallbackOrder)

        val hrefAttempts = buildList {
            chapterHref?.takeIf { it.isNotBlank() }?.let(::add)
            tocEntry?.href?.takeIf { it.isNotBlank() }?.let(::add)
            chapterHref?.substringBefore("#")?.takeIf { it.isNotBlank() }?.let(::add)
            tocEntry?.href?.substringBefore("#")?.takeIf { it.isNotBlank() }?.let(::add)
        }.distinct()

        hrefAttempts.forEach { href ->
            val data = runCatching { reader.extractChapterForExport(href) }
                .getOrNull()
                ?.takeIf { it.html.isNotBlank() }
            if (data != null) return data
        }

        if (chapterHref.isNullOrBlank()) {
            val fallback = runCatching {
                val packagePath = reader.getPackageHref()
                val pages = reader.getPagesFromDocument(reader.getPackageDocument(packagePath))
                val combined = StringBuilder()
                val mergedImages = linkedMapOf<String, ByteArray>()
                pages.forEach { pageHref ->
                    val data = reader.extractChapterForExport(pageHref)
                    if (data.html.isNotBlank()) {
                        if (combined.isNotEmpty()) combined.append("\n\n")
                        combined.append(data.html)
                        data.images.forEach { (id, bytes) -> mergedImages.putIfAbsent(id, bytes) }
                    }
                }
                if (combined.isNotEmpty()) {
                    mihon.core.archive.EpubReader.ChapterExportData(combined.toString(), mergedImages)
                } else {
                    null
                }
            }.getOrNull()

            if (fallback != null) return fallback
        }

        return null
    }

    /** Extracts a local EPUB chapter's overlay audio into [audioDir], deduped across chapters by [extracted]. */
    private fun extractNarrationForExport(
        localContext: LocalEpubContext,
        chapterHref: String?,
        chapterHtml: String,
        audioDir: File,
        extracted: MutableMap<NarrationAudioKey, File>,
        failed: MutableSet<NarrationAudioKey>,
        onAudioFailed: () -> Unit,
    ): EpubWriter.Narration? {
        if (!localContext.hasMediaOverlays) return null
        val entryPath = chapterHref?.substringBefore('#')?.takeIf { it.isNotBlank() } ?: return null
        val overlay = runCatching { localContext.reader.getMediaOverlay(entryPath) }
            .onFailure {
                logcat(LogPriority.WARN, it) { "Failed to read the media overlay of $entryPath" }
                onAudioFailed()
            }
            .getOrNull() ?: return null
        val ids = Jsoup.parseBodyFragment(chapterHtml).getElementsByAttribute("id").mapTo(HashSet()) { it.id() }
        val pars = overlay.pars.filter {
            it.textHref == overlay.documentPath && (it.fragmentId.isEmpty() || it.fragmentId in ids)
        }
        if (pars.isEmpty()) return null

        audioDir.mkdirs()
        val mediaTypes by lazy { localContext.reader.getManifestMediaTypes() }
        val audio = linkedMapOf<String, File>()
        for (href in pars.map { it.audioHref }.distinct()) {
            val cacheKey = NarrationAudioKey(localContext.key, href)
            if (cacheKey in failed) continue
            val file = extracted[cacheKey] ?: runCatching {
                val extension = narrationAudioFileExtension(href, mediaTypes[href]) ?: return@runCatching null
                if (extension.lowercase() !in EpubWriter.EXPORT_AUDIO_EXTENSIONS) return@runCatching null
                val target = File(audioDir, "${extracted.size}.$extension")
                val (entry, input) = localContext.reader.openEntry(href) ?: return@runCatching null
                val expected = entry.size
                runCatching { input.use { target.outputStream().use { out -> it.copyLimited(out) } } }
                    .onFailure { target.delete() }
                    .getOrThrow()
                if (expected >= 0 && target.length() != expected) {
                    target.delete()
                    error("Truncated narration audio $href: ${target.length()} of $expected bytes")
                }
                target
            }.onFailure {
                logcat(LogPriority.WARN, it) { "Failed to extract narration audio $href" }
            }.getOrNull()
            if (file == null) {
                failed += cacheKey
                onAudioFailed()
            }
            if (file != null) {
                extracted[cacheKey] = file
                audio[href] = file
            }
        }
        val durations = audio.mapNotNull { (href, file) -> audioDurationMs(file)?.let { href to it } }.toMap()
        val (keptPars, unresolvedPars) = pars.filter { it.audioHref in audio }
            .partition { it.clipEndMs >= 0 || it.audioHref in durations }
        val keptHrefs = keptPars.mapTo(HashSet()) { it.audioHref }
        unresolvedPars.map { it.audioHref }.distinct().forEach { href ->
            if (failed.add(NarrationAudioKey(localContext.key, href, durationOnly = true))) onAudioFailed()
        }
        audio.keys.retainAll(keptHrefs)
        if (audio.isEmpty()) return null

        return EpubWriter.Narration(
            activeClass = overlay.activeClass,
            playbackActiveClass = overlay.playbackActiveClass,
            pars = keptPars,
            audio = audio,
            audioDurationsMs = durations,
        )
    }

    private fun audioDurationMs(file: File): Long? {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not read narration audio length of ${file.name}" }
            null
        } finally {
            retriever.release()
        }
    }

    private fun resolveExportChapterTitle(
        chapterName: String,
        localContext: LocalEpubContext?,
        chapterHref: String?,
        fallbackOrder: Int?,
    ): String {
        val tocTitle = localContext
            ?.let { findBestTocEntry(it.toc, chapterHref, fallbackOrder)?.title }
            ?.trim()
            .orEmpty()

        if (tocTitle.isNotBlank()) {
            return tocTitle
        }

        if (localContext != null) {
            val strippedName = stripVolumePrefix(chapterName, localContext.volumeLabel)
            if (strippedName.isNotBlank()) {
                return strippedName
            }
        }

        return chapterName.trim().ifBlank { "Chapter" }
    }

    private fun findBestTocEntry(
        toc: List<mihon.core.archive.EpubReader.EpubChapter>,
        chapterHref: String?,
        fallbackOrder: Int?,
    ): mihon.core.archive.EpubReader.EpubChapter? {
        if (!chapterHref.isNullOrBlank()) return findTocEntryForHref(toc, chapterHref)
        return fallbackOrder?.let { order -> toc.getOrNull(order) }
    }

    private fun stripVolumePrefix(chapterName: String, volumeLabel: String): String {
        val trimmedName = chapterName.trim()
        if (trimmedName.isBlank()) return trimmedName

        val prefixPattern = Regex("^${Regex.escape(volumeLabel)}\\s*-\\s*", RegexOption.IGNORE_CASE)
        val stripped = trimmedName.replace(prefixPattern, "")
        return stripped.ifBlank { trimmedName }
    }

    private fun findTocEntryForHref(
        toc: List<mihon.core.archive.EpubReader.EpubChapter>,
        chapterHref: String?,
    ): mihon.core.archive.EpubReader.EpubChapter? {
        if (chapterHref.isNullOrBlank() || toc.isEmpty()) return null

        val targetPath = normalizeHrefPath(chapterHref.substringBefore("#"))
        val targetFragment = normalizeHrefFragment(chapterHref.substringAfter("#", ""))

        return toc.firstOrNull { tocEntry ->
            val tocPath = normalizeHrefPath(tocEntry.href.substringBefore("#"))
            val tocFragment = normalizeHrefFragment(tocEntry.href.substringAfter("#", ""))
            tocPath == targetPath &&
                (targetFragment.isBlank() || tocFragment == targetFragment)
        } ?: toc.firstOrNull { tocEntry ->
            normalizeHrefPath(tocEntry.href.substringBefore("#")) == targetPath
        }
    }

    private fun normalizeHrefPath(path: String): String {
        val cleaned = decodeUrlComponent(path.trim())
            .replace('\\', '/')
            .removePrefix("./")
        return cleaned.lowercase()
    }

    private fun normalizeHrefFragment(fragment: String): String {
        return decodeUrlComponent(fragment.trim().removePrefix("#")).lowercase()
    }

    private fun decodeUrlComponent(value: String): String {
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    private fun extractVolumeNumber(volumeLabel: String): Int? {
        val patterns = listOf(
            Regex("(?i)\\bvol(?:ume)?\\.?\\s*(\\d{1,4})\\b"),
            Regex("(?i)\\bv\\.?\\s*(\\d{1,4})\\b"),
        )

        for (pattern in patterns) {
            val number = pattern.find(volumeLabel)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()
            if (number != null) {
                return number
            }
        }

        return null
    }

    private fun buildVolumeUnits(
        chapterContents: List<ChapterContent>,
        joinVolumes: Boolean,
    ): List<VolumeUnit> {
        val sortedContents = chapterContents.sortedBy { it.order }
        if (sortedContents.isEmpty()) return emptyList()

        if (joinVolumes) {
            val first = sortedContents.first()
            return listOf(
                VolumeUnit(
                    key = first.volumeKey ?: "all",
                    label = first.volumeLabel,
                    number = first.volumeNumber,
                    chapters = sortedContents,
                ),
            )
        }

        val groupedByVolume = linkedMapOf<String, MutableList<ChapterContent>>()
        sortedContents.forEach { chapter ->
            val key = chapter.volumeKey ?: "__default__"
            groupedByVolume.getOrPut(key) { mutableListOf() }.add(chapter)
        }

        if (groupedByVolume.size <= 1) {
            val first = sortedContents.first()
            return listOf(
                VolumeUnit(
                    key = first.volumeKey ?: "all",
                    label = first.volumeLabel,
                    number = first.volumeNumber,
                    chapters = sortedContents,
                ),
            )
        }

        return groupedByVolume.map { (key, groupedChapters) ->
            val first = groupedChapters.first()
            VolumeUnit(
                key = key,
                label = first.volumeLabel,
                number = first.volumeNumber,
                chapters = groupedChapters,
            )
        }
    }

    private fun buildVolumeSuffix(
        unit: VolumeUnit,
        includeVolumeNumber: Boolean,
        fallbackIndex: Int,
    ): String {
        if (includeVolumeNumber && unit.number != null) {
            return "v${unit.number}"
        }

        return unit.label?.trim()?.takeIf { it.isNotBlank() } ?: "vol$fallbackIndex"
    }

    private fun buildJoinedVolumeSuffix(
        chapterContents: List<ChapterContent>,
        includeVolumeNumber: Boolean,
    ): String? {
        if (!includeVolumeNumber) {
            return null
        }

        val volumeCount = chapterContents
            .mapNotNull { it.volumeKey }
            .distinct()
            .size

        if (volumeCount > 1) {
            return "${volumeCount}vol"
        }

        val volumeNumbers = chapterContents
            .mapNotNull { it.volumeNumber }
            .distinct()
            .sorted()

        if (volumeNumbers.isNotEmpty()) {
            return if (volumeNumbers.size == 1) {
                "v${volumeNumbers.first()}"
            } else {
                "v${volumeNumbers.first()}-${volumeNumbers.last()}"
            }
        }

        return null
    }

    private fun rebuildLocalChapterContentsFromToc(
        chapterContents: MutableList<ChapterContent>,
        localContexts: Collection<LocalEpubContext>,
    ) {
        if (chapterContents.isEmpty() || localContexts.isEmpty()) return

        val knownVolumeKeys = localContexts.mapTo(hashSetOf()) { it.key }
        val regrouped = groupChaptersByVolume(
            chapters = chapterContents.toList(),
            volumeKeyOf = { chapter ->
                chapter.volumeKey?.takeIf { it in knownVolumeKeys }
            },
            orderOf = { it.order },
            withOrder = { chapter, newOrder -> chapter.copy(order = newOrder) },
        )

        if (regrouped == chapterContents) return

        chapterContents.clear()
        chapterContents.addAll(regrouped)
    }

    private fun buildExportFilename(
        mangaTitle: String,
        chapterContents: List<ChapterContent>,
        includeChapterCount: Boolean,
        includeChapterRange: Boolean,
        includeStatus: Boolean,
        statusLabel: String?,
        volumeSuffix: String? = null,
        translationSuffix: String? = null,
    ): String {
        val filenameBuilder = StringBuilder(EpubExportNaming.sanitizeFilename(mangaTitle))
        EpubExportNaming.appendChapterCount(
            filenameBuilder = filenameBuilder,
            chapterCount = chapterContents.size,
            includeChapterCount = includeChapterCount,
        )
        EpubExportNaming.appendChapterRange(
            filenameBuilder = filenameBuilder,
            chapterNumbers = chapterContents.map { it.chapterNumber },
            includeChapterRange = includeChapterRange,
        )
        EpubExportNaming.appendStatusLabel(
            filenameBuilder = filenameBuilder,
            statusLabel = statusLabel,
            includeStatus = includeStatus,
        )

        volumeSuffix?.takeIf { it.isNotBlank() }?.let {
            filenameBuilder.append(" [${EpubExportNaming.sanitizeFilename(it)}]")
        }

        translationSuffix?.takeIf { it.isNotBlank() }?.let {
            filenameBuilder.append(" [$it]")
        }

        filenameBuilder.append(".epub")
        return filenameBuilder.toString()
    }

    private suspend fun readOriginalImages(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): Map<String, ByteArray> {
        return try {
            ChapterContentReader(context, downloadProvider).readChapterImages(manga, chapter, source)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read images for chapter: ${chapter.name}" }
            emptyMap()
        }
    }

    private fun toEmbeddedImages(images: Map<String, ByteArray>): List<EpubWriter.EmbeddedImage> {
        if (images.isEmpty()) return emptyList()
        val maxSizeKb = novelDownloadPreferences.maxImageSizeKb().get()
        val quality = novelDownloadPreferences.imageCompressionQuality().get()
        return images.map { (id, bytes) ->
            val (mime, ext) = EpubWriter.detectImageType(bytes)
            val finalBytes = if (maxSizeKb > 0 && bytes.size > maxSizeKb * 1024 && mime != "image/gif") {
                compressImageForEpub(bytes, quality, maxSizeKb) ?: bytes
            } else {
                bytes
            }
            val (finalMime, finalExt) = if (finalBytes !== bytes) "image/jpeg" to "jpg" else mime to ext
            EpubWriter.EmbeddedImage(id = id, bytes = finalBytes, mimeType = finalMime, extension = finalExt)
        }
    }

    private fun compressImageForEpub(imageBytes: ByteArray, quality: Int, maxSizeKb: Int): ByteArray? {
        return try {
            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size) ?: return null
            var currentQuality = quality.coerceIn(10, 100)
            var outputBytes: ByteArray
            do {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, currentQuality, out)
                outputBytes = out.toByteArray()
                currentQuality -= 10
            } while (outputBytes.size > maxSizeKb * 1024 && currentQuality >= 10)
            bitmap.recycle()
            outputBytes
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to compress image for EPUB" }
            null
        }
    }

    /**
     * Read original (source) content for a chapter from the download directory or CBZ archive.
     * Delegates to [ChapterContentReader] (DRY fix 2.2).
     */
    private suspend fun readOriginalContent(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): String? {
        return try {
            if (source.isLocal() || manga.isLocalNovel()) {
                return source.fetchPageText(Page(0, chapter.url))
            }

            val reader = ChapterContentReader(context, downloadProvider)
            reader.readDownloadedContent(manga, chapter, source)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read downloaded chapter: ${chapter.name}" }
            null
        }
    }

    private fun normalizeGenres(genres: List<String>?): List<String> {
        val mergedGenres = linkedMapOf<String, String>()
        genres.orEmpty().forEach { genre ->
            val normalizedGenre = genre.trim()
            if (normalizedGenre.isNotBlank()) {
                mergedGenres.putIfAbsent(normalizedGenre.lowercase(), normalizedGenre)
            }
        }
        return mergedGenres.values.toList()
    }

    private fun buildMetadataDescription(
        baseDescription: String?,
        statusLabel: String?,
        includeStatus: Boolean,
    ): String? {
        val sections = mutableListOf<String>()

        baseDescription
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let(sections::add)

        if (includeStatus && !statusLabel.isNullOrBlank()) {
            sections += "Status: $statusLabel"
        }

        return sections.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    private fun readCoverImage(thumbnailUrl: String?): ByteArray? {
        val url = thumbnailUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return null

        return runCatching {
            if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                val request = okhttp3.Request.Builder().url(url).build()
                networkHelper.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    response.body.bytes()
                }
            } else {
                context.contentResolver.openInputStream(url.toUri())?.use { stream -> stream.readBytes() }
            }
        }.getOrNull()
    }

    private fun updateProgress(current: Int, total: Int, title: String) {
        context.notify(
            Notifications.ID_EPUB_EXPORT_PROGRESS,
            notificationBuilder
                .setContentTitle(context.stringResource(TDMR.strings.epub_export_job_title))
                .setContentText(
                    context.stringResource(
                        TDMR.strings.epub_export_job_progress,
                        current,
                        total,
                        title,
                    ),
                )
                .setProgress(total, current, false)
                .build(),
        )
    }

    private fun showCompleteNotification(success: Int, skipped: Int, narrationAudioFailures: Int) {
        context.cancelNotification(Notifications.ID_EPUB_EXPORT_PROGRESS)
        val summary = if (skipped > 0) {
            context.stringResource(TDMR.strings.epub_export_job_complete_with_skipped, success, skipped)
        } else {
            context.stringResource(TDMR.strings.epub_export_job_complete, success)
        }
        val message = if (narrationAudioFailures > 0) {
            summary + "\n" +
                context.stringResource(TDMR.strings.epub_export_narration_audio_missing, narrationAudioFailures)
        } else {
            summary
        }
        context.notify(
            Notifications.ID_EPUB_EXPORT_COMPLETE,
            context.notificationBuilder(Notifications.CHANNEL_EPUB_EXPORT) {
                setSmallIcon(android.R.drawable.ic_menu_save)
                setContentTitle(context.stringResource(TDMR.strings.epub_export_job_complete_title))
                setContentText(summary)
                setStyle(NotificationCompat.BigTextStyle().bigText(message))
                setAutoCancel(true)
            }.build(),
        )
    }

    /**
     * Joins every currently enabled CSS source into a single stylesheet body,
     * separated by `/* @snippet: title */` markers.
     *
     * Returns null when there's nothing to bundle.
     */
    private fun collectActiveCustomCss(): String? {
        val pieces = mutableListOf<String>()

        readerPreferences.novelCustomCss.get()
            .trim()
            .takeIf { it.isNotBlank() }
            ?.let { pieces += "/* @custom-css */\n$it" }

        val cssCategories = decodeCategoriesOrEmpty(readerPreferences.novelCssCategories.get())
        decodeSnippets(readerPreferences.novelCustomCssSnippets.get(), "CSS")
            .inDisplayOrder(cssCategories) { it.categoryId }
            .filter { it.enabled && it.code.isNotBlank() && categoryGatePasses(it.categoryId, cssCategories) }
            .forEach { snippet ->
                pieces += "/* @snippet: ${snippet.title.ifBlank { "untitled" }} */\n${snippet.code}"
            }

        return pieces.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    /**
     * Joins every currently enabled JS source
     * into a single script body.
     *
     * Returns null when nothing is enabled.
     */
    private fun collectActiveCustomJs(): String? {
        val pieces = mutableListOf<String>()

        readerPreferences.novelCustomJs.get()
            .trim()
            .takeIf { it.isNotBlank() }
            ?.let { pieces += wrapJsPiece(title = "custom-js", code = it) }

        val jsCategories = decodeCategoriesOrEmpty(readerPreferences.novelJsCategories.get())
        decodeSnippets(readerPreferences.novelCustomJsSnippets.get(), "JS")
            .inDisplayOrder(jsCategories) { it.categoryId }
            .filter { it.enabled && it.code.isNotBlank() && categoryGatePasses(it.categoryId, jsCategories) }
            .forEach { snippet ->
                pieces += wrapJsPiece(
                    title = snippet.title.ifBlank { "untitled" },
                    code = snippet.code,
                )
            }

        return pieces.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    private fun decodeSnippets(json: String, label: String): List<CodeSnippet> {
        return try {
            SnippetJson.decodeFromString<List<CodeSnippet>>(json)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to decode $label snippets for export" }
            emptyList()
        }
    }

    private fun wrapJsPiece(title: String, code: String): String {
        return "/* @snippet: $title */\n(function () {\n  try {\n$code\n  } catch (e) {\n" +
            "    if (typeof console !== 'undefined' && console.error) console.error(e);\n" +
            "  }\n})();"
    }

    private fun showErrorNotification(error: String) {
        context.cancelNotification(Notifications.ID_EPUB_EXPORT_PROGRESS)
        context.notify(
            Notifications.ID_EPUB_EXPORT_COMPLETE,
            context.notificationBuilder(Notifications.CHANNEL_EPUB_EXPORT) {
                setSmallIcon(android.R.drawable.ic_menu_close_clear_cancel)
                setContentTitle(context.stringResource(TDMR.strings.epub_export_job_failed_title))
                setContentText(error)
                setAutoCancel(true)
            }.build(),
        )
    }

    companion object {
        private const val TAG = "EpubExportJob"
        private const val KEY_MANGA_IDS = "manga_ids"
        private const val KEY_OUTPUT_URI = "output_uri"
        private const val KEY_DOWNLOADED_ONLY = "downloaded_only"
        private const val KEY_TRANSLATION_MODE = "translation_mode"
        private const val KEY_INCLUDE_CHAPTER_COUNT = "include_chapter_count"
        private const val KEY_INCLUDE_CHAPTER_RANGE = "include_chapter_range"
        private const val KEY_INCLUDE_STATUS = "include_status"
        private const val KEY_JOIN_VOLUMES = "join_volumes"
        private const val KEY_INCLUDE_VOLUME_NUMBER = "include_volume_number"
        private const val KEY_INCLUDE_CUSTOM_CSS = "include_custom_css"
        private const val KEY_INCLUDE_CUSTOM_JS = "include_custom_js"

        fun start(
            context: Context,
            mangaIds: List<Long>,
            outputUri: Uri,
            downloadedOnly: Boolean = false,
            translationMode: TranslationMode = TranslationMode.ORIGINAL,
            includeChapterCount: Boolean = false,
            includeChapterRange: Boolean = false,
            includeStatus: Boolean = false,
            joinVolumes: Boolean = true,
            includeVolumeNumber: Boolean = false,
            includeCustomCss: Boolean = false,
            includeCustomJs: Boolean = false,
        ) {
            val data = workDataOf(
                KEY_MANGA_IDS to mangaIds.toLongArray(),
                KEY_OUTPUT_URI to outputUri.toString(),
                KEY_DOWNLOADED_ONLY to downloadedOnly,
                KEY_TRANSLATION_MODE to translationMode.key,
                KEY_INCLUDE_CHAPTER_COUNT to includeChapterCount,
                KEY_INCLUDE_CHAPTER_RANGE to includeChapterRange,
                KEY_INCLUDE_STATUS to includeStatus,
                KEY_JOIN_VOLUMES to joinVolumes,
                KEY_INCLUDE_VOLUME_NUMBER to includeVolumeNumber,
                KEY_INCLUDE_CUSTOM_CSS to includeCustomCss,
                KEY_INCLUDE_CUSTOM_JS to includeCustomJs,
            )

            context.notify(
                Notifications.ID_EPUB_EXPORT_PROGRESS,
                context.notificationBuilder(Notifications.CHANNEL_EPUB_EXPORT) {
                    setSmallIcon(android.R.drawable.ic_menu_save)
                    setContentTitle(context.stringResource(TDMR.strings.epub_export_job_title))
                    setContentText(context.stringResource(TDMR.strings.epub_export_job_starting))
                    setProgress(0, 0, true)
                    setOngoing(true)
                    setOnlyAlertOnce(true)
                }.build(),
            )

            val request = OneTimeWorkRequestBuilder<EpubExportJob>()
                .addTag(TAG)
                .setInputData(data)
                .build()

            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
