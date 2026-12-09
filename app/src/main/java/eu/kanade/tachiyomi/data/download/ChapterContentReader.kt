package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.core.archive.ArchiveReader
import mihon.core.archive.rewriteResolvedAssetRefs
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalNovelSource
import java.io.Closeable

/**
 * Shared utility for reading text content (HTML / TXT) from downloaded chapters.
 *
 * Both [eu.kanade.tachiyomi.data.translation.TranslationService] and
 * [eu.kanade.tachiyomi.data.epub.EpubExportJob] previously had their own
 * copy of this logic.  This class is the single source of truth.
 *
 * It supports:
 * - Plain directories containing `.html` / `.txt` files
 * - CBZ archives (read via libarchive's [ArchiveReader])
 * - Fallback CBZ lookup in the manga directory when the chapter directory
 *   itself is not found
 */
class ChapterContentReader(
    private val context: Context,
    private val downloadProvider: DownloadProvider,
) {

    // ── Public API ──────────────────────────────────────────────────

    /**
     * Read the text content for [chapter] from its downloaded files.
     *
     * @return the concatenated content, or `null` if nothing was found.
     */
    suspend fun readDownloadedContent(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): String? {
        return try {
            readFromChapterDir(manga, chapter, source)
                ?: readFromMangaDirCbz(manga, chapter, source)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read downloaded chapter: ${chapter.name}" }
            null
        }
    }

    /**
     * Opens a reader for the text of many chapters of [manga], for whole-entry scans such as chapter
     * search and word count. When [readsLocally], each read returns what [source]'s `fetchPageText`
     * returns for the chapter, otherwise what [readDownloadedContent] returns. Reading one chapter at a
     * time looks the entry's storage up again for every chapter (and reopens a local EPUB); this reader
     * does that once for the whole scan.
     *
     * It can be shared between concurrent coroutines. Close it only after every read has returned.
     */
    fun openChapterTextReader(
        manga: Manga,
        source: eu.kanade.tachiyomi.source.Source,
        readsLocally: Boolean,
    ): ChapterTextReader = when {
        readsLocally && source is LocalNovelSource -> {
            val reader = source.openChapterTextReader()
            ChapterTextReader(readChapter = { reader.read(it.url) }, onClose = reader::close)
        }
        readsLocally -> ChapterTextReader(readChapter = { source.fetchPageText(Page(0, it.url)) }, onClose = {})
        else -> {
            val listingLock = Mutex()
            var chapterFiles: Map<String, UniFile>? = null
            ChapterTextReader(readChapter = {
                val files = listingLock.withLock {
                    chapterFiles ?: listMangaDir(manga, source).also { files -> chapterFiles = files }
                }
                readDownloadedContent(manga, it, source, files)
            }, onClose = {})
        }
    }

    /**
     * Reads chapter text for one scan. [close] releases what the reader holds once no read is running:
     * a read still running when it is called finishes first, and later reads are refused.
     */
    class ChapterTextReader internal constructor(
        private val readChapter: suspend (Chapter) -> String?,
        private val onClose: () -> Unit,
    ) : Closeable {
        private val lock = Any()
        private var activeReads = 0
        private var closeRequested = false
        private var closed = false

        /** The text of [chapter], `null` if it has none; throws when a local chapter cannot be read. */
        suspend fun read(chapter: Chapter): String? {
            synchronized(lock) {
                check(!closeRequested) { "Chapter text reader is closed" }
                activeReads++
            }
            try {
                return readChapter(chapter)
            } finally {
                val closeNow = synchronized(lock) {
                    activeReads--
                    (closeRequested && activeReads == 0 && !closed).also { if (it) closed = true }
                }
                if (closeNow) onClose()
            }
        }

        override fun close() {
            val closeNow = synchronized(lock) {
                closeRequested = true
                (activeReads == 0 && !closed).also { if (it) closed = true }
            }
            if (closeNow) onClose()
        }
    }

    /** The files of [manga]'s download directory by name. */
    private suspend fun listMangaDir(manga: Manga, source: eu.kanade.tachiyomi.source.Source): Map<String, UniFile> =
        downloadProvider.findMangaDir(manga.title, source)?.listFiles().orEmpty()
            .mapNotNull { file -> file.name?.let { name -> name to file } }
            .toMap()

    /** [readDownloadedContent] for one chapter, finding its files in a listing of the download directory. */
    private suspend fun readDownloadedContent(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
        mangaDirFiles: Map<String, UniFile>,
    ): String? {
        val chapterDirOrCbz = downloadProvider
            .getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
            .firstNotNullOfOrNull { mangaDirFiles[it] }
        val content = chapterDirOrCbz?.let {
            try {
                readChapterDirOrCbz(it)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to read downloaded chapter: ${chapter.name}" }
                null
            }
        }
        // Anything the listing cannot answer goes through the regular per-chapter lookup.
        return content ?: readDownloadedContent(manga, chapter, source)
    }

    // ── Internals ───────────────────────────────────────────────────

    private suspend fun readFromChapterDir(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): String? {
        val chapterDirOrCbz = downloadProvider.findChapterDir(
            chapter.name,
            chapter.scanlator,
            chapter.url,
            manga.title,
            source,
        ) ?: return null

        return readChapterDirOrCbz(chapterDirOrCbz)
    }

    private fun readChapterDirOrCbz(chapterDirOrCbz: UniFile): String? {
        val isCbz = chapterDirOrCbz.name?.let { it.endsWith(".cbz") || it.endsWith(".zip") } == true

        return if (isCbz) {
            readContentFromCbz(chapterDirOrCbz)
        } else {
            readContentFromDirectory(chapterDirOrCbz)
        }
    }

    /**
     * When `findChapterDir` returns null, fall back to scanning the manga directory
     * for a CBZ whose base name matches the chapter.
     */
    private suspend fun readFromMangaDirCbz(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): String? {
        val mangaDir = downloadProvider.findMangaDir(manga.title, source) ?: return null
        val cbzFiles = mangaDir.listFiles()?.filter {
            it.isFile && (it.name?.endsWith(".cbz") == true || it.name?.endsWith(".zip") == true)
        } ?: return null

        val validNames = downloadProvider.getValidChapterDirNames(
            chapter.name,
            chapter.scanlator,
            chapter.url,
        )

        val matchingCbz = cbzFiles.find { cbz ->
            val base = cbz.name?.substringBeforeLast(".") ?: ""
            validNames.any { it == base }
        } ?: return null

        return readContentFromCbz(matchingCbz)
    }

    // ── Image reading ───────────────────────────────────────────────

    /**
     * Read all embedded images for [chapter] from its downloaded files.
     * Returns a map of filename → bytes, e.g. `"image_0.jpg" → ByteArray`.
     */
    suspend fun readChapterImages(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): Map<String, ByteArray> {
        return try {
            readImagesFromChapterDir(manga, chapter, source)
                ?: readImagesFromMangaDirCbz(manga, chapter, source)
                ?: emptyMap()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read images for chapter: ${chapter.name}" }
            emptyMap()
        }
    }

    private suspend fun readImagesFromChapterDir(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): Map<String, ByteArray>? {
        val chapterDirOrCbz = downloadProvider.findChapterDir(
            chapter.name,
            chapter.scanlator,
            chapter.url,
            manga.title,
            source,
        ) ?: return null

        val isCbz = chapterDirOrCbz.name?.let { it.endsWith(".cbz") || it.endsWith(".zip") } == true
        return if (isCbz) readImagesFromCbz(chapterDirOrCbz) else readImagesFromDirectory(chapterDirOrCbz)
    }

    private suspend fun readImagesFromMangaDirCbz(
        manga: Manga,
        chapter: Chapter,
        source: eu.kanade.tachiyomi.source.Source,
    ): Map<String, ByteArray>? {
        val mangaDir = downloadProvider.findMangaDir(manga.title, source) ?: return null
        val cbzFiles = mangaDir.listFiles()?.filter {
            it.isFile && (it.name?.endsWith(".cbz") == true || it.name?.endsWith(".zip") == true)
        } ?: return null

        val validNames = downloadProvider.getValidChapterDirNames(
            chapter.name,
            chapter.scanlator,
            chapter.url,
        )

        val matchingCbz = cbzFiles.find { cbz ->
            val base = cbz.name?.substringBeforeLast(".") ?: ""
            validNames.any { it == base }
        } ?: return null

        return readImagesFromCbz(matchingCbz)
    }

    private fun readImagesFromDirectory(dir: UniFile): Map<String, ByteArray>? {
        val allFiles = dir.listFiles() ?: return null
        val imageFiles = allFiles.filter { file ->
            file.isFile && IMAGE_EXTENSIONS.any { ext ->
                file.name?.lowercase()?.endsWith(ext) == true
            }
        }
        if (imageFiles.isEmpty()) return null

        return imageFiles.mapNotNull { file ->
            val name = file.name ?: return@mapNotNull null
            val bytes = context.contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
                ?: return@mapNotNull null
            name to bytes
        }.toMap().ifEmpty { null }
    }

    private fun readImagesFromCbz(cbzFile: UniFile): Map<String, ByteArray>? {
        val uri = cbzFile.uri
        return try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            pfd.use { descriptor ->
                ArchiveReader(descriptor).use { reader ->
                    val imageFileNames = mutableListOf<String>()
                    reader.useEntries { seq ->
                        seq.forEach { entry ->
                            val name = entry.name.lowercase()
                            if (entry.isFile && IMAGE_EXTENSIONS.any { name.endsWith(it) }) {
                                imageFileNames.add(entry.name)
                            }
                        }
                    }

                    val result = mutableMapOf<String, ByteArray>()
                    imageFileNames.forEach { fileName ->
                        try {
                            reader.getInputStream(fileName)?.use { stream ->
                                result[fileName.substringAfterLast('/')] = stream.readBytes()
                            }
                        } catch (e: Exception) {
                            logcat(LogPriority.ERROR, e) { "CBZ: failed to read image $fileName" }
                        }
                    }
                    result.ifEmpty { null }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "CBZ: failed to read images from $uri" }
            null
        }
    }

    private fun rewriteAssetRefs(text: String, fileExists: (String) -> Boolean): String =
        rewriteResolvedAssetRefs(text, fileExists)

    companion object {
        private val IMAGE_EXTENSIONS = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".avif")
    }

    // ── File-type readers ───────────────────────────────────────────

    /**
     * Read `.html` / `.txt` files from a plain directory, sorted by name.
     */
    private fun readContentFromDirectory(dir: UniFile): String? {
        val allFiles = dir.listFiles() ?: return null
        val htmlFiles = allFiles.filter {
            it.isFile && it.name?.endsWith(".html") == true
        }.sortedBy { it.name }

        val txtFiles = allFiles.filter {
            it.isFile && it.name?.endsWith(".txt") == true
        }.sortedBy { it.name }

        val files = htmlFiles.ifEmpty { txtFiles }
        if (files.isEmpty()) return null

        val sb = StringBuilder()
        files.forEachIndexed { i, file ->
            val text = context.contentResolver.openInputStream(file.uri)?.use {
                it.bufferedReader().readText()
            } ?: ""
            sb.append(text)
            if (i < files.size - 1) sb.append("\n\n")
        }
        val content = sb.toString()
        return content.ifBlank { null }?.let { rewriteAssetRefs(it) { name -> dir.findFile(name) != null } }
    }

    /**
     * Read `.html` / `.htm` / `.xhtml` / `.txt` entries from a CBZ archive.
     *
     * Uses libarchive's [ArchiveReader] for compatibility with archives
     * created by the download system's ZipWriter.
     */
    fun readContentFromCbz(cbzFile: UniFile): String? {
        val uri = cbzFile.uri
        logcat(LogPriority.DEBUG) { "CBZ: reading from $uri" }
        return try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            pfd.use { descriptor ->
                ArchiveReader(descriptor).use { reader ->
                    // First pass: collect content file names and entry base names.
                    val contentFileNames = mutableListOf<String>()
                    val entryBaseNames = mutableSetOf<String>()
                    reader.useEntries { seq ->
                        seq.forEach { entry ->
                            if (!entry.isFile) return@forEach
                            entryBaseNames.add(entry.name.substringAfterLast('/'))
                            val name = entry.name.lowercase()
                            if (name.endsWith(".html") ||
                                name.endsWith(".htm") ||
                                name.endsWith(".xhtml") ||
                                name.endsWith(".txt")
                            ) {
                                contentFileNames.add(entry.name)
                            }
                        }
                    }

                    // Second pass: read each file
                    val entries = mutableListOf<Pair<String, String>>()
                    contentFileNames.forEach { fileName ->
                        try {
                            reader.getInputStream(fileName)?.use { stream ->
                                entries.add(fileName to stream.bufferedReader().readText())
                            }
                        } catch (e: Exception) {
                            logcat(LogPriority.ERROR, e) { "CBZ: failed to read entry $fileName" }
                        }
                    }

                    // Sort by name and concatenate
                    entries.sortedBy { it.first }
                        .joinToString("\n\n") { it.second }
                        .ifEmpty { null }
                        ?.let { rewriteAssetRefs(it, entryBaseNames::contains) }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "CBZ: failed to read archive $uri" }
            null
        }
    }
}
