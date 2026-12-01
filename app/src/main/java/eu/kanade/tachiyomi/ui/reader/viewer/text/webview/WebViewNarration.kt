package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import eu.kanade.tachiyomi.ui.reader.narration.EpubNarrationAudioSource
import eu.kanade.tachiyomi.ui.reader.narration.NarrationController
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mihon.core.archive.Par
import org.json.JSONObject
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.novel.TDMR
import tachiyomi.source.local.LocalNovelSource

/** EPUB media overlay narration for the WebView chapter, mirrored into the page highlight and runtime.narration. */
internal class WebViewNarration(
    private val context: android.content.Context,
    private val scope: CoroutineScope,
    private val preferences: ReaderPreferences,
    private val localSource: () -> LocalNovelSource?,
    private val evaluateJs: (String) -> Unit,
    private val onChapterEnded: () -> Unit,
    private val onSessionChanged: () -> Unit,
) {

    private var controller: NarrationController? = null
    private var activeClass: String = DEFAULT_ACTIVE_CLASS
    private var lookupToken = 0
    private var autoPlayOnReady = false
    private var pars: List<Par> = emptyList()
    private var boundChapterUrl: String? = null

    var available = false
        private set

    var sessionActive = false
        private set

    var playing = false
        private set

    val useNarration: Boolean get() = available && preferences.novelNarrationPreferred.get()

    val paused: Boolean get() = sessionActive && controller?.wantsToPlay != true

    /** Fragment ids of the loaded overlay in reading order. */
    val fragmentIds: List<String> get() = pars.map { it.fragmentId }.distinct()

    val currentFragmentId: String?
        get() = controller?.currentPar?.let { pars.getOrNull(it) }?.fragmentId

    val progress: Pair<Int, Int> get() = (controller?.currentPar?.coerceAtLeast(0) ?: 0) to (controller?.parCount ?: 0)

    /** Marks that the next chapter that becomes ready should start narrating, used for chapter handoff. */
    fun armAutoPlay() {
        autoPlayOnReady = true
    }

    /** Looks up the overlay of the freshly rendered chapter. Disabled when the content pipeline rewrites text. */
    fun onChapterReady(chapterUrl: String?, narrationBlocked: Boolean) {
        val token = ++lookupToken
        val wasSession = sessionActive
        // A re-render of the same chapter mid-session continues where it was instead of leaving the
        // session active with a fresh player that never starts.
        val sameChapter = chapterUrl != null && chapterUrl == boundChapterUrl
        val resumePar = controller?.currentPar?.takeIf { wasSession && sameChapter && it >= 0 }
        val resumePlaying = wasSession && sameChapter && (playing || controller?.isLoaded == false)
        release(keepSession = autoPlayOnReady || wasSession)
        boundChapterUrl = chapterUrl

        val source = localSource()
        if (chapterUrl == null || source == null || narrationBlocked) {
            autoPlayOnReady = false
            endSession()
            pushState(available = false)
            onSessionChanged()
            return
        }

        scope.launch {
            val info = source.getNarrationInfo(chapterUrl)
            if (token != lookupToken) return@launch
            if (info == null) {
                autoPlayOnReady = false
                endSession()
                pushState(available = false)
                onSessionChanged()
                return@launch
            }

            available = true
            activeClass = info.overlay.activeClass
            pars = info.overlay.pars
            val narrationController = NarrationController(
                context = context,
                scope = scope,
                audioSource = EpubNarrationAudioSource(context, info.epubUri),
                callbacks = callbacks,
            )
            controller = narrationController
            narrationController.load(info.overlay, resumePar ?: 0)
            pushState(available = true, parCount = info.overlay.pars.size)
            onSessionChanged()

            if (autoPlayOnReady || resumePlaying) {
                autoPlayOnReady = false
                play()
            }
        }
    }

    fun play() {
        val narrationController = controller ?: return
        sessionActive = true
        narrationController.play()
        onSessionChanged()
    }

    fun playFrom(fragmentId: String) {
        controller?.seekToFragment(fragmentId)
        play()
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
        evaluateJs("window.__tdNarration && window.__tdNarration.clear();")
        evaluateJs(
            "window.__tdNarration && window.__tdNarration.setState({ playing: false, parId: null, position: 0 });",
        )
    }

    fun step(delta: Int) {
        controller?.step(delta)
    }

    fun seekToIndex(index: Int) {
        controller?.seekToPar(index)
    }

    fun seekToFragment(fragmentId: String) {
        controller?.seekToFragment(fragmentId)
    }

    fun setRate(rate: Float) {
        controller?.setRate(rate)
        pushState(rate = controller?.rate ?: rate)
    }

    fun handleCommand(command: String, arg: String) {
        when (command) {
            "play" -> if (controller?.isPlaying == true) Unit else play()
            "pause" -> pause()
            "seekPar" -> seekToFragment(arg)
            "seekIndex" -> arg.toIntOrNull()?.let(::seekToIndex)
            "rate" -> arg.toFloatOrNull()?.takeIf { it.isFinite() }?.let(::setRate)
        }
    }

    fun release() = release(keepSession = false)

    private fun release(keepSession: Boolean) {
        controller?.release()
        controller = null
        pars = emptyList()
        available = false
        playing = false
        if (!keepSession) endSession()
    }

    private fun endSession() {
        if (!sessionActive) return
        sessionActive = false
        onSessionChanged()
    }

    private val callbacks = object : NarrationController.Callbacks {
        override fun onParChanged(parIndex: Int, par: Par) {
            evaluateJs(
                "window.__tdNarration && window.__tdNarration.setActive(" +
                    "${JSONObject.quote(par.fragmentId)}, ${JSONObject.quote(activeClass)}, ${sessionActive});",
            )
            pushState(parId = par.fragmentId, position = parIndex)
            onSessionChanged()
        }

        override fun onPlayingChanged(playing: Boolean) {
            this@WebViewNarration.playing = playing
            pushState(playing = playing)
            onSessionChanged()
        }

        override fun onEnded() {
            if (sessionActive) onChapterEnded()
        }

        override fun onError(error: Throwable) {
            playing = false
            val reason = error.message ?: error.javaClass.simpleName
            context.toast(context.stringResource(TDMR.strings.narration_playback_failed, reason))
            endSession()
            pushState(playing = false)
        }
    }

    private fun pushState(
        available: Boolean? = null,
        playing: Boolean? = null,
        parId: String? = null,
        position: Int? = null,
        parCount: Int? = null,
        rate: Float? = null,
    ) {
        val fields = buildList {
            available?.let { add("available: $it") }
            playing?.let { add("playing: $it") }
            if (parId != null) add("parId: ${JSONObject.quote(parId)}")
            position?.let { add("position: $it") }
            parCount?.let { add("duration: $it") }
            rate?.let { add("rate: $it") }
        }
        if (fields.isEmpty()) return
        evaluateJs("window.__tdNarration && window.__tdNarration.setState({ ${fields.joinToString(", ")} });")
    }

    private companion object {
        const val DEFAULT_ACTIVE_CLASS = "-epub-media-overlay-active"
    }
}
