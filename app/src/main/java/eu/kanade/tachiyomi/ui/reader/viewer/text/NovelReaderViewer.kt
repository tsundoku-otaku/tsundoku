package eu.kanade.tachiyomi.ui.reader.viewer.text

import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** What the reader screen asks of a novel viewer, whichever renderer backs it. */
interface NovelReaderViewer : Viewer {

    fun flushProgress()
    fun getProgressPercent(): Int
    fun setProgressPercent(percent: Int)
    fun scrollToTop()

    fun toggleAutoScroll()
    fun stopAutoScroll()
    fun isAutoScrollActive(): Boolean

    fun reloadWithTranslation()

    fun searchInChapter(query: String)
    fun findNext()
    fun findPrevious()
    fun clearFind()

    fun getCurrentChapterName(): String?

    /** Text a quote would save: the live selection, or one kept from a selection menu. */
    fun quoteSelectionText(): String?

    /** Paragraph of [quoteSelectionText], when the viewer knows it. */
    fun quoteSelectionParagraphIndex(): Int?

    /** Clears the selection and anything kept from it for a quote. */
    fun clearQuoteSelection()

    // Read aloud, by TTS or by the book's narration, whichever the viewer is using.
    fun startTts()
    fun startTtsFromViewport()
    fun startTtsAt(windowX: Float, windowY: Float)
    fun stopTts()
    fun pauseTts()
    fun resumeTts()
    fun ttsNextParagraph()
    fun ttsPreviousParagraph()
    fun seekTtsToParagraph(paragraphIndex: Int)
    fun isTtsActive(): Boolean
    fun isTtsPaused(): Boolean
    fun isTtsSpeaking(): Boolean
    fun getTtsParagraphProgress(): Pair<Int, Int>
    fun isNarrationAvailable(): Boolean

    /** Switches between TTS and narration, returning whether narration is now preferred. */
    fun toggleNarrationMode(): Boolean

    // Features only some renderers have. The defaults describe a viewer without them.

    /** Whether page-turn input (tap zones, volume keys, bottom-bar arrows) turns a page. */
    fun isPagedModeActive(): Boolean = false

    /** Turns one page; past the first or last page the viewer changes chapter itself. */
    fun turnPage(forward: Boolean) {}

    /** Whether the viewer reports a newly loaded chapter's progress itself, so the screen need not poll it. */
    val reportsChapterProgressOnLoad: Boolean get() = false

    /** A chapter change the reader screen started, [direction] being "next" or "prev". */
    fun onChapterNavigate(direction: String) {}

    fun onMenuVisibilityChanged(visible: Boolean) {}

    /** The reader's menu visibility and the space its bars take, in dp. */
    fun onReaderChromeChanged(menuVisible: Boolean, safeTopDp: Float, safeBottomDp: Float) {}

    val supportsEditMode: Boolean get() = false

    /** Emits when edit mode ends without the user leaving it, e.g. the chapter failed to load. */
    val editModeEnded: Flow<Unit> get() = emptyFlow()

    /** Enters or leaves edit mode, saving the edits on leaving when [save]; returns whether edit mode is now on. */
    fun toggleEditMode(isEditing: Boolean, save: Boolean = true): Boolean = false
}
