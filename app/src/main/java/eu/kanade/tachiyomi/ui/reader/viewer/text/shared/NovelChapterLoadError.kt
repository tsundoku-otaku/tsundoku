package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage

object NovelChapterLoadError {

    /** The error [chapter]'s load ended in: its page list failing, or else its text page failing. */
    fun of(chapter: ReaderChapter): Throwable? =
        (chapter.state as? ReaderChapter.State.Error)?.error
            ?: (chapter.pages?.firstOrNull()?.status as? Page.State.Error)?.error

    /**
     * Whether showing [chapter] again has nothing new to show: its error is [shown] on screen already, or its
     * failed page is [loadingPage], whose load is still running and shows the error itself.
     *
     * The view model hands the same chapters back after preloading the next one, which can land before or after
     * the failed load shows its error. Loading the failed page again would fetch it a second time, since the
     * loader re-queues a page left in Error. A retry or reload gets a new loader and pages, so it still loads.
     */
    fun isHandled(chapter: ReaderChapter, shown: Throwable?, loadingPage: ReaderPage?): Boolean {
        val error = of(chapter) ?: return false
        if (error === shown) return true
        return loadingPage != null && chapter.state !is ReaderChapter.State.Error &&
            loadingPage === chapter.pages?.firstOrNull()
    }
}
