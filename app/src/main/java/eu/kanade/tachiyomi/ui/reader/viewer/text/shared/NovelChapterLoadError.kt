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
     * Whether the chapter's error is already [shown], or will be by the running load of [loadingPage].
     * Loading again would refetch, as the loader re-queues a page in Error. A retry has new pages, so it still loads.
     */
    fun isHandled(chapter: ReaderChapter, shown: Throwable?, loadingPage: ReaderPage?): Boolean {
        val error = of(chapter) ?: return false
        if (error === shown) return true
        return loadingPage != null && chapter.state !is ReaderChapter.State.Error &&
            loadingPage === chapter.pages?.firstOrNull()
    }
}
