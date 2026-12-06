package eu.kanade.tachiyomi.ui.reader.viewer.text

import eu.kanade.tachiyomi.ui.reader.viewer.Viewer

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
}
