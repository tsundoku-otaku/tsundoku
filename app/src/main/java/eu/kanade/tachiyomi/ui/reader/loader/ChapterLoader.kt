package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.jsplugin.JsPluginManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.LocalNovelSource
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val chapterCache: ChapterCache,
    private val appScope: CoroutineScope,
    private val canLoadAhead: () -> Boolean,
    private val manga: Manga,
    private val source: Source,
    private val jsPluginManager: JsPluginManager,
    private val sourceManager: SourceManager,
) {

    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded.
     */
    suspend fun loadChapter(chapter: ReaderChapter, forceFromSource: Boolean = false) {
        if (!forceFromSource && chapterIsReady(chapter)) {
            return
        }

        chapter.state = ReaderChapter.State.Loading
        withContext(Dispatchers.IO) {
            logcat { "Loading pages for ${chapter.chapter.name}${if (forceFromSource) " (from source)" else ""}" }
            try {
                val loader = getPageLoader(chapter, forceFromSource)
                chapter.pageLoader = loader

                val pages = loader.getPages()
                    .onEach { it.chapter = chapter }

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }

                // If the chapter is partially read, set the starting page to the last the user read
                // otherwise use the requested page.
                if (!chapter.chapter.read) {
                    chapter.requestedPage = chapter.chapter.lastPageRead
                }

                chapter.state = ReaderChapter.State.Loaded(pages)
            } catch (e: Throwable) {
                chapter.state = ReaderChapter.State.Error(e)
                throw e
            }
        }
    }

    /**
     * Checks [chapter] to be loaded based on present pages and loader in addition to state.
     */
    private fun chapterIsReady(chapter: ReaderChapter): Boolean {
        return chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private suspend fun getPageLoader(chapter: ReaderChapter, forceFromSource: Boolean = false): PageLoader {
        val dbChapter = chapter.chapter
        val isDownloaded = !forceFromSource && downloadManager.isChapterDownloadedOnDisk(
            dbChapter.name,
            dbChapter.scanlator,
            dbChapter.url,
            manga.title,
            source,
        )
        return when {
            isDownloaded -> DownloadPageLoader(
                chapter,
                manga,
                source,
                downloadManager,
                downloadProvider,
            )
            source is LocalSource -> source.getFormat(chapter.chapter.toSChapter()).let { format ->
                when (format) {
                    is Format.Directory -> DirectoryPageLoader(format.file)
                    is Format.Archive -> ArchivePageLoader(format.file.archiveReader(context))
                    is Format.Epub -> EpubPageLoader(format.file.epubReader(context))
                    is Format.Text, is Format.Html -> error(
                        context.stringResource(MR.strings.loader_not_implemented_error),
                    )
                }
            }
            source is LocalNovelSource -> LocalNovelPageLoader(chapter, source)
            // HttpSource novels (extensions + CustomNovelSource) return a no-fetch page list whose
            // URL their own fetchPageText consumes, so HttpPageLoader loads them (manga too).
            source is HttpSource -> HttpPageLoader(chapter, source, chapterCache, appScope, canLoadAhead)
            // Non-HttpSource novels (JS plugins, etc.). Exclude StubSource: a stub carries the
            // persisted isNovelSource flag but no fetchPageText impl, so it must fall through to
            // the resolution branch below (e.g. after process death before the sources were loaded).
            source.isNovelSource && source !is StubSource -> LocalNovelPageLoader(chapter, source)
            source is StubSource -> {
                // SourceManager.get suspends until the extensions (KT ext + JS plugins) are loaded.
                val resolvedSource = sourceManager.get(source.id)
                if (resolvedSource != null && resolvedSource !is StubSource) {
                    logcat { "ChapterLoader: StubSource ${source.id} resolved → ${resolvedSource.name}" }
                    return when {
                        resolvedSource is HttpSource -> HttpPageLoader(
                            chapter,
                            resolvedSource,
                            chapterCache,
                            appScope,
                            canLoadAhead,
                        )
                        resolvedSource.isNovelSource -> LocalNovelPageLoader(chapter, resolvedSource)
                        else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
                    }
                }

                // Fallback: try JS plugins directly
                val jsSource = jsPluginManager.getSource(source.id)
                    ?: run {
                        withTimeoutOrNull(5000L) {
                            jsPluginManager.jsSources.first { sources ->
                                sources.any { it.id == source.id }
                            }
                        }
                        jsPluginManager.getSource(source.id)
                    }
                if (jsSource != null && jsSource.isNovelSource) {
                    logcat { "ChapterLoader: StubSource ${source.id} resolved via JsPluginManager → ${jsSource.name}" }
                    LocalNovelPageLoader(chapter, jsSource)
                } else if (jsSource is HttpSource) {
                    logcat { "ChapterLoader: StubSource ${source.id} resolved via JsPluginManager → ${jsSource.name}" }
                    HttpPageLoader(chapter, jsSource, chapterCache, appScope, canLoadAhead)
                } else {
                    error(context.stringResource(MR.strings.source_not_installed, source.toString()))
                }
            }
            else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
        }
    }
}
