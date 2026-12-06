package eu.kanade.tachiyomi.ui.reader.viewer.text.textview

import android.content.Context
import eu.kanade.tachiyomi.ui.reader.narration.EpubNarrationAudioSource
import eu.kanade.tachiyomi.ui.reader.narration.NarrationController
import eu.kanade.tachiyomi.ui.reader.narration.NarrationSourceChangedException
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mihon.core.archive.Par
import org.jsoup.Jsoup
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.i18n.novel.TDMR
import tachiyomi.source.local.LocalNovelSource

/** EPUB media overlay narration for the TextView reader, locating each par's fragment text in the rendered text. */
internal class TextViewNarration(
    private val context: Context,
    private val scope: CoroutineScope,
    private val preferences: ReaderPreferences,
    private val localSource: () -> LocalNovelSource?,
    private val host: Host,
) {

    interface Host {
        /** Ranges of [texts] in the rendered text of [chapterId], matched in order, or null if it is not rendered. */
        fun locate(chapterId: Long, texts: List<String?>): List<IntRange?>?
        fun highlight(chapterId: Long, range: IntRange)
        fun clearHighlight()
        fun onParReached(chapterId: Long, range: IntRange)
        fun textLength(chapterId: Long): Int?
        fun onChapterEnded(chapterId: Long)
        fun onSessionChanged()
    }

    private val infoCache = HashMap<String, LocalNovelSource.NarrationInfo?>()
    private var failedLookup: String? = null
    private var controller: NarrationController? = null
    private var boundChapterId: Long? = null

    var requestedChapterId: Long? = null
        private set

    private var requestedOffset: Int? = null

    // A Play without an explicit offset starts the requested chapter from its beginning.
    val pendingLocation: Pair<Long, Int>?
        get() = requestedChapterId?.let { id -> id to (requestedOffset ?: 0) }
    private var parTexts: List<String?> = emptyList()
    private var parFragmentIds: List<String> = emptyList()
    private var parRanges: List<IntRange?>? = null
    private var playToken = 0

    var sessionActive = false
        private set

    var playing = false
        private set

    // Buffering is not a pause, so this follows what the user asked for rather than isPlaying.
    val paused: Boolean
        get() = sessionActive && (controller?.takeUnless { switching }?.let { !it.wantsToPlay } ?: pausedBeforeLoad)

    val progress: Pair<Int, Int> get() = (controller?.currentPar?.coerceAtLeast(0) ?: 0) to (controller?.parCount ?: 0)

    /** Looks the chapter's overlay up ahead of time so [isAvailable] can answer synchronously. */
    fun prefetch(chapterUrl: String) {
        if (chapterUrl in infoCache || localSource() == null) return
        scope.launch {
            narrationInfo(chapterUrl)
            host.onSessionChanged()
        }
    }

    fun isAvailable(chapterUrl: String): Boolean = infoCache[chapterUrl] != null

    fun isLookupDone(chapterUrl: String): Boolean =
        chapterUrl in infoCache || chapterUrl == failedLookup || localSource() == null

    /** Runs [action] once the overlay lookup of [chapterUrl] is done. */
    fun afterLookup(chapterUrl: String, action: () -> Unit) {
        if (isLookupDone(chapterUrl)) {
            action()
            return
        }
        scope.launch {
            narrationInfo(chapterUrl)
            if (chapterUrl !in infoCache) failedLookup = chapterUrl
            host.onSessionChanged()
            action()
            if (failedLookup == chapterUrl) failedLookup = null
        }
    }

    /** Offset in the rendered text of the bound chapter where the current par starts. */
    val currentLocation: Pair<Long, Int>?
        get() {
            if (switching) return pendingLocation
            val chapterId = boundChapterId ?: return null
            val par = controller?.effectivePar?.takeIf { it >= 0 } ?: return null
            val start = ranges()?.getOrNull(par)?.first ?: return null
            return chapterId to start
        }

    val lastParEnd: Int? get() = ranges()?.lastOrNull()?.last

    /** Starts narrating [chapterId], from the par at or after [startOffset] in the rendered text when given. */
    fun play(chapterId: Long, chapterUrl: String, html: String?, startOffset: Int? = null, keepPause: Boolean = false) {
        val token = ++playToken
        if (chapterId != boundChapterId) seekChapter = null
        requestedChapterId = chapterId
        requestedOffset = startOffset
        val bound = controller
        if (bound != null && boundChapterId == chapterId) {
            switching = false
            pausedBeforeLoad = false
            val wasActive = sessionActive
            sessionActive = true
            if (startOffset?.let { parAt(it) ?: estimatePar(chapterId, it) }?.let(bound::seekToPar) == false) return
            bound.play()
            if (!wasActive) bound.republishPar()
            host.onSessionChanged()
            return
        }
        // The previous chapter's audio must not go on while this chapter's overlay is looked up.
        bound?.pause()
        switching = true
        sessionActive = true
        if (!keepPause) pausedBeforeLoad = false
        host.onSessionChanged()
        scope.launch {
            val info = narrationInfo(chapterUrl)
            if (token != playToken) return@launch
            if (info == null || !sessionActive) {
                if (info == null) releaseController()
                switching = false
                host.clearHighlight()
                endSession()
                return@launch
            }
            val texts = withIOContext { fragmentTexts(html, info.overlay.pars) }
            if (token != playToken || !sessionActive) return@launch
            releaseController()
            switching = false
            boundChapterId = chapterId
            parTexts = texts
            parFragmentIds = info.overlay.pars.map { it.fragmentId }
            parRanges = null
            val startPar = startOffset?.let { offset -> parAt(offset) ?: estimatePar(chapterId, offset) } ?: 0
            controller = NarrationController(
                context = context,
                scope = scope,
                audioSource = EpubNarrationAudioSource(context, info.epubUri, info.fingerprint),
                callbacks = callbacks,
            ).also {
                it.setRate(preferences.novelTtsSpeed.get())
                it.load(info.overlay, startPar)
                if (!pausedBeforeLoad) it.play()
            }
        }
    }

    // Pause and resume taps while the player is still being created apply once it exists.
    private var pausedBeforeLoad = false

    private var switching = false

    fun pause() {
        pausedBeforeLoad = controller == null || switching
        controller?.pause()
        host.onSessionChanged()
    }

    fun resume() {
        pausedBeforeLoad = false
        if (!switching) controller?.play()
        host.onSessionChanged()
    }

    /** Text offsets of [chapterId] are recomputed after it is rendered again. */
    fun onChapterRendered(chapterId: Long) {
        if (chapterId != boundChapterId) return
        parRanges = null
        // A playing session highlights on its next par; a paused one would show nothing until then.
        if (!paused || switching) return
        val par = controller?.currentPar?.takeIf { it >= 0 } ?: return
        ranges()?.getOrNull(par)?.let { host.highlight(chapterId, it) }
    }

    fun stop() {
        playToken++
        pausedBeforeLoad = false
        switching = false
        seekChapter = null
        controller?.cancelLoad()
        controller?.pause()
        endSession()
        controller?.seekToPar(0)
        host.clearHighlight()
    }

    fun onSpeedPreferenceChanged() {
        controller?.setRate(preferences.novelTtsSpeed.get())
    }

    fun step(delta: Int) {
        if (switching) return
        val bound = controller ?: return
        seekWith(bound) {
            val before = bound.effectivePar
            bound.step(delta)
            // A step with nowhere to go is not a seek.
            bound.effectivePar != before
        }
    }

    fun seekToIndex(index: Int) {
        if (switching) return
        val bound = controller ?: return
        seekWith(bound) { bound.seekToPar(index) }
    }

    // The chapter whose next checkpoint follows an explicit seek, which may move far back.
    private var seekChapter: Long? = null
    private var seeking = false
    private var publishedDuringSeek = false

    private inline fun seekWith(bound: NarrationController, seek: () -> Boolean) {
        val chapterId = boundChapterId ?: return
        val previous = seekChapter
        // Granted before the seek, since an accepted seek publishes its par, and its checkpoint, synchronously.
        seekChapter = chapterId
        publishedDuringSeek = false
        seeking = true
        val accepted = try {
            seek()
        } finally {
            seeking = false
        }
        when {
            // A rejected seek or a boundary step keeps whatever allowance was already pending.
            !accepted -> seekChapter = previous
            // A seek to the par already shown publishes nothing, so its checkpoint is requested here.
            !publishedDuringSeek -> bound.republishPar()
        }
    }

    /**
     * True once for the first checkpoint of [chapterId] saved after an explicit seek, which may move far back.
     * Playback can pass the seek target before its par is located, so any par of that chapter consumes it.
     */
    fun takeUserSeek(chapterId: Long): Boolean = (seekChapter == chapterId).also { if (it) seekChapter = null }

    fun release() {
        releaseController()
        switching = false
        endSession()
    }

    private fun releaseController() {
        controller?.release()
        controller = null
        boundChapterId = null
        seekChapter = null
        parRanges = null
        playing = false
    }

    private fun ranges(): List<IntRange?>? {
        parRanges?.let { return it }
        val chapterId = boundChapterId ?: return null
        val firstIndex = HashMap<String, Int>()
        parFragmentIds.forEachIndexed { index, id -> if (id.isNotEmpty()) firstIndex.putIfAbsent(id, index) }
        val texts = parTexts.mapIndexed { index, text ->
            val id = parFragmentIds.getOrNull(index).orEmpty()
            text.takeIf { id.isEmpty() || firstIndex[id] == index }
        }
        val located = host.locate(chapterId, texts) ?: return null
        return located.mapIndexed { index, range ->
            val id = parFragmentIds.getOrNull(index).orEmpty()
            if (id.isEmpty()) range else firstIndex[id]?.let { located.getOrNull(it) }
        }.also { parRanges = it }
    }

    private fun estimatePar(chapterId: Long, offset: Int): Int? {
        val count = parTexts.size.takeIf { it > 0 } ?: return null
        val length = host.textLength(chapterId)?.takeIf { it > 0 } ?: return null
        return (offset.toLong() * count / length).toInt().coerceIn(0, count - 1)
    }

    private fun parAt(offset: Int): Int? {
        val ranges = ranges() ?: return null
        val located = ranges.indices.filter { ranges[it] != null }
        val candidates = located.filter { parTexts.getOrNull(it) != WHOLE_DOCUMENT }.ifEmpty { located }
        return candidates.firstOrNull { (ranges[it]?.last ?: -1) >= offset } ?: candidates.lastOrNull()
    }

    private fun endSession() {
        if (!sessionActive) return
        sessionActive = false
        host.onSessionChanged()
    }

    private suspend fun narrationInfo(chapterUrl: String): LocalNovelSource.NarrationInfo? {
        if (chapterUrl in infoCache) return infoCache[chapterUrl]
        val result = localSource()?.getNarrationInfo(chapterUrl) ?: return null
        val info = result.getOrNull()
        if (result.isSuccess) infoCache[chapterUrl] = info
        return info
    }

    private fun fragmentTexts(html: String?, pars: List<Par>): List<String?> {
        if (html.isNullOrBlank()) return emptyList()
        val document = Jsoup.parse(html)
        return pars.map { par ->
            if (par.fragmentId.isEmpty()) return@map WHOLE_DOCUMENT
            document.getElementById(par.fragmentId)?.text()?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    private val callbacks = object : NarrationController.Callbacks {
        override fun onParChanged(parIndex: Int, par: Par) {
            if (!sessionActive || switching) return
            val chapterId = boundChapterId ?: return
            if (seeking) publishedDuringSeek = true
            val range = ranges()?.getOrNull(parIndex)
            if (range != null) {
                host.highlight(chapterId, range)
                host.onParReached(chapterId, range)
            } else {
                host.clearHighlight()
            }
            host.onSessionChanged()
        }

        override fun onPlayingChanged(playing: Boolean) {
            this@TextViewNarration.playing = playing
            host.onSessionChanged()
        }

        override fun onEnded() {
            val chapterId = boundChapterId ?: return
            if (!sessionActive || switching) return
            // A mode switch during the handoff resumes after the finished chapter, not where it started.
            requestedChapterId = chapterId
            requestedOffset = lastParEnd?.plus(1) ?: host.textLength(chapterId)
            switching = true
            host.onChapterEnded(chapterId)
        }

        override fun onError(error: Throwable) {
            playing = false
            if (error is NarrationSourceChangedException) {
                releaseController()
                infoCache.clear()
            }
            if (!sessionActive || switching) return
            val reason = error.message ?: error.javaClass.simpleName
            context.toast(context.stringResource(TDMR.strings.narration_playback_failed, reason))
            host.clearHighlight()
            endSession()
        }
    }

    companion object {
        /** Stands for a par that targets its whole document rather than a fragment. */
        const val WHOLE_DOCUMENT = "\u0000document"
    }
}
