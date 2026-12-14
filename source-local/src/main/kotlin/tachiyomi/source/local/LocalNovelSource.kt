package tachiyomi.source.local

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import logcat.LogPriority
import mihon.core.archive.EpubReader
import mihon.core.archive.MediaOverlay
import mihon.core.archive.archiveFingerprint
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import mihon.core.archive.isSupportedNarrationAudio
import nl.adaptivity.xmlutil.core.AndroidXmlReader
import nl.adaptivity.xmlutil.serialization.XML
import org.jsoup.Jsoup
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.copyFromComicInfo
import tachiyomi.core.metadata.tachiyomi.MangaDetails
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.source.local.filter.OrderBy
import tachiyomi.source.local.image.LocalNovelCoverManager
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalNovelSourceFileSystem
import tachiyomi.source.local.metadata.fillMetadata
import uy.kohesive.injekt.injectLazy
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.days
import tachiyomi.domain.source.model.Source as DomainSource

@Inject
@SingleIn(AppScope::class)
class LocalNovelSource(
    private val context: Context,
    private val fileSystem: LocalNovelSourceFileSystem,
    private val coverManager: LocalNovelCoverManager,
) : CatalogueSource, UnmeteredSource {

    private val json: Json by injectLazy()
    private val xml: XML by injectLazy()

    @Suppress("PrivatePropertyName")
    private val PopularFilters = FilterList(OrderBy.Popular(context))

    @Suppress("PrivatePropertyName")
    private val LatestFilters = FilterList(OrderBy.Latest(context))

    override val name: String = context.stringResource(TDMR.strings.local_novel_source)

    override val id: Long = ID

    override val lang: String = "other"

    override val isNovelSource: Boolean = true

    override fun toString() = name

    override val supportsLatest: Boolean = true

    // Browse related
    override suspend fun getPopularManga(page: Int) = getSearchManga(page, "", PopularFilters)

    override suspend fun getLatestUpdates(page: Int) = getSearchManga(page, "", LatestFilters)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withContext(
        Dispatchers.IO,
    ) {
        val lastModifiedLimit = if (filters === LatestFilters) {
            System.currentTimeMillis() - LATEST_THRESHOLD
        } else {
            0L
        }

        val browsableEntries = getBrowsableEntries()
        // Before the search or "Latest" filter: a record must also learn of the entries this listing leaves out.
        recordListing(browsableEntries)

        var novelEntries = browsableEntries
            .filter {
                val displayTitle = if (it.isDirectory) it.name.orEmpty() else it.nameWithoutExtension.orEmpty()
                if (lastModifiedLimit == 0L && query.isBlank()) {
                    true
                } else if (lastModifiedLimit == 0L) {
                    displayTitle.contains(query, ignoreCase = true)
                } else {
                    it.lastModified() >= lastModifiedLimit
                }
            }

        filters.forEach { filter ->
            when (filter) {
                is OrderBy.Popular -> {
                    novelEntries = if (filter.state!!.ascending) {
                        novelEntries.sortedWith(
                            compareBy(String.CASE_INSENSITIVE_ORDER) {
                                if (it.isDirectory) it.name.orEmpty() else it.nameWithoutExtension.orEmpty()
                            },
                        )
                    } else {
                        novelEntries.sortedWith(
                            compareByDescending(String.CASE_INSENSITIVE_ORDER) {
                                if (it.isDirectory) it.name.orEmpty() else it.nameWithoutExtension.orEmpty()
                            },
                        )
                    }
                }
                is OrderBy.Latest -> {
                    novelEntries = if (filter.state!!.ascending) {
                        novelEntries.sortedBy(UniFile::lastModified)
                    } else {
                        novelEntries.sortedByDescending(UniFile::lastModified)
                    }
                }
                else -> {
                    /* Do nothing */
                }
            }
        }

        val novels = novelEntries
            .map { novelEntry ->
                async {
                    SManga.create().apply {
                        title = if (novelEntry.isDirectory) {
                            novelEntry.name.orEmpty()
                        } else {
                            novelEntry.nameWithoutExtension.orEmpty()
                        }
                        // Keep URL as the exact entry name so both directories and files can resolve.
                        url = novelEntry.name.orEmpty()

                        // Try to find the cover
                        coverManager.find(url)?.let {
                            thumbnail_url = it.uri.toString()
                        }
                    }
                }
            }
            .awaitAll()

        MangasPage(novels, false)
    }

    // Novel details related
    @Suppress("OVERRIDE_DEPRECATION")
    override suspend fun getMangaDetails(manga: SManga): SManga = withContext(Dispatchers.IO) {
        coverManager.find(manga.url)?.let {
            manga.thumbnail_url = it.uri.toString()
        }

        // Augment novel details based on metadata files
        try {
            val novelEntry = resolveNovelEntry(manga.url) ?: error("${manga.url} is not a valid local novel entry")
            if (novelEntry.isDirectory) {
                val novelDirFiles = novelEntry.listFiles().orEmpty()

                val comicInfoFile = novelDirFiles
                    .firstOrNull { it.name == COMIC_INFO_FILE }
                val legacyJsonDetailsFile = novelDirFiles
                    .firstOrNull { it.extension == "json" }

                when {
                    // Top level ComicInfo.xml
                    comicInfoFile != null -> {
                        setNovelDetailsFromComicInfoFile(comicInfoFile.openInputStream(), manga)
                    }

                    // Old custom JSON format
                    legacyJsonDetailsFile != null -> {
                        json.decodeFromStream<MangaDetails>(legacyJsonDetailsFile.openInputStream()).run {
                            title?.let { manga.title = it }
                            author?.let { manga.author = it }
                            artist?.let { manga.artist = it }
                            description?.let { manga.description = it }
                            genre?.let { manga.genre = it.joinToString() }
                            status?.let { manga.status = it }
                        }
                    }
                }
            } else if (novelEntry.extension.equals("epub", true)) {
                novelEntry.epubReader(context).use { epub ->
                    val chapter = SChapter.create().apply {
                        name = novelEntry.nameWithoutExtension.orEmpty()
                    }
                    epub.fillMetadata(manga, chapter)
                    if (manga.title.isBlank()) {
                        manga.title = chapter.name
                    }
                }
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Error setting novel details from local metadata for ${manga.title}" }
        }

        return@withContext manga
    }

    private fun parseComicInfo(stream: InputStream): ComicInfo {
        return AndroidXmlReader(stream, StandardCharsets.UTF_8.name()).use {
            xml.decodeFromReader<ComicInfo>(it)
        }
    }

    private fun setNovelDetailsFromComicInfoFile(stream: InputStream, manga: SManga) {
        manga.copyFromComicInfo(parseComicInfo(stream))
    }

    private fun setChapterDetailsFromComicInfoFile(stream: InputStream, chapter: SChapter) {
        val comicInfo = parseComicInfo(stream)

        comicInfo.title?.let { chapter.name = it.value }
        comicInfo.number?.value?.toFloatOrNull()?.let { chapter.chapter_number = it }
        comicInfo.translator?.let { chapter.scanlator = it.value }
    }

    // Chapters
    @Suppress("OVERRIDE_DEPRECATION")
    override suspend fun getChapterList(manga: SManga): List<SChapter> = withContext(Dispatchers.IO) {
        val allChapters = mutableListOf<SChapter>()

        val novelEntry = resolveNovelEntry(manga.url)
            ?: return@withContext emptyList()

        val chapterFiles = if (novelEntry.isDirectory) {
            fileSystem.getFilesInNovelDirectory(manga.url)
                .filterNot { it.name.orEmpty().startsWith('.') }
                .filter { isChapterSupported(it) }
                .sortedWith { f1, f2 ->
                    f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(f2.name.orEmpty())
                }
        } else {
            listOf(novelEntry)
        }

        val isSingleFileNovel = !novelEntry.isDirectory

        val hasMultipleEpubFiles = chapterFiles.count { it.extension.equals("epub", true) } > 1

        var runningChapterNumber = 0f
        chapterFiles.forEach { chapterFile ->
            val countBefore = allChapters.size

            if (chapterFile.extension.equals("epub", true)) {
                try {
                    chapterFile.epubReader(context).use { epub ->
                        extractCoverFromOpenEpub(epub, manga, force = false)

                        val tocChapters = epub.getNormalizedTableOfContents()
                        val spinePageHrefs = epub.getSpinePageHrefs()
                        if (tocChapters.isNotEmpty() || spinePageHrefs.isNotEmpty()) {
                            allChapters.addAll(
                                buildEpubChaptersFromToc(
                                    mangaUrl = manga.url,
                                    chapterFileName = chapterFile.name,
                                    chapterFileNameWithoutExtension = chapterFile.nameWithoutExtension.orEmpty(),
                                    chapterLastModified = chapterFile.lastModified(),
                                    tocChapters = tocChapters,
                                    spinePageHrefs = spinePageHrefs,
                                    hasMultipleEpubFiles = hasMultipleEpubFiles,
                                    chapterNumberOffset = if (hasMultipleEpubFiles) runningChapterNumber else 0f,
                                ),
                            )
                            return@use
                        }

                        allChapters.add(
                            SChapter.create().apply {
                                url = "${manga.url}/${chapterFile.name}"
                                name = chapterFile.nameWithoutExtension.orEmpty()
                                date_upload = chapterFile.lastModified()
                                chapter_number = if (hasMultipleEpubFiles) {
                                    runningChapterNumber + 1f
                                } else {
                                    ChapterRecognition
                                        .parseChapterNumber(manga.title, this.name, this.chapter_number.toDouble())
                                        .toFloat()
                                }
                                epub.fillMetadata(manga, this)
                            },
                        )
                    }
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Error reading epub for ${chapterFile.name}" }
                    val fallback = createSimpleChapter(manga, chapterFile)
                    if (hasMultipleEpubFiles) {
                        fallback.chapter_number = runningChapterNumber + 1f
                    }
                    allChapters.add(fallback)
                }
            } else {
                val simple = createSimpleChapter(manga, chapterFile)
                if (hasMultipleEpubFiles) {
                    simple.chapter_number = runningChapterNumber + 1f
                }
                allChapters.add(simple)
            }

            if (hasMultipleEpubFiles) {
                runningChapterNumber += (allChapters.size - countBefore).toFloat()
            }
        }

        allChapters.sortedWith { c1, c2 ->
            when {
                c1.chapter_number != c2.chapter_number -> c2.chapter_number.compareTo(c1.chapter_number)
                else -> c2.name.compareToCaseInsensitiveNaturalOrder(c1.name)
            }
        }
    }

    suspend fun refreshCover(manga: SManga): String? = withContext(Dispatchers.IO) {
        val novelEntry = resolveNovelEntry(manga.url) ?: return@withContext null
        val epubFile = when {
            novelEntry.isDirectory -> fileSystem.getFilesInNovelDirectory(manga.url)
                .firstOrNull { it.extension.equals("epub", true) }
            novelEntry.extension.equals("epub", true) -> novelEntry
            else -> null
        } ?: return@withContext null

        if (!extractCoverFromEpub(epubFile, manga, force = true)) {
            return@withContext null
        }

        coverManager.find(manga.url)?.uri?.toString()
    }

    private fun createSimpleChapter(manga: SManga, chapterFile: UniFile): SChapter {
        return SChapter.create().apply {
            url = "${manga.url}/${chapterFile.name}"
            name = if (chapterFile.isDirectory) {
                chapterFile.name
            } else {
                chapterFile.nameWithoutExtension
            }.orEmpty()
            date_upload = chapterFile.lastModified()
            chapter_number = ChapterRecognition
                .parseChapterNumber(manga.title, this.name, this.chapter_number.toDouble())
                .toFloat()
        }
    }

    private fun isChapterSupported(file: UniFile): Boolean {
        if (file.isDirectory) return true
        val ext = file.extension?.lowercase() ?: return false
        return ext in SUPPORTED_EXTENSIONS
    }

    private fun extractCoverFromEpub(chapterFile: UniFile, manga: SManga, force: Boolean): Boolean {
        return try {
            chapterFile.epubReader(context).use { epub ->
                extractCoverFromOpenEpub(epub, manga, force)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Error extracting cover from ${chapterFile.name}" }
            false
        }
    }

    private fun extractCoverFromOpenEpub(epub: EpubReader, manga: SManga, force: Boolean): Boolean {
        if (!force && coverManager.find(manga.url) != null) return true
        val cover = epub.getCoverImage() ?: return false
        return when {
            cover.startsWith("http://") || cover.startsWith("https://") -> {
                val bytes = downloadCoverBytes(cover) ?: return false
                logcat(LogPriority.INFO) { "LocalNovelSource: Downloaded external cover $cover" }
                coverManager.update(manga, ByteArrayInputStream(bytes))
                true
            }
            else -> {
                val stream = epub.getInputStream(cover) ?: return false
                logcat(LogPriority.INFO) { "LocalNovelSource: Extracted embedded cover $cover" }
                stream.use { coverManager.update(manga, it) }
                true
            }
        }
    }

    private fun downloadCoverBytes(url: String): ByteArray? {
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.inputStream.use { it.readBytes() }
        } catch (_: Exception) {
            null
        }
    }

    // Filters
    override fun getFilterList() = FilterList(OrderBy.Popular(context))

    // Page list - for novels we return a single page with the chapter URL
    override suspend fun getPageList(chapter: SChapter): List<Page> {
        return listOf(Page(0, chapter.url))
    }

    // Novel source - fetch page text
    override suspend fun fetchPageText(page: Page): String = withContext(Dispatchers.IO) {
        try {
            val (filePath, chapterFragment) = splitChapterUrl(page.url)
            val chapterFile = resolveChapterFile(filePath)
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
            readChapterText(chapterFile, chapterFragment) { epubFile, block -> epubFile.epubReader(context).use(block) }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Error fetching page text for ${page.url}" }
            throw e
        }
    }

    /**
     * Opens a reader that returns the same text as [fetchPageText] for many chapters, for whole-novel
     * scans such as chapter search and word count. [fetchPageText] looks the chapter's file up and
     * reopens its EPUB for every chapter; this reader lists each novel directory once and keeps each
     * multi-chapter EPUB open, with its entries indexed, until it is closed.
     *
     * It can be shared between concurrent coroutines. Close it only after every read has returned.
     */
    fun openChapterTextReader(): ChapterTextReader = ChapterTextReader()

    inner class ChapterTextReader internal constructor() : Closeable {
        private val lock = Any()
        private val novelDirFiles = HashMap<String, Map<String, UniFile>>()
        private val chapterFiles = HashMap<String, UniFile?>()
        private val epubs = HashMap<String, EpubReader>()
        private var closed = false

        /** The text of the chapter at [chapterUrl]; throws like [fetchPageText] when it cannot be read. */
        suspend fun read(chapterUrl: String): String = withContext(Dispatchers.IO) {
            try {
                val (filePath, chapterFragment) = splitChapterUrl(chapterUrl)
                val chapterFile = resolve(filePath)
                    ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
                readChapterText(chapterFile, chapterFragment) { epubFile, block ->
                    // Only chapters of a multi-chapter EPUB share their file, so only those keep it open.
                    if (chapterFragment != null) {
                        block(epub(filePath, epubFile))
                    } else {
                        epubFile.epubReader(context).use(block)
                    }
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Error fetching page text for $chapterUrl" }
                throw e
            }
        }

        private fun resolve(filePath: String): UniFile? = synchronized(lock) {
            if (filePath in chapterFiles) return chapterFiles[filePath]
            val file = if (filePath.contains('/')) {
                val (novelDirName, chapterName) = filePath.split('/', limit = 2)
                val files = novelDirFiles.getOrPut(novelDirName) {
                    fileSystem.getBaseDirectory()?.findFile(novelDirName)
                        ?.takeIf { it.isDirectory }
                        ?.listFiles().orEmpty()
                        .mapNotNull { file -> file.name?.let { name -> name to file } }
                        .toMap()
                }
                // Anything the listing does not name exactly goes through the regular lookup.
                files[chapterName] ?: resolveChapterFile(filePath)
            } else {
                resolveChapterFile(filePath)
            }
            chapterFiles[filePath] = file
            file
        }

        private fun epub(filePath: String, file: UniFile): EpubReader = synchronized(lock) {
            check(!closed) { "Chapter text reader is closed" }
            epubs.getOrPut(filePath) {
                // Index the archive once so each chapter opens directly instead of scanning the book.
                val reader = file.archiveReader(context)
                try {
                    EpubReader(reader.apply { indexEntries() })
                } catch (e: Throwable) {
                    reader.close()
                    throw e
                }
            }
        }

        override fun close() {
            val open = synchronized(lock) {
                closed = true
                epubs.values.toList().also { epubs.clear() }
            }
            open.forEach { it.close() }
        }
    }

    /** Splits a chapter URL into its file path and, for multi-chapter EPUBs, the chapter href. */
    private fun splitChapterUrl(url: String): Pair<String, String?> {
        // Check if URL contains a chapter fragment (for multi-chapter EPUBs)
        // Format: novelDir/file.ext#chapterHref or file.ext#chapterHref
        val urlParts = url.split("#", limit = 2)
        return urlParts[0] to urlParts.getOrNull(1)
    }

    /**
     * Reads the text of [chapterFile]. EPUBs are read through [withEpub], which runs the given block on
     * an open reader, so callers decide whether the EPUB is opened per chapter or kept open.
     */
    private fun readChapterText(
        chapterFile: UniFile,
        chapterFragment: String?,
        withEpub: (UniFile, (EpubReader) -> String) -> String,
    ): String = when {
        chapterFile.isDirectory -> {
            // Read all text/html files in the directory
            val textFiles = chapterFile.listFiles()
                ?.filter { isTextFile(it) }
                ?.sortedBy { it.name }
                ?: emptyList()

            if (textFiles.isEmpty()) {
                throw Exception("No text files found in chapter directory")
            }

            textFiles.joinToString("\n\n") { file ->
                val text = file.openInputStream().bufferedReader().readText()
                NovelAssetRewriter.rewrite(text, file.extension.orEmpty(), NovelAssetRewriter::relativeScheme)
            }
        }
        chapterFile.extension.equals("epub", true) -> {
            // Read epub content
            withEpub(chapterFile) { epub ->
                if (chapterFragment != null) {
                    // Multi-chapter EPUB: read specific chapter
                    epub.getChapterContent(chapterFragment)
                } else {
                    // Single chapter EPUB: read all content
                    epub.getTextContent()
                }
            }
        }
        isArchiveSupported(chapterFile) -> {
            // Read text files from archive
            chapterFile.archiveReader(context).use { reader ->
                val textEntries = reader.useEntries { entries ->
                    entries.filter { it.isFile && isTextFileName(it.name) }
                        .sortedBy { it.name }
                        .toList()
                }

                textEntries.joinToString("\n\n") { entry ->
                    val text = reader.getInputStream(entry.name)?.bufferedReader()?.readText() ?: ""
                    val baseDir = entry.name.substringBeforeLast('/', "")
                    val ext = entry.name.substringAfterLast('.', "")
                    NovelAssetRewriter.rewrite(text, ext) { NovelAssetRewriter.archiveScheme(baseDir, it) }
                }
            }
        }
        isTextFile(chapterFile) -> {
            // Direct text file
            val raw = chapterFile.openInputStream().bufferedReader().readText()
            NovelAssetRewriter.rewrite(raw, chapterFile.extension.orEmpty(), NovelAssetRewriter::relativeScheme)
        }
        else -> {
            throw Exception("Unsupported chapter format: ${chapterFile.extension}")
        }
    }

    suspend fun getChapterImage(chapter: SChapter, imagePath: String): java.io.InputStream? = withContext(
        Dispatchers.IO,
    ) {
        try {
            val urlParts = chapter.url.split("#", limit = 2)
            val filePath = urlParts[0]
            val chapterFile = resolveChapterFile(filePath)
                ?: return@withContext null

            when {
                chapterFile.isDirectory -> {
                    resolveRelativeFile(chapterFile, imagePath)?.openInputStream()?.readBytes()?.let {
                        java.io.ByteArrayInputStream(it)
                    }
                }
                chapterFile.extension.equals("epub", true) -> {
                    chapterFile.epubReader(context).use { epub ->
                        epub.getInputStream(imagePath)?.readBytes()?.let { java.io.ByteArrayInputStream(it) }
                    }
                }
                isArchiveSupported(chapterFile) -> {
                    chapterFile.archiveReader(context).use { reader ->
                        reader.getInputStream(imagePath)?.readBytes()?.let { java.io.ByteArrayInputStream(it) }
                    }
                }
                chapterFile.isFile -> {
                    chapterFile.parentFile?.let { resolveRelativeFile(it, imagePath) }
                        ?.openInputStream()?.readBytes()?.let { java.io.ByteArrayInputStream(it) }
                }
                else -> null
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Error fetching image $imagePath for ${chapter.url}" }
            null
        }
    }

    private fun isTextFile(file: UniFile): Boolean {
        val ext = file.extension?.lowercase() ?: return false
        return ext in TEXT_EXTENSIONS
    }

    private fun isTextFileName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in TEXT_EXTENSIONS
    }

    private fun isArchiveSupported(file: UniFile): Boolean {
        return Archive.isSupported(file)
    }

    /** [fingerprint] identifies the EPUB version [overlay] was read from. */
    data class NarrationInfo(val overlay: MediaOverlay, val epubUri: android.net.Uri, val fingerprint: String)

    private val narrationLookupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Media overlay for a chapter of a local EPUB, null when it has none, a failure when it could not be read. */
    suspend fun getNarrationInfo(chapterUrl: String): Result<NarrationInfo?> {
        val lookup = narrationLookupScope.async { runInterruptible { findNarrationInfo(chapterUrl) } }
        val result = try {
            withTimeoutOrNull(NARRATION_LOOKUP_TIMEOUT_MS) {
                try {
                    Result.success(lookup.await())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            } ?: Result.failure(TimeoutException("Narration lookup timed out for $chapterUrl"))
        } finally {
            lookup.cancel()
        }
        return result.onFailure { logcat(LogPriority.WARN, it) { "Narration lookup failed for $chapterUrl" } }
    }

    private fun findNarrationInfo(chapterUrl: String): NarrationInfo? {
        val urlParts = chapterUrl.split("#", limit = 2)
        // A missing file may come back, so the lookup fails instead of caching no narration.
        val file = resolveChapterFile(urlParts[0]) ?: throw IOException("Cannot find ${urlParts[0]}")
        if (!file.extension.equals("epub", true)) return null
        // Without a version the audio could not be matched to this overlay, so the lookup fails.
        val fingerprint = epubFingerprint(file.uri).ifEmpty { throw IOException("Cannot identify ${file.uri}") }
        val info = file.epubReader(context).use { epub ->
            val chapterHref = urlParts.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: epub.getSpinePageHrefs().singleOrNull()
                ?: return@use null
            val entryPath = chapterHref.substringBefore('#').takeIf { it.isNotBlank() } ?: return@use null
            val overlay = epub.getMediaOverlay(entryPath) ?: return@use null
            val entries = epub.entryNames()
            val mediaTypes by lazy { epub.getManifestMediaTypes() }
            var pars = overlay.pars.filter {
                it.textHref == overlay.documentPath && it.audioHref in entries &&
                    isSupportedNarrationAudio(it.audioHref, mediaTypes[it.audioHref])
            }
            if ('#' in chapterHref) {
                // When the file is split into several chapters, only the rendered section is narrated.
                val renderedIds = Jsoup.parse(epub.getChapterContent(chapterHref))
                    .select("[id]").mapTo(HashSet()) { it.id() }
                val sectionPars = pars.filter { it.fragmentId.isEmpty() || it.fragmentId in renderedIds }
                if (sectionPars.size < pars.size) pars = sectionPars
            }
            val firstChapterHref = epub.getNormalizedTableOfContents()
                .firstOrNull { it.href.substringBefore('#').trim() == entryPath }?.href?.trim()
            if ('#' in chapterHref && firstChapterHref != null && firstChapterHref != chapterHref) {
                pars = pars.filter { it.fragmentId.isNotEmpty() }
            }
            overlay.copy(pars = pars)
                .takeIf { it.pars.isNotEmpty() }
                ?.let { NarrationInfo(it, file.uri, fingerprint) }
        }
        // A replacement while the overlay was read could pair it with the other version's audio.
        if (epubFingerprint(file.uri) != fingerprint) {
            throw IOException("${file.uri} changed while its overlay was read")
        }
        return info
    }

    private fun epubFingerprint(uri: android.net.Uri): String = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use(::archiveFingerprint).orEmpty()
    }.getOrDefault("")

    fun getFormat(chapter: SChapter): Format {
        try {
            val filePath = chapter.url.substringBefore('#')
            return resolveChapterFile(filePath)
                ?.let(Format::valueOf)
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
        } catch (e: Format.UnknownFormatException) {
            throw Exception(context.stringResource(MR.strings.local_invalid_format))
        } catch (e: Exception) {
            throw e
        }
    }

    fun getLocalSourceDir(): android.net.Uri? = fileSystem.getBaseDirectory()?.uri

    /**
     * Deletes the folder or single file in the base folder whose name is exactly that of [entry] and whose kind
     * is unchanged. Returns false if no such entry exists or it could not be deleted.
     */
    fun deleteNovelEntry(entry: LocalNovelEntryRef): Boolean =
        findLocalNovelEntryToDelete(
            target = entry,
            entries = fileSystem.getFilesInBaseDirectory(),
            nameOf = { it.name },
            isDirectory = { it.isDirectory },
        )?.delete() == true

    fun findCoverUri(mangaUrl: String): String? =
        coverManager.find(mangaUrl)?.uri?.toString()

    companion object {
        const val ID = 1L // Different from LocalSource ID (0L)
        const val HELP_URL = "https://tsundoku-otaku.github.io/docs/guides/local-source/novels"

        private val LATEST_THRESHOLD = 7.days.inWholeMilliseconds
        private const val NARRATION_LOOKUP_TIMEOUT_MS = 30_000L

        // Shared by every instance: the source manager creates a new one whenever the installed sources change.
        private val listingRecords = CopyOnWriteArraySet<LocalNovelListingRecord>()

        /** Adds every later listing to [record], until it is unregistered. */
        fun registerListingRecord(record: LocalNovelListingRecord) {
            listingRecords.add(record)
        }

        fun unregisterListingRecord(record: LocalNovelListingRecord) {
            listingRecords.remove(record)
        }

        private val SUPPORTED_EXTENSIONS = setOf(
            "txt", "text", // Plain text
            "md", "markdown", // Markdown
            "html", "htm", "xhtml", // HTML
            "epub", // EPUB
            "zip", "cbz", // ZIP archives
            "rar", "cbr", // RAR archives
        )

        private val TEXT_EXTENSIONS = setOf(
            "txt",
            "text",
            "md",
            "markdown",
            "html",
            "htm",
            "xhtml",
        )
    }

    private fun getBrowsableEntries(): List<UniFile> =
        browsableLocalNovelEntries(
            entries = fileSystem.getFilesInBaseDirectory(),
            nameOf = { it.name },
            isDirectory = { it.isDirectory },
            isSupportedFile = ::isChapterSupported,
        )

    private fun recordListing(entries: List<UniFile>) {
        if (listingRecords.isEmpty()) return

        val listed = entries.map { LocalNovelEntryRef(it.name.orEmpty(), it.isDirectory) }
        listingRecords.forEach { it.add(listed) }
    }

    private fun resolveNovelEntry(url: String): UniFile? {
        return resolveLocalNovelEntry(
            url = url,
            entries = fileSystem.getFilesInBaseDirectory(),
            nameOf = { it.name },
            isDirectory = { it.isDirectory },
        )
    }

    private fun resolveChapterFile(filePath: String): UniFile? {
        val base = fileSystem.getBaseDirectory() ?: return null

        return if (filePath.contains('/')) {
            val (novelDirName, chapterName) = filePath.split('/', limit = 2)
            val novelEntry = base.findFile(novelDirName) ?: resolveNovelEntry(novelDirName)
            // A single-file novel's chapters carry the file itself as the chapter name.
            if (novelEntry?.isDirectory == false) novelEntry else novelEntry?.findFile(chapterName)
        } else {
            resolveNovelEntry(filePath)
        }
    }

    private fun resolveRelativeFile(base: UniFile, path: String): UniFile? {
        var current: UniFile? = base
        var depth = 0
        for (segment in path.split('/')) {
            current = when (segment) {
                "", "." -> current
                ".." -> {
                    if (depth == 0) return null
                    depth--
                    current?.parentFile
                }
                else -> {
                    depth++
                    current?.findFile(segment)
                }
            } ?: return null
        }
        return current?.takeIf { it.isFile }
    }
}

fun Manga.isLocalNovel(): Boolean = source == LocalNovelSource.ID

fun DomainSource.isLocalNovel(): Boolean = id == LocalNovelSource.ID
