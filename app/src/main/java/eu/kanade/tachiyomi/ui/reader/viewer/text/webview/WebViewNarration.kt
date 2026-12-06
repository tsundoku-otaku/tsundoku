package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import eu.kanade.tachiyomi.ui.reader.narration.EpubNarrationAudioSource
import eu.kanade.tachiyomi.ui.reader.narration.NarrationController
import eu.kanade.tachiyomi.ui.reader.narration.NarrationSourceChangedException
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
    private var playbackActiveClass: String? = null
    private var lookupToken = 0
    private var autoPlayOnReady = false
    private var pars: List<Par> = emptyList()
    private var lookupPending = false
    private var afterLookup: (() -> Unit)? = null

    var boundChapterUrl: String? = null
        private set

    // Fragment ids resolve inside this chapter's element, since appended chapters share the document.
    var boundChapterId: Long? = null
        private set

    // What the user asked for, kept across the controller a re-render or handoff replaces.
    private var wantsToPlay = false
    private var selectedRate: Float? = null

    // Last par of the bound chapter, kept while a replacement controller is being looked up.
    private var resumePar: Int? = null

    private var pendingSeek: Pair<Int?, String?>? = null

    var available = false
        private set

    var lookupFailed = false
        private set

    var sessionActive = false
        private set

    var playing = false
        private set

    val useNarration: Boolean get() = available && preferences.novelNarrationPreferred.get()

    // Buffering and a pending lookup are not a pause, so this follows what the user asked for. During an armed
    // handoff the bound controller may be the finished chapter's idle one, so the saved intent answers instead.
    val paused: Boolean
        get() = sessionActive && !(controller?.takeUnless { autoPlayOnReady }?.wantsToPlay ?: wantsToPlay)

    /** Fragment ids of the loaded overlay in reading order. */
    val fragmentIds: List<String> get() = pars.map { it.fragmentId }.filter { it.isNotEmpty() }.distinct()

    private val position: Int? get() = controller?.currentPar?.takeIf { it >= 0 } ?: resumePar

    val overlayParCount: Int get() = pars.size

    val awaitingLookup: Boolean get() = lookupPending && afterLookup != null

    val currentFragmentId: String?
        get() = position?.let { pars.getOrNull(it) }?.fragmentId?.takeIf { it.isNotEmpty() }

    val progress: Pair<Int, Int> get() = (position ?: 0) to (controller?.parCount ?: 0)

    /** Index of the current par, or null before the first one is known. */
    val knownPar: Int? get() = position

    /** Marks that the next chapter that becomes ready should start narrating, used for chapter handoff. */
    fun armAutoPlay() {
        autoPlayOnReady = true
        armedAfterChapterId = boundChapterId
    }

    private var armedAfterChapterId: Long? = null

    val handoffArmed: Boolean get() = autoPlayOnReady

    fun disarmAutoPlay() {
        autoPlayOnReady = false
    }

    /** Drops the bound overlay while another chapter's document loads, keeping an armed handoff. */
    fun detach() {
        if (boundChapterUrl == null) return
        lookupToken++
        if (!autoPlayOnReady) {
            wantsToPlay = false
            resumePar = null
        }
        release(keepSession = autoPlayOnReady)
        seekTarget = null
        boundChapterUrl = null
        boundChapterId = null
        lookupPending = false
        afterLookup = null
    }

    /** Looks up the overlay of the freshly rendered chapter. Disabled when the content pipeline rewrites text. */
    fun onChapterReady(chapterUrl: String?, chapterId: Long?, narrationBlocked: Boolean) {
        // The chapter that just ended reloading must not consume the handoff and play again from its start.
        val reloadOfEnded = autoPlayOnReady && chapterId != null && chapterId == armedAfterChapterId
        if (reloadOfEnded) {
            val successorUrl = boundChapterUrl
            val successorId = boundChapterId
            // A successor already bound keeps the handoff, looked up again for the reloaded document.
            if (successorUrl != null && successorId != null && successorId != chapterId) {
                onChapterReady(successorUrl, successorId, narrationBlocked)
                return
            }
            // Before the successor is bound, the ended chapter is bound idle and the handoff stays armed for it.
        }
        val token = ++lookupToken
        lookupFailed = false
        val sameChapter = chapterUrl != null && chapterUrl == boundChapterUrl
        resumePar = if (sameChapter) controller?.effectivePar?.takeIf { it >= 0 } ?: resumePar else null
        // A same-chapter re-render or an armed handoff carries the session; any other chapter change ends it.
        val keepSession = autoPlayOnReady || (sessionActive && sameChapter)
        if (!keepSession) wantsToPlay = false
        if (!sameChapter) {
            clearPage()
            afterLookup = null
            // A seek queued for the previous chapter's lookup must not land in this one.
            pendingSeek = null
            seekTarget = null
        }
        release(keepSession = keepSession)
        boundChapterUrl = chapterUrl
        boundChapterId = chapterId

        val source = localSource()
        if (chapterUrl == null || source == null || narrationBlocked) {
            markUnavailable()
            finishLookup()
            return
        }

        lookupPending = true
        scope.launch {
            val result = source.getNarrationInfo(chapterUrl)
            if (token != lookupToken) return@launch
            val info = result.getOrNull()
            if (info == null) {
                markUnavailable()
                finishLookup()
                if (result.isFailure && token == lookupToken) lookupFailed = true
                return@launch
            }

            available = true
            activeClass = info.overlay.activeClass
            playbackActiveClass = info.overlay.playbackActiveClass
            pars = info.overlay.pars
            val narrationController = NarrationController(
                context = context,
                scope = scope,
                audioSource = EpubNarrationAudioSource(context, info.epubUri, info.fingerprint),
                callbacks = callbacks,
            )
            controller = narrationController
            narrationController.setRate(selectedRate ?: preferences.novelTtsSpeed.get())
            narrationController.prepare(info.overlay, resumePar ?: 0)
            pendingSeek?.let { (index, fragmentId) ->
                pendingSeek = null
                if (fragmentId != null) {
                    narrationController.seekToFragment(fragmentId)
                } else {
                    index?.let(narrationController::seekToPar)
                }
                markSeek()
            }
            pushState(available = true, parCount = info.overlay.pars.size, rate = narrationController.rate)
            resumePar?.let { index -> pars.getOrNull(index)?.let { callbacks.onParChanged(index, it) } }
            onSessionChanged()

            val startNow = !reloadOfEnded && (autoPlayOnReady || sessionActive) && wantsToPlay
            if (!reloadOfEnded) autoPlayOnReady = false
            if (startNow) play()
            finishLookup()
        }
    }

    /** Ends any session and handoff, for a chapter that failed to load. */
    fun unbind() = onChapterReady(chapterUrl = null, chapterId = null, narrationBlocked = true)

    /** Runs [action] once the overlay lookup of the bound chapter is done, false when none is pending. */
    fun runAfterLookup(action: () -> Unit): Boolean {
        if (!lookupPending) return false
        afterLookup = action
        return true
    }

    private fun finishLookup() {
        lookupPending = false
        val action = afterLookup ?: return
        afterLookup = null
        action()
    }

    private fun markUnavailable() {
        autoPlayOnReady = false
        wantsToPlay = false
        resumePar = null
        seekTarget = null
        endSession()
        clearPage()
        evaluateJs(
            "window.__tdNarration && window.__tdNarration.setState(" +
                "{ available: false, playing: false, parId: null, position: 0, duration: 0 });",
        )
        onSessionChanged()
    }

    // Appended chapters share the document, so the previous binding's mark and state must not linger.
    private fun clearPage() {
        setPlaybackClass(false)
        evaluateJs("window.__tdNarration && window.__tdNarration.clear();")
        evaluateJs(
            "window.__tdNarration && window.__tdNarration.setState(" +
                "{ available: false, playing: false, parId: null, position: 0, duration: 0 });",
        )
    }

    fun play() {
        wantsToPlay = true
        val narrationController = controller
        if (narrationController == null) {
            if (!lookupPending && lookupFailed) {
                boundChapterUrl?.let { onChapterReady(it, boundChapterId, narrationBlocked = false) }
                wantsToPlay = true
            }
            // A play request during the lookup starts the overlay once it is ready.
            if (lookupPending && !sessionActive) {
                sessionActive = true
                onSessionChanged()
            }
            return
        }
        val wasActive = sessionActive
        sessionActive = true
        narrationController.play()
        if (!wasActive) narrationController.republishPar()
        onSessionChanged()
    }

    fun playFrom(fragmentId: String) {
        val narrationController = controller
        if (narrationController == null) {
            // The replacement controller of a pending or retried lookup starts at this fragment.
            if (lookupPending || lookupFailed) pendingSeek = null to fragmentId
        } else if (!narrationController.seekToFragment(fragmentId)) {
            return
        } else {
            markSeek()
        }
        play()
    }

    fun pause() {
        wantsToPlay = false
        controller?.pause()
        onSessionChanged()
    }

    fun resume() {
        wantsToPlay = true
        // An armed handoff resumes in the next chapter once it is ready, not in the finished one.
        if (!autoPlayOnReady) controller?.play()
        onSessionChanged()
    }

    fun stop() {
        autoPlayOnReady = false
        wantsToPlay = false
        resumePar = null
        pendingSeek = null
        seekTarget = null
        controller?.cancelLoad()
        controller?.pause()
        endSession()
        setPlaybackClass(false)
        controller?.seekToPar(0)
        evaluateJs("window.__tdNarration && window.__tdNarration.clear();")
        evaluateJs(
            "window.__tdNarration && window.__tdNarration.setState({ playing: false, parId: null, position: 0 });",
        )
    }

    fun step(delta: Int) {
        val narrationController = controller ?: return
        val before = narrationController.effectivePar
        narrationController.step(delta)
        // A step with nowhere to go grants nothing.
        if (narrationController.effectivePar != before) markSeek()
    }

    // The checkpoint of this chapter and par, produced by an explicit seek, may move far back.
    private var seekTarget: Pair<Long?, Int>? = null

    private fun markSeek() {
        seekTarget = controller?.effectivePar?.takeIf { it >= 0 }?.let { boundChapterId to it }
        // A seek to the par already shown publishes no par change, so its checkpoint is requested here.
        onSessionChanged()
    }

    /** Whether an explicit seek in [chapterId] still waits for its checkpoint to be saved. */
    fun hasSeekGrant(chapterId: Long): Boolean = seekTarget?.first == chapterId

    /**
     * True once for the first checkpoint of [chapterId] saved after an explicit seek, which may move far back.
     * Playback can move past the seek target before its save lands, so any par of that chapter consumes it.
     */
    fun takeUserSeek(chapterId: Long): Boolean =
        hasSeekGrant(chapterId).also { if (it) seekTarget = null }

    fun dropSeekGrant() {
        seekTarget = null
    }

    fun seekToIndex(index: Int) {
        val narrationController = controller
        if (narrationController == null) {
            if (sessionActive) pendingSeek = index to null
            return
        }
        if (narrationController.seekToPar(index)) markSeek()
    }

    fun seekToFragment(fragmentId: String) {
        val narrationController = controller
        if (narrationController == null) {
            if (sessionActive) pendingSeek = null to fragmentId
            return
        }
        if (narrationController.seekToFragment(fragmentId)) markSeek()
    }

    fun setRate(rate: Float) {
        selectedRate = rate
        controller?.setRate(rate)
        pushState(rate = controller?.rate ?: rate)
    }

    /** Follows a change of the reader's speech speed, which replaces a rate set by a reader script. */
    fun onSpeedPreferenceChanged() {
        selectedRate = null
        val rate = preferences.novelTtsSpeed.get()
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
            resumePar = parIndex
            // Idle narration marks nothing; a stop during loading must not bring the mark back.
            if (sessionActive && !preferences.novelTtsEnableHighlight.get()) {
                evaluateJs("window.__tdNarration && window.__tdNarration.clear();")
            } else if (sessionActive) {
                evaluateJs(
                    "window.__tdNarration && window.__tdNarration.setActive(" +
                        "${JSONObject.quote(par.fragmentId)}, ${JSONObject.quote(activeClass)}, " +
                        "${preferences.novelTtsKeepHighlightInView.get()}, ${boundChapterId ?: "null"});",
                )
            }
            pushState(
                parId = par.fragmentId.takeIf { sessionActive },
                position = parIndex,
                parCount = controller?.parCount?.takeIf { it > 0 },
            )
            onSessionChanged()
        }

        override fun onPlayingChanged(playing: Boolean) {
            this@WebViewNarration.playing = playing
            setPlaybackClass(playing)
            pushState(playing = playing)
            onSessionChanged()
        }

        override fun onEnded() {
            if (sessionActive) onChapterEnded()
        }

        override fun onError(error: Throwable) {
            playing = false
            if (error is NarrationSourceChangedException) {
                controller?.release()
                controller = null
                lookupFailed = true
            }
            if (!sessionActive) return
            wantsToPlay = false
            val reason = error.message ?: error.javaClass.simpleName
            context.toast(context.stringResource(TDMR.strings.narration_playback_failed, reason))
            endSession()
            setPlaybackClass(false)
            evaluateJs("window.__tdNarration && window.__tdNarration.clear();")
            evaluateJs("window.__tdNarration && window.__tdNarration.setState({ playing: false, parId: null });")
        }
    }

    /** The book's playback-active class goes on the document root while audio plays. */
    private fun setPlaybackClass(on: Boolean) {
        val cls = playbackActiveClass ?: return
        val js = if (on) PLAYBACK_CLASS_ON_JS else PLAYBACK_CLASS_OFF_JS
        evaluateJs("($js)(document.documentElement, ${JSONObject.quote(cls)});")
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
        const val PLAYBACK_CLASS_ON_JS =
            "function(r, c) { if (!r.classList.contains(c)) { r.classList.add(c); r.dataset.tsundokuNarrationClass = '1'; } }"
        const val PLAYBACK_CLASS_OFF_JS =
            "function(r, c) { if (r.dataset.tsundokuNarrationClass) { r.classList.remove(c); delete r.dataset.tsundokuNarrationClass; } }"
    }
}
