package eu.kanade.tachiyomi.ui.reader.viewer.text.textview

import android.content.Context
import eu.kanade.tachiyomi.ui.reader.narration.EpubNarrationAudioSource
import eu.kanade.tachiyomi.ui.reader.narration.NarrationController
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mihon.core.archive.Par
import org.jsoup.Jsoup
import tachiyomi.core.common.util.lang.withIOContext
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
        /** Highlights [text] in chapter [chapterId] at or after [searchFrom]; returns where the match ends, or -1. */
        fun highlight(chapterId: Long, text: String, searchFrom: Int): Int
        fun clearHighlight()
        fun onChapterEnded()
        fun onSessionChanged()
    }

    private val infoCache = HashMap<String, LocalNovelSource.NarrationInfo?>()
    private var controller: NarrationController? = null
    private var boundChapterId: Long? = null
    private var fragmentTexts: Map<String, String> = emptyMap()
    private var searchFrom = 0
    private var lastParIndex = -1
    private var playToken = 0

    var sessionActive = false
        private set

    var playing = false
        private set

    val paused: Boolean get() = sessionActive && !playing

    val progress: Pair<Int, Int> get() = (controller?.currentPar?.coerceAtLeast(0) ?: 0) to (controller?.parCount ?: 0)

    /** Looks the chapter's overlay up ahead of time so [isAvailable] can answer synchronously. */
    fun prefetch(chapterUrl: String) {
        if (chapterUrl in infoCache || localSource() == null) return
        scope.launch { narrationInfo(chapterUrl) }
    }

    fun isAvailable(chapterUrl: String): Boolean = infoCache[chapterUrl] != null

    /** Starts (or resumes) narrating [chapterId], binding a player to it first when needed. */
    fun play(chapterId: Long, chapterUrl: String, html: String?) {
        val token = ++playToken
        val bound = controller
        if (bound != null && boundChapterId == chapterId) {
            sessionActive = true
            bound.play()
            host.onSessionChanged()
            return
        }
        sessionActive = true
        host.onSessionChanged()
        scope.launch {
            val info = narrationInfo(chapterUrl)
            if (token != playToken) return@launch
            if (info == null || !sessionActive) {
                endSession()
                return@launch
            }
            val texts = withIOContext { fragmentTexts(html, info.overlay.pars) }
            if (token != playToken || !sessionActive) return@launch
            releaseController()
            boundChapterId = chapterId
            fragmentTexts = texts
            searchFrom = 0
            lastParIndex = -1
            controller = NarrationController(
                context = context,
                scope = scope,
                audioSource = EpubNarrationAudioSource(context, info.epubUri),
                callbacks = callbacks,
            ).also {
                it.load(info.overlay)
                it.play()
            }
        }
    }

    fun pause() {
        controller?.pause()
    }

    fun resume() {
        controller?.play()
    }

    fun stop() {
        controller?.pause()
        endSession()
        controller?.seekToPar(0)
        host.clearHighlight()
    }

    fun step(delta: Int) {
        controller?.step(delta)
    }

    fun seekToIndex(index: Int) {
        controller?.seekToPar(index)
    }

    fun release() {
        releaseController()
        endSession()
    }

    private fun releaseController() {
        controller?.release()
        controller = null
        boundChapterId = null
        playing = false
    }

    private fun endSession() {
        if (!sessionActive) return
        sessionActive = false
        host.onSessionChanged()
    }

    private suspend fun narrationInfo(chapterUrl: String): LocalNovelSource.NarrationInfo? {
        if (chapterUrl in infoCache) return infoCache[chapterUrl]
        val info = localSource()?.getNarrationInfo(chapterUrl)
        infoCache[chapterUrl] = info
        return info
    }

    private fun fragmentTexts(html: String?, pars: List<Par>): Map<String, String> {
        if (html.isNullOrBlank()) return emptyMap()
        val document = Jsoup.parse(html)
        return pars.mapNotNull { par ->
            document.getElementById(par.fragmentId)?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { par.fragmentId to it }
        }.toMap()
    }

    private val callbacks = object : NarrationController.Callbacks {
        override fun onParChanged(parIndex: Int, par: Par) {
            if (!sessionActive) return
            val chapterId = boundChapterId ?: return
            // Seeking back means the next match lies before the last one.
            if (parIndex < lastParIndex) searchFrom = 0
            lastParIndex = parIndex
            val text = fragmentTexts[par.fragmentId]
            if (text != null) {
                val end = host.highlight(chapterId, text, searchFrom)
                if (end >= 0) searchFrom = end
            }
            host.onSessionChanged()
        }

        override fun onPlayingChanged(playing: Boolean) {
            this@TextViewNarration.playing = playing
            host.onSessionChanged()
        }

        override fun onEnded() {
            if (sessionActive) host.onChapterEnded()
        }

        override fun onError(error: Throwable) {
            playing = false
            host.clearHighlight()
            endSession()
        }
    }
}
