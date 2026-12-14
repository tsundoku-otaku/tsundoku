package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import logcat.logcat

/**
 * Loader used to load pages for a local novel source.
 */
class LocalNovelPageLoader(
    private val chapter: ReaderChapter,
    private val source: Source,
) : PageLoader() {

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        val source = this.source
        val chapter = this.chapter

        // For HttpSource novels, the "page list" is just a single stub page.
        // Calling source.getPageList() would trigger an unnecessary HTTP request.
        val pages = when {
            source is HttpSource && source.isNovelSource -> {
                listOf(Page(0, chapter.chapter.url))
            }
            else -> (source as? CatalogueSource)?.getPageList(chapter.chapter.toSChapter())
                ?: listOf(Page(0, chapter.chapter.url))
        }

        return pages.mapIndexed { index, page ->
            ReaderPage(index, page.url, page.imageUrl).also { readerPage ->
                // If the source already populated page.text (e.g. JsSource.getPageList fetches
                // and stores the chapter HTML), copy it so loadPage() can skip a redundant fetch.
                if (!page.text.isNullOrBlank()) {
                    readerPage.text = page.text
                    readerPage.status = Page.State.Ready
                }
            }
        }
    }
    override suspend fun getPageDataStream(url: String): java.io.InputStream? {
        val sChapter = chapter.chapter.toSChapter()
        return (source as? tachiyomi.source.local.LocalNovelSource)?.getChapterImage(sChapter, url)
    }

    override suspend fun loadPage(page: ReaderPage) = withContext(Dispatchers.IO) {
        // Claim the page so concurrent callers share one fetch instead of each starting their own.
        var attempt: Int? = null
        while (attempt == null) {
            when (val status = page.status) {
                Page.State.Ready -> return@withContext
                Page.State.LoadPage -> {
                    // Another caller's fetch ended; only its cancellation (back to Queue) needs a new attempt.
                    // One that never ends is taken over instead of waited on forever.
                    val next = withTimeoutOrNull(LOAD_WAIT_TIMEOUT_MS) {
                        page.statusFlow.first { it != Page.State.LoadPage }
                    }
                    if (next == null) {
                        attempt = page.takeOverLoad()
                    } else if (next != Page.State.Queue) {
                        return@withContext
                    }
                }
                else -> attempt = page.claimLoad(status)
            }
        }
        val owned: Int = attempt ?: return@withContext
        try {
            if (source.isNovelSource) {
                val text = source.fetchPageText(Page(page.index, page.url, page.imageUrl))
                page.publishIfOwner(owned, Page.State.Ready) { page.text = text }
            } else {
                throw IllegalStateException("Source is not a NovelSource")
            }
        } catch (e: Throwable) {
            if (currentCoroutineContext().isActive) {
                logcat(LogPriority.ERROR) {
                    "LocalNovelPageLoader: Failed to load page for ${chapter.chapter.name}: ${e.javaClass.name}: ${e.message}\n${e.stackTraceToString()}"
                }
            }
            onPageLoadFailed(page, e, owned)
        }
    }
}

private const val LOAD_WAIT_TIMEOUT_MS = 30_000L
