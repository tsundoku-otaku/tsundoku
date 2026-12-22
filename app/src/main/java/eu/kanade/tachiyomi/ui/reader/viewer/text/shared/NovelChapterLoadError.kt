package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage

object NovelChapterLoadError {

    /** The chapter's page list error, or else its text page's. */
    fun of(chapter: ReaderChapter): Throwable? =
        (chapter.state as? ReaderChapter.State.Error)?.error
            ?: (chapter.pages?.firstOrNull()?.status as? Page.State.Error)?.error

    /**
     * Whether the chapter's error is already [shown], or the viewer's job still watching [loadingPage] will show
     * its outcome: an error it has yet to show, or the end of a fetch that outlived its timeout error.
     * Loading again would refetch, as the loader re-queues a page in Error. A retry has new pages, so it still loads.
     */
    fun isHandled(chapter: ReaderChapter, shown: Throwable?, loadingPage: ReaderPage?): Boolean {
        val error = of(chapter)
        if (error != null && error === shown) return true
        val page = chapter.pages?.firstOrNull()
        if (loadingPage == null || loadingPage !== page || chapter.state is ReaderChapter.State.Error) return false
        return error != null || (shown != null && page.status == Page.State.LoadPage)
    }
}
