@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.tachiyomi.ui.reader.viewer.text.textview

import android.graphics.Canvas
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.presentation.util.chapterTitleOrNumber
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.text.NovelConfig
import eu.kanade.tachiyomi.ui.reader.viewer.text.NovelReaderViewer
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ChapterQueue
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ContentConfig
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ContentPipeline
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ContextMenuUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ErrorFormatter
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.NovelChapterLoadError
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.NovelPageLoader
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.NovelProgress
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ProcessedContent
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.RenderTarget
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ThemeUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsController
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsHandoffState
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsImageAnnouncement
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.handleNovelFlingGesture
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.localized
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewHosts
import eu.kanade.tachiyomi.util.source.getChapterUrlOrNull
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import logcat.logcat
import mihon.app.di.appGraph
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.novel.TDMR
import kotlin.math.roundToInt

class NovelViewer(val activity: ReaderActivity) : NovelReaderViewer {

    private val container = FrameLayout(activity)
    private lateinit var scrollView: NestedScrollView
    private lateinit var contentContainer: LinearLayout
    private val inlineFeedback by lazy {
        NovelTextViewInlineFeedback(activity, contentContainer, scope)
    }
    private val textRenderer by lazy {
        NovelTextRenderer(activity, preferences, scope, ::onLinkClicked)
    }
    private val preferences: ReaderPreferences by lazy { activity.appGraph.readerPreferences }
    private val libraryPreferences: tachiyomi.domain.library.service.LibraryPreferences by lazy {
        activity.appGraph.libraryPreferences
    }
    private val contentPipeline = ContentPipeline(preferences)
    private var isAutoScrolling = false
    private var autoScrollJob: Job? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val config = NovelConfig(scope, preferences)
    private val navigator get() = config.navigator

    private var loadJob: Job? = null
    private var attachListener: View.OnAttachStateChangeListener? = null
    private var currentPage: ReaderPage? = null
    private var currentChapters: ViewerChapters? = null
    private var renderGeneration = 0L
    private var contentGeneration = 0L

    private data class LoadedChapter(
        val chapter: ReaderChapter,
        val block: ChapterTextBlock,
        val headerView: TextView,
        var separatorView: View? = null,
        var isLoaded: Boolean = false,
        // True once the chunk views received text - guards against false short-chapter
        // marks when the empty block has a smaller height than scrollView.
        var isTextSet: Boolean = false,
        // Holds pre-processed content to be rendered once the view is attached.
        var pendingContent: ProcessedContent? = null,
    )

    private val chapterQueue = ChapterQueue<LoadedChapter> { it.chapter.chapter.id }

    // Property accessors backed by chapterQueue so existing call sites keep
    // working. Mutations should go through chapterQueue's methods (append /
    // prepend / removeFirst / clear) so the cursor and id-set stay in sync.
    private val loadedChapters: List<LoadedChapter> get() = chapterQueue.all
    private var isLoadingNext: Boolean
        get() = chapterQueue.isLoadingNext
        set(value) {
            chapterQueue.isLoadingNext = value
        }
    private var isRestoringScroll = false

    // Own flag: other restores clear isRestoringScroll from their own posts mid-toggle
    private var separatorToggleGuard: Runnable? = null
    private val isScrollGuarded get() = isRestoringScroll || separatorToggleGuard != null
    private var currentChapterIndex: Int
        get() = chapterQueue.currentIndex
        set(value) {
            chapterQueue.currentIndex = value
        }
    private var disableScrollbarForSession = false

    private var lastSavedProgress = 0f

    // Set by restoreProgress, consumed by onChapterTextSet once the matching chapter's text is laid out.
    private var pendingRestoreChapterId: Long? = null
    private var pendingRestoreProgress = 0f

    // Cache the last resolved custom-font so content:// URIs are not re-copied on every style refresh.
    private var cachedFontUri: String? = null
    private var cachedTypeface: android.graphics.Typeface? = null

    // Debounce chapter transitions: require at least 350 ms between chapter index changes
    // to prevent oscillation when the scroll center hovers at a chapter boundary.
    private var lastChapterSwitchTime = 0L

    // Timestamp of the last chapter entry OR cleanup scroll adjustment.
    // Progress and threshold checks are suppressed for CHAPTER_ENTRY_GRACE_MS after this.
    // This handles two cases:
    //   1. Chapter boundary scroll positions compute ~50% before the user has scrolled in.
    //   2. cleanupDistantChapters() adjusts scrollY and fires a scroll event with stale
    //      layout coordinates, causing a ~50% reading.
    private var chapterEntryTime = 0L

    // Chapter a tapped link is loading; it opens at its start instead of its saved position.
    // Compared by identity, so a failed later tap can't clear an earlier tap's target.
    private var pendingLink: PendingLink? = null

    private class PendingLink(val chapterId: Long)

    // Down time of the gesture in progress, and of the last gesture that opened a link. A link opens
    // on ACTION_UP, before the confirmed tap, so the tap must not also run a tap-zone action.
    private var touchDownTime = 0L
    private var linkTapDownTime = -1L

    // Latched once the novel has no further chapter to append.
    private var reachedNovelEnd = false

    // Set after a failed infinite-scroll append; blocks auto-append retries until the user taps
    // the inline error banner (never auto-retries on its own).
    private var nextLoadRequiresManualRetry = false

    // Blocks flushing the backward-entry 1f baseline until a real scroll sample replaces it.
    private var awaitingFirstScrollSample = false

    // The page and progress of the debounced save not yet written.
    private var pendingSave: Pair<ReaderPage, Float>? = null
    private companion object {
        const val CHAPTER_ENTRY_GRACE_MS = 800L
        const val SEPARATOR_GUARD_TIMEOUT_MS = 1000L
        const val NEXT_CHAPTER_BUTTON_TAG = "next_chapter_button"
        const val PROGRESS_SAVE_DEBOUNCE_MS = 500L
    }

    private val gestureDetector = GestureDetector(
        activity,
        object : GestureDetector.SimpleOnGestureListener() {

            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (!preferences.novelSwipeNavigation.get()) return false
                return handleNovelFlingGesture(
                    e1,
                    e2,
                    velocityX,
                    velocityY,
                    onPrevious = { activity.loadPreviousChapter() },
                    onNext = { activity.loadNextChapter() },
                )
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                // A hold ≥ long-press threshold means the user was selecting text, not tapping.
                // Without this guard, releasing after a long-press (which starts text selection)
                // also fires onSingleTapConfirmed and toggles the app bars.
                if (e.eventTime - e.downTime >= android.view.ViewConfiguration.getLongPressTimeout()) return true
                // Never toggle menu while text is selected
                if (loadedChapters.any { it.block.hasSelection() }) return false
                // The link this tap opened may have jumped away, so the hit test below can't tell.
                if (e.downTime == linkTapDownTime) return true
                // Non-selectable text already clicked the link through LinkOnlyMovementMethod.
                linkSpanAt(e)?.let { (span, view) ->
                    if (preferences.novelTextSelectable.get()) span.onClick(view)
                    return true
                }

                val pos = android.graphics.PointF(
                    e.x / container.width.toFloat(),
                    e.y / container.height.toFloat(),
                )

                if (preferences.navigationModeNovel.get() in ReaderPreferences.TAPZONE_ZONE_ONLY_MODES) {
                    val menuZone = navigator.getRegions().firstOrNull()?.rectF
                    if (menuZone != null && menuZone.contains(pos.x, pos.y)) {
                        activity.toggleMenu()
                        return true
                    }
                    return false
                }

                when (navigator.getAction(pos)) {
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.MENU -> {
                        activity.toggleMenu()
                    }
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.NEXT,
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.RIGHT,
                    -> {
                        scrollView.smoothScrollBy(0, (container.height * 0.8).toInt())
                    }
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.PREV,
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.LEFT,
                    -> {
                        scrollView.smoothScrollBy(0, -(container.height * 0.8).toInt())
                    }
                }

                return true
            }
        },
    ).apply {
        // Disable long press handling so TextView can handle text selection
        setIsLongpressEnabled(false)
    }

    private enum class ChromeColor { MUTED, ACCENT, ERROR, BUTTON }

    private val themedChrome = java.util.WeakHashMap<TextView, ChromeColor>()

    init {
        config.navigationModeChangedListener = {
            activity.binding.navigationOverlay.setNavigation(config.navigator, true)
        }
        if (config.forceNavigationOverlay && !activity.tapZonesShownInSession) {
            activity.tapZonesShownInSession = true
            activity.binding.navigationOverlay.setNavigation(config.navigator, true)
        }
        initViews()
        container.addView(scrollView, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        observePreferences()
        setupScrollListener()
    }

    private fun volumeScroll(down: Boolean) {
        val fraction = preferences.novelVolumeKeysScrollFraction()
        if (fraction == null) {
            scrollView.pageScroll(if (down) View.FOCUS_DOWN else View.FOCUS_UP)
        } else {
            val px = (scrollView.height * fraction).toInt()
            scrollView.smoothScrollBy(0, if (down) px else -px)
        }
    }

    private fun initViews() {
        scrollView = object : NestedScrollView(activity) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchDownTime = ev.downTime
                gestureDetector.onTouchEvent(ev)
                return super.dispatchTouchEvent(ev)
            }

            override fun draw(canvas: Canvas) {
                try {
                    super.draw(canvas)
                } catch (_: NullPointerException) {
                    disableScrollbarForSession = true
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                }
            }
        }.apply {
            isFillViewport = true
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            isScrollbarFadingEnabled = false
            isHorizontalScrollBarEnabled = false
        }

        contentContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        scrollView.addView(contentContainer)
        applyNovelScrollbarSettings()

        // Allow descendants to receive focus so TextView text selection works.
        // The reader container typically sets FOCUS_BLOCK_DESCENDANTS which prevents
        // the TextView's Editor from initializing properly for selection.
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                (container.parent as? ViewGroup)?.descendantFocusability =
                    ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
            override fun onViewDetachedFromWindow(v: View) {}
        }.also(container::addOnAttachStateChangeListener)
    }

    private fun setupScrollListener() {
        scrollView.setOnScrollChangeListener { _: NestedScrollView, _: Int, scrollY: Int, _: Int, _: Int ->
            val child = scrollView.getChildAt(0) ?: return@setOnScrollChangeListener
            val totalHeight = child.height - scrollView.height
            if (totalHeight <= 0) return@setOnScrollChangeListener

            val previousChapterIndex = currentChapterIndex

            // Suppress chapter detection and progress saves for a grace period after
            // chapter entry or view-hierarchy changes (displayChapter / cleanup).
            // Stale textView.bottom coordinates after addView/removeView would cause
            // updateCurrentChapterFromScroll to detect the wrong chapter.
            val inGracePeriod = System.currentTimeMillis() - chapterEntryTime < CHAPTER_ENTRY_GRACE_MS

            if (!isScrollGuarded && !inGracePeriod) {
                updateCurrentChapterFromScroll(scrollY)
            }

            val chapterChanged = previousChapterIndex != currentChapterIndex
            if (chapterChanged) return@setOnScrollChangeListener

            val chapterProgress = calculateCurrentChapterProgress(scrollY)

            // While TTS is reading the visible chapter it owns progress for that chapter (chunk-based,
            // persisted by saveTtsProgressForChunk and mirrored to the slider). Letting the scroll path
            // also write would race the same page's last_page_read with a different percent.
            // The separator toggle scrolls back to where it was, so the shifts in between aren't reading.
            if (!inGracePeriod && separatorToggleGuard == null && !isTtsDrivingVisibleChapter()) {
                scheduleProgressSave(chapterProgress)
                activity.onNovelProgressChanged(chapterProgress)
            }

            if (!inGracePeriod && preferences.novelInfiniteScroll.get()) {
                val autoLoadAt = preferences.novelAutoLoadNextChapterAt.get()
                val effectiveThreshold = if (autoLoadAt > 0) autoLoadAt / 100f else 0.95f

                val onLastLoaded = currentChapterIndex == (loadedChapters.size - 1).coerceAtLeast(0)
                // Use `isTtsAutoPlay` alone - `isSpeaking()` can briefly return false between
                // chunks and during pause/resume, causing the scroll listener to start a
                // visible chapter fetch while TTS still owns the chapter transition.
                val ttsIsDrivingChapterHandoff = ttsController.isTtsAutoPlay
                if (!isScrollGuarded && !ttsIsDrivingChapterHandoff && chapterProgress >= effectiveThreshold &&
                    !isLoadingNext &&
                    !reachedNovelEnd &&
                    !nextLoadRequiresManualRetry &&
                    onLastLoaded
                ) {
                    logcat(LogPriority.DEBUG) {
                        "NovelViewer: scroll threshold hit (progress=$chapterProgress >= $effectiveThreshold, currentIdx=$currentChapterIndex, loadedCount=${loadedChapters.size})"
                    }
                    loadNextChapterIfAvailable()
                } else if (!isScrollGuarded && ttsIsDrivingChapterHandoff && chapterProgress >= effectiveThreshold &&
                    onLastLoaded
                ) {
                    preFetchNextChapterForTts()
                }
            }
        }
    }

    /** Scroll progress, as [calculateCurrentChapterProgress] measures it, that puts [offset] of [loaded] at the top. */
    private fun scrollProgressOfOffset(loaded: LoadedChapter, offset: Int): Float? {
        if (!loaded.isTextSet) return null
        val block = loaded.block
        val textHeight = block.container.height.takeIf { it > 0 } ?: return null
        val index = block.chunkStarts.indexOfLast { it <= offset }.takeIf { it >= 0 } ?: return null
        val chunkView = block.chunkViews.getOrNull(index) ?: return null
        val layout = chunkView.layout ?: return null
        val local = (offset - block.chunkStarts[index]).coerceIn(0, (layout.text.length - 1).coerceAtLeast(0))
        val y = chunkView.top + layout.getLineTop(layout.getLineForOffset(local))
        val isLast = loadedChapters.lastOrNull() === loaded
        val range = if (isLast) textHeight - scrollView.height else textHeight
        if (range <= 0) return null
        return (y.toFloat() / range).coerceIn(0f, 1f)
    }

    private fun calculateCurrentChapterProgress(scrollY: Int): Float {
        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return 0f
        val textTop = loaded.block.container.top
        val textBottom = loaded.block.container.bottom
        val textHeight = textBottom - textTop

        // Guard: if the textView hasn't been laid out yet, its height will be 0.
        // Returning 1f (100%) here would cause a spurious progress jump; keep last known progress.
        if (textHeight <= 0) return lastSavedProgress.coerceIn(0f, 1f)
        // An empty textView has a small but non-zero layout height that would produce a bogus ratio
        // before content arrives.
        if (!loaded.isTextSet) return lastSavedProgress.coerceIn(0f, 1f)

        // Only the last loaded chapter has an unreachable trailing viewport (nothing below it to
        // scroll into), so subtract the viewport and let a short one auto-mark. Middle chapters flow
        // straight into the next in infinite scroll, so progress runs the full chapter height and
        // hits 100% exactly as the chapter scrolls past - matching the WebView model, no safe zone.
        val isLast = currentChapterIndex >= loadedChapters.size - 1
        if (isLast) {
            if (textHeight <= scrollView.height) {
                val page = loaded.chapter.pages?.firstOrNull()
                return if (shouldAutoMarkShortChapter(page)) 1f else lastSavedProgress.coerceIn(0f, 1f)
            }
            val scrollableHeight = (textHeight - scrollView.height).coerceAtLeast(1)
            val scrollInText = (scrollY - textTop).coerceIn(0, scrollableHeight)
            return (scrollInText.toFloat() / scrollableHeight).coerceIn(0f, 1f)
        }

        val scrollInText = (scrollY - textTop).coerceIn(0, textHeight)
        return (scrollInText.toFloat() / textHeight).coerceIn(0f, 1f)
    }

    private var progressSaveJob: Job? = null
    private fun scheduleProgressSave(progress: Float) {
        val snapped = NovelProgress.snapProgress(progress)
        val intPercent = NovelProgress.progressToPercent(snapped)
        val lastIntPercent = NovelProgress.progressToPercent(lastSavedProgress)
        awaitingFirstScrollSample = false
        if (intPercent == lastIntPercent) return

        lastSavedProgress = snapped
        progressSaveJob?.cancel()
        // An earlier chapter's save kept through a separator toggle isn't replaced by this one.
        flushRetainedSave()
        // Persist the finished state immediately, debounce intermediate saves so a fast scroll
        // doesn't fire a DB write on every 1% tick (parity with the WebView save path).
        if (intPercent >= 100) {
            pendingSave = null
            saveProgress(snapped)
            return
        }
        // The page is taken now, so a chapter switch before the save lands can't receive this progress.
        val page = currentPage
        pendingSave = page?.let { it to snapped }
        progressSaveJob = scope.launch {
            delay(PROGRESS_SAVE_DEBOUNCE_MS)
            pendingSave = null
            saveProgress(snapped, page)
        }
    }

    /**
     * Persist the latest progress immediately, skipping the debounce. Called from the activity's
     * onPause so a background/kill can't lose the pending save.
     */
    override fun flushProgress() {
        progressSaveJob?.cancel()
        flushRetainedSave()
        if (awaitingFirstScrollSample) return
        if (lastSavedProgress > 0f) saveProgress(lastSavedProgress)
    }

    // A debounced save still waiting for an earlier chapter (kept through a separator toggle) lands
    // before it is cancelled; the current chapter's own progress goes through the normal path.
    private fun flushRetainedSave() {
        val (page, progress) = pendingSave ?: return
        pendingSave = null
        if (page !== currentPage) saveProgress(progress, page)
    }

    private fun saveProgress(progress: Float, target: ReaderPage? = currentPage) {
        target?.let { page ->
            val progressValue = (progress * 100f).roundToInt().coerceIn(0, 100)
            activity.saveNovelProgress(page, progressValue)
            logcat(LogPriority.DEBUG) { "NovelViewer: Saving progress $progressValue% for chapter" }
        }
    }

    /**
     * Persists progress for the chapter currently being spoken by TTS based on
     * chunk index. The scroll-based save path does not fire when the activity
     * is in the background (no scroll events), so TTS sessions running under
     * the foreground service would lose progress until the user returns. This
     * hook runs on every chunk advance and is independent of scroll.
     */
    private var lastSavedTtsChunkIndex: Int = -1

    /** True when TTS autoplay is speaking the chapter currently on screen. */
    private fun isTtsDrivingVisibleChapter(): Boolean =
        ttsController.isTtsAutoPlay &&
            !ttsController.ttsPaused &&
            ttsController.ttsPlaybackChapterId != null &&
            loadedChapters.getOrNull(currentChapterIndex)?.chapter?.chapter?.id == ttsController.ttsPlaybackChapterId

    private fun saveTtsProgressForChunk(chunkIndex: Int) {
        if (chunkIndex == lastSavedTtsChunkIndex) return
        lastSavedTtsChunkIndex = chunkIndex
        val total = ttsController.ttsChunks.size
        if (total <= 0) return
        // Prefer the chapter id over the index: trimming read chapters shifts indices, so an id
        // lookup can't save progress against the wrong chapter if the index is momentarily stale.
        val loaded = (
            ttsController.ttsPlaybackChapterId?.let { id ->
                loadedChapters.firstOrNull { it.chapter.chapter.id == id }
            } ?: loadedChapters.getOrNull(ttsController.ttsPlaybackChapterIndex)
            ) ?: return
        val page = loaded.chapter.pages?.firstOrNull() ?: return
        val percent = (((chunkIndex + 1) * 100f) / total).roundToInt().coerceIn(0, 100)
        activity.saveNovelProgress(page, percent)
        // Keep the slider in sync with TTS when the spoken chapter is on screen, since the scroll
        // path is suppressed for it (see isTtsDrivingVisibleChapter).
        if (isTtsDrivingVisibleChapter()) activity.onNovelProgressChanged(percent / 100f)
    }

    private fun shouldAutoMarkShortChapter(page: ReaderPage?): Boolean {
        if (!preferences.novelMarkShortChapterAsRead.get()) return false
        val chapter = page?.chapter?.chapter ?: return false
        // A search jump sets last_page_read to the match, but a chapter that fits on screen is still read whole.
        return !chapter.read && (chapter.lastPageRead <= 0 || activity.viewModel.isSearchJumpChapter(chapter.id))
    }

    private fun syncShortChapterProgressIfNeeded() {
        val page = currentPage ?: return
        if (!shouldAutoMarkShortChapter(page)) return
        if (page.status != Page.State.Ready || page.text.isNullOrBlank()) return

        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return
        // Don't mark while the block still shows empty layout (text set hasn't completed yet).
        if (!loaded.isTextSet) return
        val textHeight = loaded.block.container.height
        if (textHeight <= 0 || textHeight > scrollView.height) return

        lastSavedProgress = 1f
        saveProgress(1f)
        activity.onNovelProgressChanged(1f)

        // Trigger infinite scroll append manually.
        val onLastLoaded = currentChapterIndex == (loadedChapters.size - 1).coerceAtLeast(0)
        if (preferences.novelInfiniteScroll.get() && !ttsController.isTtsAutoPlay && onLastLoaded) {
            loadNextChapterIfAvailable()
        }
    }

    private fun updateCurrentChapterFromScroll(scrollY: Int, persist: Boolean = true) {
        if (loadedChapters.size <= 1) return

        // Find the FIRST chapter whose text has not yet been completely scrolled past.
        // By using the block bottom (not headerView.top), the separator belongs to neither chapter:
        // while the separator is visible, scrollY is below prev chapter's text and above next
        // chapter's text → next chapter is detected (progress = 0% since scrollY < textTop).
        for ((index, loaded) in loadedChapters.withIndex()) {
            if (loaded.block.container.bottom > scrollY) {
                if (currentChapterIndex != index) {
                    onChapterChanged(oldIndex = currentChapterIndex, newIndex = index, persist = persist)
                }
                break
            }
        }
    }

    // [persist] false only selects the chapter: nothing is marked read and a pending save still lands.
    private fun onChapterChanged(oldIndex: Int, newIndex: Int, persist: Boolean = true) {
        val now = System.currentTimeMillis()
        if (now - lastChapterSwitchTime < 50L) return
        lastChapterSwitchTime = now

        currentChapterIndex = newIndex

        // Drop any debounced save still pending for the outgoing chapter, currentPage is about to
        // advance and the old progress must not be written against the new chapter's page.
        if (persist) {
            progressSaveJob?.cancel()
            pendingSave = null
        }

        val initialProgress = if (newIndex > oldIndex) 0f else 1f
        lastSavedProgress = initialProgress
        awaitingFirstScrollSample = true
        chapterEntryTime = now

        if (persist) {
            NovelProgress.forwardChaptersToMarkRead(oldIndex, newIndex, loadedChapters.size).forEach { idx ->
                loadedChapters.getOrNull(idx)?.chapter?.pages?.firstOrNull()?.let { page ->
                    activity.saveNovelProgress(page, 100)
                    logcat(LogPriority.DEBUG) {
                        "NovelViewer: Marking chapter $idx as 100% (moved forward)"
                    }
                }
            }
        }

        val loadedChapter = loadedChapters.getOrNull(newIndex) ?: return
        loadedChapter.chapter.pages?.firstOrNull()?.let { page ->
            currentPage = page
            activity.viewModel.setNovelVisibleChapter(loadedChapter.chapter.chapter)
            activity.onPageSelected(page, persistProgress = persist)
            logcat(LogPriority.DEBUG) {
                "NovelViewer: Chapter changed from index $oldIndex to $newIndex (${loadedChapter.chapter.chapter.name})"
            }
            activity.onNovelProgressChanged(initialProgress)
        }
    }

    private fun loadNextChapterIfAvailable() {
        val anchor = loadedChapters.getOrNull(currentChapterIndex)?.chapter
            ?: currentChapters?.currChapter ?: run {
            logcat(LogPriority.ERROR) {
                "NovelViewer: loadNext failed, no anchor (loadedCount=${loadedChapters.size})"
            }
            inlineFeedback.showInlineError(
                activity.stringResource(TDMR.strings.novel_error_no_anchor_chapter),
                isPrepend = false,
            )
            return
        }

        if (isLoadingNext) {
            logcat(LogPriority.DEBUG) { "NovelViewer: loadNext ignored, already loading" }
            return
        }
        isLoadingNext = true
        logcat(LogPriority.DEBUG) {
            "NovelViewer: loadNext starting from anchor=${anchor.chapter.id}/${anchor.chapter.name}"
        }

        val retry = {
            nextLoadRequiresManualRetry = false
            loadNextChapterIfAvailable()
        }
        var loadFailed = false

        scope.launch {
            try {
                val preparedChapter = activity.viewModel.prepareNextChapterForInfiniteScroll(anchor) ?: run {
                    logcat(LogPriority.WARN) { "NovelViewer: No next chapter after ${anchor.chapter.name}" }
                    // Surface once, then latch so the scroll listener stops re-triggering.
                    if (!reachedNovelEnd) {
                        inlineFeedback.showInlineError(
                            activity.stringResource(TDMR.strings.novel_error_no_next_chapter_available),
                            isPrepend = false,
                        )
                    }
                    reachedNovelEnd = true
                    return@launch
                }
                logcat(LogPriority.DEBUG) {
                    "NovelViewer: prepared next=${preparedChapter.chapter.id}/${preparedChapter.chapter.name}"
                }

                if (loadedChapters.any { it.chapter.chapter.id == preparedChapter.chapter.id }) {
                    logcat(LogPriority.DEBUG) {
                        "NovelViewer: next chapter ${preparedChapter.chapter.id} already loaded"
                    }
                    return@launch
                }
                val page = preparedChapter.pages?.firstOrNull() ?: run {
                    val prepareError = (preparedChapter.state as? ReaderChapter.State.Error)?.error
                    logcat(LogPriority.ERROR) {
                        "NovelViewer: No page in prepared next chapter, prepareError=$prepareError"
                    }
                    loadFailed = true
                    if (prepareError != null) {
                        inlineFeedback.showInlineError(prepareError, isPrepend = false, onRetry = retry)
                    } else {
                        inlineFeedback.showInlineError(
                            activity.stringResource(TDMR.strings.novel_error_no_page_in_next_chapter),
                            isPrepend = false,
                            onRetry = retry,
                        )
                    }
                    return@launch
                }
                val loader = page.chapter.pageLoader ?: run {
                    logcat(LogPriority.ERROR) { "NovelViewer: No loader for next chapter" }
                    loadFailed = true
                    inlineFeedback.showInlineError(
                        activity.stringResource(TDMR.strings.novel_error_no_loader_next_chapter),
                        isPrepend = false,
                        onRetry = retry,
                    )
                    return@launch
                }

                inlineFeedback.showInlineLoading(isPrepend = false)
                logcat(LogPriority.DEBUG) {
                    "NovelViewer: loading page for next ${preparedChapter.chapter.id}, state=${page.status}"
                }

                val loadError: Throwable? = try {
                    val loaded = awaitPageText(page = page, loader = loader, timeoutMs = 30_000)
                    if (loaded) {
                        null
                    } else {
                        (page.status as? Page.State.Error)?.error
                            ?: Exception(activity.stringResource(TDMR.strings.novel_error_couldnt_load_next_chapter))
                    }
                } catch (_: TimeoutCancellationException) {
                    logcat(LogPriority.ERROR) { "NovelViewer: Timed out loading next chapter page after 30s" }
                    java.util.concurrent.TimeoutException(
                        activity.stringResource(TDMR.strings.novel_error_timeout_next_chapter),
                    )
                } catch (_: CancellationException) {
                    logcat(LogPriority.DEBUG) { "NovelViewer: loadNext cancelled" }
                    return@launch
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR) { "NovelViewer: Error loading next chapter page: ${e.message}" }
                    e
                }

                if (loadError != null) {
                    loadFailed = true
                    inlineFeedback.showInlineError(
                        loadError,
                        isPrepend = false,
                        onRetry = retry,
                    )
                    return@launch
                }

                logcat(LogPriority.DEBUG) { "NovelViewer: appending chapter ${preparedChapter.chapter.id}" }
                displayChapter(preparedChapter, page)
                logcat(LogPriority.INFO) {
                    "NovelViewer: Successfully appended next chapter ${preparedChapter.chapter.name}"
                }
            } finally {
                inlineFeedback.hideInlineLoading()
                isLoadingNext = false
                // displayChapter's own usability check can still set this back to true afterward.
                nextLoadRequiresManualRetry = loadFailed
            }
        }
    }

    private suspend fun awaitPageText(
        page: ReaderPage,
        loader: eu.kanade.tachiyomi.ui.reader.loader.PageLoader,
        timeoutMs: Long,
    ): Boolean = NovelPageLoader.awaitPageText("NovelViewer", page, loader, timeoutMs, scope)

    // A gone view keeps its last laid out height
    private fun View.visibleHeight(): Int = if (isVisible) height else 0

    private fun reloadContent() {
        activity.runOnUiThread {
            currentChapters?.let {
                // Only the current chapter is rendered again, so a start waiting on another rendered or
                // appending chapter would never fire. Without infinite scroll the chapter it waits on is
                // the one the activity is loading, which still arrives through setChapters.
                val pendingChapterId = pendingTtsStart?.chapterId
                if (pendingChapterId != null &&
                    pendingChapterId != it.currChapter.chapter.id &&
                    (
                        preferences.novelInfiniteScroll.get() ||
                            loadedChapters.any { c -> c.chapter.chapter.id == pendingChapterId }
                        )
                ) {
                    stopTts()
                }
                clearChapters()
                setChapters(it)
            }
        }
    }

    // Keeps the paragraph at the top of the screen in place while separators above it change height
    private fun applySeparatorVisibility() {
        val visible = !preferences.novelHideChapterSeparator.get()
        val separators = loadedChapters.mapNotNull { it.separatorView }
        if (separators.all { it.isVisible == visible }) return
        val scrollY = scrollView.scrollY
        // A gone view keeps the bounds of its last layout, so only a shown one can anchor
        val anchor = (0 until contentContainer.childCount)
            .map(contentContainer::getChildAt)
            .firstOrNull { it.isVisible && it !in separators && it.bottom > scrollY }
        val anchorOffset = anchor?.let { scrollY - it.top } ?: 0
        separators.forEach { it.isVisible = visible }

        separatorToggleGuard?.let(scrollView::removeCallbacks)
        // Lifted after the restore below, or on a timeout when no draw comes (the pre-draw
        // listener is dropped if the view detaches), so tracking can't stay blocked
        val release = object : Runnable {
            override fun run() {
                if (separatorToggleGuard === this) separatorToggleGuard = null
            }
        }
        separatorToggleGuard = release
        scrollView.postDelayed(release, SEPARATOR_GUARD_TIMEOUT_MS)
        scrollView.doOnPreDraw {
            if (anchor != null && anchor.parent === contentContainer) {
                scrollView.scrollTo(0, anchor.top + anchorOffset)
            }
            // The guard kept the scroll listener from following the restore, so the chapter now at
            // the top is picked here; progress saves stay off until the guard is released.
            updateCurrentChapterFromScroll(scrollView.scrollY, persist = false)
            scrollView.removeCallbacks(release)
            scrollView.post(release)
        }
    }

    private fun observePreferences() {
        NovelTextViewPreferenceObserver(
            preferences = preferences,
            scope = scope,
            onStylePrefChanged = ::refreshAllChapterStyles,
            onContentReloadRequested = ::reloadContent,
            onSeparatorVisibilityChanged = ::applySeparatorVisibility,
            onTtsSettingsChanged = {
                if (ttsController.ttsInitialized) ttsController.applySettings()
                narration.onSpeedPreferenceChanged()
            },
            onTtsImageModeChanged = ::restartTtsForImageModeChange,
        ).observe()
    }

    private fun applyNovelScrollbarSettings() {
        scrollView.isVerticalScrollBarEnabled = false
        scrollView.isHorizontalScrollBarEnabled = false
        scrollView.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        scrollView.isScrollbarFadingEnabled = false
        scrollView.layoutDirection = View.LAYOUT_DIRECTION_LTR
        contentContainer.layoutDirection = View.LAYOUT_DIRECTION_LTR
    }

    private fun createSelectableTextView(): TextView {
        return TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            applyTextSelectionPreference(this)

            if (preferences.novelTextSelectable.get()) {
                if (preferences.novelForceDictionaryAction.get() &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ) {
                    setTextClassifier(ContextMenuUtils.createDictionaryTextClassifier(activity))
                } else {
                    setTextClassifier(android.view.textclassifier.TextClassifier.NO_OP)
                }
            }

            // Set custom action mode callback for text selection
            if (preferences.novelTextSelectable.get()) {
                customSelectionActionModeCallback = object : android.view.ActionMode.Callback {
                    override fun onCreateActionMode(mode: android.view.ActionMode, menu: Menu): Boolean {
                        val rememberItem = menu.add(
                            Menu.NONE,
                            1,
                            Menu.NONE,
                            activity.stringResource(TDMR.strings.action_remember),
                        )
                        rememberItem.setIcon(android.R.drawable.ic_menu_save)
                        rememberItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                        return true
                    }

                    override fun onPrepareActionMode(mode: android.view.ActionMode, menu: Menu): Boolean {
                        return false
                    }

                    override fun onActionItemClicked(mode: android.view.ActionMode, item: MenuItem): Boolean {
                        return when (item.itemId) {
                            1 -> {
                                onRememberSelectedText()
                                mode.finish()
                                true
                            }
                            else -> false
                        }
                    }

                    override fun onDestroyActionMode(mode: android.view.ActionMode) {
                    }
                }
            }
        }
    }

    private fun createChapterBlock(): ChapterTextBlock =
        ChapterTextBlock(activity) { createSelectableTextView().also(::applyTextViewStyles) }

    private fun applyTextSelectionPreference(textView: TextView) {
        val selectable = preferences.novelTextSelectable.get()
        textView.setTextIsSelectable(selectable)
        textView.linksClickable = false
        if (!selectable) {
            textView.movementMethod = LinkOnlyMovementMethod
        } else {
            // Explicitly set the movement method required for text selection
            textView.movementMethod = android.text.method.ArrowKeyMovementMethod.getInstance()
        }
    }

    private fun refreshAllChapterStyles() {
        loadedChapters.forEach { loaded ->
            if (loaded.isLoaded) {
                loaded.block.chunkViews.forEach(::applyTextViewStyles)
            }
        }
        themedChrome.forEach { (view, role) -> applyChromeColor(view, role) }
        applyBackgroundColor()
    }

    private class PendingTtsStart(
        val chapterId: Long?,
        val fromViewport: Boolean,
        val point: Pair<Float, Int>? = null,
        val textTarget: Pair<Long, Int>? = null,
        val alignToSentence: Boolean? = null,
    )

    // A TTS start waiting for this chapter's text to render.
    private var pendingTtsStart: PendingTtsStart? = null

    // The chapter on screen when a start had to wait for TTS to initialize.
    private var pendingInitStartChapterId: Long? = null

    // A dragged start waiting for TTS to initialize: the text position when it was already resolvable,
    // otherwise the content point. Kept as text so a layout change meanwhile does not move it.
    private var pendingTtsPoint: Pair<Float, Int>? = null
    private var pendingTtsTextTarget: Pair<Long, Int>? = null
    private var deferredStartGeneration = -1
    private var pendingTtsAlignToSentence: Boolean? = null

    private val pendingTtsAutoStart: Boolean get() = pendingTtsStart != null

    // Bumped by stopTts and every start, so a deferred start only runs for the request that made it.
    private var ttsStartGeneration = 0

    private fun deferTtsStart(
        target: LoadedChapter?,
        fromViewport: Boolean,
        point: Pair<Float, Int>? = null,
        textTarget: Pair<Long, Int>? = null,
        alignToSentence: Boolean? = null,
    ) {
        if (target?.isTextSet == true) {
            logcat(LogPriority.WARN) { "TTS: chapter rendered no text, stopping" }
            stopTts()
            return
        }
        val chapterId = target?.chapter?.chapter?.id
            ?: currentPage?.chapter?.chapter?.id
            ?: currentChapters?.currChapter?.chapter?.id
        pendingTtsStart = PendingTtsStart(chapterId, fromViewport, point, textTarget, alignToSentence)
    }

    // Set when an inf-scroll TTS handoff found nothing prefetched and kicked a prefetch.
    // The prefetch completion retries the handoff.
    private var pendingTtsHandoffAfterPrefetch = false

    @Volatile private var handoffState: TtsHandoffState<LoadedChapter> = TtsHandoffState.Idle

    private val ttsController = TtsController(
        context = activity,
        preferences = preferences,
        scope = scope,
        callbacks = object : TtsController.Callbacks {
            override fun onInitialized(pendingRequest: TtsController.StartRequest?) {
                when (pendingRequest) {
                    TtsController.StartRequest.NORMAL -> startTts()
                    TtsController.StartRequest.VIEWPORT -> {
                        val point = pendingTtsPoint
                        val textTarget = pendingTtsTextTarget
                        val align = pendingTtsAlignToSentence
                        pendingTtsPoint = null
                        pendingTtsTextTarget = null
                        pendingTtsAlignToSentence = null
                        startTtsFromPoint(point, textTarget, align)
                    }
                    null -> {}
                }
            }

            override fun getCurrentPage(): ReaderPage? = currentPage

            override fun onHighlightChunk(chunkIndex: Int, chunk: String, startOffset: Int, paragraphIndex: Int) {
                applyTtsHighlight(chunk, startOffset, paragraphIndex)
                saveTtsProgressForChunk(chunkIndex)
            }

            override fun onClearHighlights() {
                clearAllTtsHighlights()
            }

            override fun onLastChunkDone() {
                // A read-from-here waiting for its overlay lookup replaces the automatic handoff.
                if (deferredStartGeneration == ttsStartGeneration) return
                syncCurrentChapterIndexWithCurrentPage()
                loadNextChapterForTts(currentChapterIndex)
            }

            override fun runOnUiThread(action: () -> Unit) {
                activity.runOnUiThread(action)
            }
        },
    )

    private val ttsSpans = mutableListOf<Pair<Spannable, Any>>()

    // Offset maps between the rendered chapter text and the text TTS actually speaks, which
    // differs when images are announced (see TtsImageAnnouncement). Keyed to the playback chapter
    // and to the rendered text they were built from: a re-render (translation, reload) changes
    // fullText, so a map against the old text would highlight stale ranges.
    private var ttsSpokenChapterId: Long? = null
    private var ttsSpoken: TtsImageAnnouncement.SpokenText? = null
    private var ttsSpokenSourceText: String? = null

    /** Builds the text to speak for [target], caching the offset map for highlight conversions. */
    private fun spokenTtsText(target: LoadedChapter, text: String): String {
        val spoken = TtsImageAnnouncement.build(text, preferences.novelTtsReadImages.get()) { index ->
            target.block.imageAlts.getOrNull(index)
        }
        ttsSpoken = spoken
        ttsSpokenChapterId = target.chapter.chapter.id
        ttsSpokenSourceText = text
        return spoken?.text ?: text
    }

    /** The cached offset map for the playback chapter, or null when the rendered [text] changed since it was built. */
    private fun ttsSpokenForPlayback(text: String): TtsImageAnnouncement.SpokenText? =
        ttsSpoken?.takeIf {
            ttsSpokenChapterId == ttsController.ttsPlaybackChapterId && ttsSpokenSourceText == text
        }

    /**
     * The image-announcement mode changed mid-playback: rebuild the spoken text and restart from
     * the current paragraph. Paragraph indexes are newline-based and announcements are inline, so
     * the index carries over between modes. No-op when nothing is playing or the chapter has no
     * images (a restart would otherwise jump back to the paragraph start for no audible change).
     */
    private fun restartTtsForImageModeChange() {
        if (narration.sessionActive) return
        if (ttsController.ttsChunks.isEmpty()) return
        if (!ttsController.isSpeaking() && !ttsController.isPaused()) return
        val chapterId = ttsController.ttsPlaybackChapterId ?: return
        // The playback chapter must still be loaded: an index-selected substitute would speak
        // different content under the retained chapter id (an append's cleanup can remove the
        // paused playback chapter without stopping TTS).
        val target = loadedChapters.firstOrNull { it.chapter.chapter.id == chapterId } ?: return
        if (!target.isLoaded || !target.isTextSet) return
        val text = target.block.fullText?.takeIf { it.isNotEmpty() } ?: return
        if (!text.contains(TtsImageAnnouncement.IMAGE_CHAR)) return
        val wasPaused = ttsController.isPaused()
        val paragraphIndex = ttsController.getParagraphProgress().first
        val spokenText = spokenTtsText(target, text)
        ttsController.ttsViewportParagraphIndex = paragraphIndex
        ttsController.hasViewportStartOverride = true
        ttsController.speak(
            spokenText,
            chapterIndex = loadedChapters.indexOf(target),
            chapterId = chapterId,
            stayPaused = wasPaused,
        )
    }

    /** Must be called on the UI thread. */
    private fun clearTtsSpansInLoadedChapters() {
        ttsSpans.forEach { (spannable, span) -> spannable.removeSpan(span) }
        ttsSpans.clear()
    }

    private fun clearAllTtsHighlights() {
        activity.runOnUiThread { clearTtsSpansInLoadedChapters() }
    }

    private fun applyTtsHighlight(chunk: String, startOffset: Int, paragraphIndex: Int) {
        activity.runOnUiThread {
            clearTtsSpansInLoadedChapters()

            val targetLoaded = (
                ttsController.ttsPlaybackChapterId?.let { id ->
                    loadedChapters.firstOrNull { it.chapter.chapter.id == id }
                } ?: loadedChapters.getOrNull(ttsController.ttsPlaybackChapterIndex)
                ) ?: return@runOnUiThread
            if (!targetLoaded.isLoaded || !targetLoaded.isTextSet) return@runOnUiThread
            val block = targetLoaded.block
            val text = block.fullText ?: return@runOnUiThread

            // The spoken text has image announcements inserted, so map the spoken range back
            // onto the rendered text; without announcements the offsets already match. The map
            // is dropped when the rendered text changed since it was built (translation, reload),
            // so the highlight falls back to locating the chunk in the current rendering.
            val spoken = ttsSpokenForPlayback(text)
            val (startIndex, endIndex) = if (spoken != null) {
                val spokenStart = startOffset.coerceAtLeast(0)
                spoken.toSourceOffset(spokenStart) to
                    // Range-end conversion: a chunk ending inside an image announcement still
                    // highlights the image character instead of collapsing to an empty range.
                    spoken.toSourceEndOffset(spokenStart + chunk.length).coerceAtMost(text.length)
            } else {
                val chunkStartIndex = text.indexOf(chunk, startOffset.coerceAtLeast(0))
                // The paragraph fallback only stands in for a chunk that is the whole paragraph;
                // otherwise every chunk of a long paragraph would light up the entire paragraph.
                when {
                    chunkStartIndex >= 0 ->
                        chunkStartIndex to (chunkStartIndex + chunk.length).coerceAtMost(text.length)
                    ttsController.ttsChunkParagraphIndexes.count { it == paragraphIndex } == 1 ->
                        block.paragraphBoundsByNewline().getOrNull(paragraphIndex)
                            ?: return@runOnUiThread
                    else -> return@runOnUiThread
                }
            }
            highlightRange(block, startIndex, endIndex)
        }
    }

    private fun highlightRange(block: ChapterTextBlock, startIndex: Int, endIndex: Int) {
        run {
            val highlightColor = preferences.novelTtsHighlightColor.get()
            val highlightTextColor = preferences.novelTtsHighlightTextColor.get()
            val highlightStyle = preferences.novelTtsHighlightStyle.get()
            val keepInView = preferences.novelTtsKeepHighlightInView.get()

            var firstChunkView: TextView? = null
            var firstChunkLocalStart = 0
            for ((i, chunkView) in block.chunkViews.withIndex()) {
                val chunkStart = block.chunkStarts.getOrNull(i) ?: break
                val chunkEnd = chunkStart + chunkView.text.length
                if (chunkEnd <= startIndex) continue
                if (chunkStart >= endIndex) break
                val spanned = chunkView.text as? android.text.Spannable ?: continue
                val localStart = (startIndex - chunkStart).coerceAtLeast(0)
                val localEnd = (endIndex - chunkStart).coerceAtMost(spanned.length)
                if (localEnd <= localStart) continue
                if (firstChunkView == null) {
                    firstChunkView = chunkView
                    firstChunkLocalStart = localStart
                }
                when (highlightStyle) {
                    "underline" -> {
                        val span = UnderlineSpan()
                        spanned.setSpan(span, localStart, localEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ttsSpans.add(spanned to span)
                    }
                    "outline" -> {
                        val outline = RoundedOutlineSpan(highlightColor)
                        spanned.setSpan(outline, localStart, localEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ttsSpans.add(spanned to outline)
                    }
                    else -> {
                        val background = BackgroundColorSpan(highlightColor)
                        val foreground = ForegroundColorSpan(highlightTextColor)
                        spanned.setSpan(background, localStart, localEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        spanned.setSpan(foreground, localStart, localEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ttsSpans.add(spanned to background)
                        ttsSpans.add(spanned to foreground)
                    }
                }
            }

            if (keepInView) {
                val scrollTarget = firstChunkView ?: return
                val localStart = firstChunkLocalStart
                fun doScroll() {
                    val layout = scrollTarget.layout ?: return
                    val line = layout.getLineForOffset(localStart.coerceAtMost(layout.text.length - 1).coerceAtLeast(0))
                    val targetInChunk = layout.getLineTop(line)
                    val targetInScroll =
                        block.container.top + scrollTarget.top + targetInChunk - (scrollView.height / 3)
                    scrollView.smoothScrollTo(0, targetInScroll.coerceAtLeast(0))
                }
                if (scrollTarget.layout != null) doScroll() else scrollTarget.post { doScroll() }
            }
        }
    }

    // region Find in chapter (TextView path)

    private class FindMatch(
        val block: ChapterTextBlock,
        val view: TextView,
        val start: Int,
        val end: Int,
    )

    private var findQuery: String? = null
    private val findMatches = mutableListOf<FindMatch>()
    private var findCurrent = -1
    private val findSpans = mutableListOf<Pair<Spannable, Any>>()

    /**
     * Searches [query] case-insensitively in the current chapter and jumps to the first match.
     * Reports the result through [ReaderActivity.onNovelFindResult].
     */
    override fun searchInChapter(query: String) {
        activity.runOnUiThread {
            val q = query.trim()
            if (q.isEmpty()) {
                clearFind()
                return@runOnUiThread
            }
            if (q != findQuery) {
                rebuildFindMatches(q)
            }
            if (findMatches.isEmpty()) {
                activity.onNovelFindResult(0, -1)
            } else if (findCurrent == -1) {
                goToFindMatch(0)
            } else {
                applyFindHighlight()
                activity.onNovelFindResult(findMatches.size, findCurrent)
            }
        }
    }

    override fun findNext() {
        activity.runOnUiThread {
            if (findMatches.isEmpty()) return@runOnUiThread
            goToFindMatch((findCurrent + 1) % findMatches.size)
        }
    }

    override fun findPrevious() {
        activity.runOnUiThread {
            if (findMatches.isEmpty()) return@runOnUiThread
            goToFindMatch((findCurrent - 1 + findMatches.size) % findMatches.size)
        }
    }

    override fun clearFind() {
        activity.runOnUiThread {
            clearFindSpans()
            findMatches.clear()
            findCurrent = -1
            findQuery = null
            activity.onNovelFindResult(0, -1)
        }
    }

    /** Drops stale find state when chapter content changes underneath (load, translation). */
    private fun resetFindState() {
        clearFindSpans()
        findMatches.clear()
        findCurrent = -1
        findQuery = null
    }

    /**
     * Re-runs the active query after the current chapter's text is replaced (for example when a
     * translation finishes) without moving the reader away from the match it was already on.
     */
    private fun refreshFindForCurrentChapter() {
        val q = findQuery ?: return
        val previous = findCurrent
        rebuildFindMatches(q)
        if (findMatches.isEmpty()) {
            activity.onNovelFindResult(0, -1)
            return
        }
        findCurrent = if (previous in findMatches.indices) previous else 0
        applyFindHighlight()
        activity.onNovelFindResult(findMatches.size, findCurrent)
    }

    private fun rebuildFindMatches(q: String) {
        clearFindSpans()
        findMatches.clear()
        findCurrent = -1
        findQuery = q

        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return
        if (!loaded.isLoaded) return

        loaded.block.chunkViews.forEach { view ->
            val text = view.text?.toString() ?: return@forEach
            if (text.isEmpty()) return@forEach
            var idx = text.indexOf(q, ignoreCase = true)
            while (idx != -1) {
                findMatches.add(FindMatch(loaded.block, view, idx, idx + q.length))
                idx = text.indexOf(q, startIndex = idx + q.length, ignoreCase = true)
            }
        }
    }

    private fun goToFindMatch(index: Int) {
        findCurrent = index
        applyFindHighlight()
        scrollToFindMatch(findMatches[index])
        activity.onNovelFindResult(findMatches.size, findCurrent)
    }

    private fun applyFindHighlight() {
        clearFindSpans()
        val allColor = 0x59FF9800.toInt()
        val currentColor = 0xF0FF9800.toInt()
        findMatches.forEachIndexed { i, match ->
            val spannable = spannableOf(match.view) ?: return@forEachIndexed
            val start = match.start.coerceAtMost(spannable.length)
            val end = match.end.coerceAtMost(spannable.length)
            if (end <= start) return@forEachIndexed
            val span = BackgroundColorSpan(if (i == findCurrent) currentColor else allColor)
            spannable.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            findSpans.add(spannable to span)
        }
    }

    private fun spannableOf(view: TextView): Spannable? {
        val current = view.text ?: return null
        if (current is Spannable) return current
        view.setText(SpannableString(current), TextView.BufferType.SPANNABLE)
        return view.text as? Spannable
    }

    private fun clearFindSpans() {
        findSpans.forEach { (spannable, span) -> spannable.removeSpan(span) }
        findSpans.clear()
    }

    private fun scrollToFindMatch(match: FindMatch) {
        val scrollTarget = match.view
        val localStart = match.start
        fun doScroll() {
            val layout = scrollTarget.layout ?: return
            if (layout.text.isEmpty()) return
            val line = layout.getLineForOffset(localStart.coerceAtMost(layout.text.length - 1).coerceAtLeast(0))
            val targetInChunk = layout.getLineTop(line)
            val targetInScroll =
                match.block.container.top + scrollTarget.top + targetInChunk - (scrollView.height / 3)
            scrollView.smoothScrollTo(0, targetInScroll.coerceAtLeast(0))
        }
        if (scrollTarget.layout != null) doScroll() else scrollTarget.post { doScroll() }
    }

    // endregion

    private var pendingNarrationChapterId: Long? = null
    private var narrationHandoffJob: Job? = null
    private class PendingNarrationStart(
        val chapterId: Long,
        val offset: Int?,
        val point: Pair<Float, Int>?,
        val generation: Int,
        val pauses: Int,
    )

    private var pendingNarrationOffset: PendingNarrationStart? = null
    private var pauseGeneration = 0

    private val narration: TextViewNarration = TextViewNarration(
        context = activity,
        scope = scope,
        preferences = preferences,
        localSource = { activity.viewModel.source as? tachiyomi.source.local.LocalNovelSource },
        host = object : TextViewNarration.Host {
            override fun locate(chapterId: Long, texts: List<String?>): List<IntRange?>? {
                val loaded = loadedChapters.firstOrNull { it.chapter.chapter.id == chapterId } ?: return null
                if (!loaded.isLoaded || !loaded.isTextSet) return null
                val fullText = loaded.block.fullText ?: return null
                var from = 0
                return texts.map { text ->
                    when {
                        text == null -> null
                        text == TextViewNarration.WHOLE_DOCUMENT -> fullText.indices.takeUnless { it.isEmpty() }
                        else -> findNarrationText(fullText, text, from)?.also { from = it.last + 1 }
                    }
                }
            }

            override fun highlight(chapterId: Long, range: IntRange) {
                if (!preferences.novelTtsEnableHighlight.get()) return
                val loaded = loadedChapters.firstOrNull { it.chapter.chapter.id == chapterId } ?: return
                if (!loaded.isLoaded || !loaded.isTextSet) return
                clearTtsSpansInLoadedChapters()
                highlightRange(loaded.block, range.first, range.last + 1)
            }

            override fun clearHighlight() = clearAllTtsHighlights()

            override fun textLength(chapterId: Long): Int? =
                loadedChapters.firstOrNull { it.chapter.chapter.id == chapterId }?.block?.fullText?.length

            override fun onParReached(chapterId: Long, range: IntRange) {
                val loaded = loadedChapters.firstOrNull { it.chapter.chapter.id == chapterId } ?: return
                val length = loaded.block.fullText?.length?.takeIf { it > 0 } ?: return
                val page = loaded.chapter.pages?.firstOrNull() ?: return
                val progress = scrollProgressOfOffset(loaded, range.first)
                val percent = (progress?.let(NovelProgress::progressToPercent) ?: (range.first * 100 / length))
                    .coerceIn(0, 100)
                val allowance = if (narration.takeUserSeek(chapterId)) 100 else 10
                activity.saveNovelProgress(page, percent, allowance)
                // A later flush of this chapter must not send the scroll position from before the checkpoint.
                if (pendingSave?.first?.chapter === page.chapter) {
                    progressSaveJob?.cancel()
                    pendingSave = null
                }
                if (currentPage?.chapter === page.chapter) lastSavedProgress = progress ?: (percent / 100f)
            }

            override fun onChapterEnded(chapterId: Long) = handoffNarrationToNextChapter(chapterId)

            override fun onSessionChanged() = activity.onNarrationStateChanged()
        },
    )

    // Rendering may rewrite quotes and whitespace, so match the words and ignore what lies between them.
    private fun findNarrationText(fullText: String, text: String, from: Int): IntRange? {
        val words = text.split(NARRATION_SEPARATOR).filter { it.isNotEmpty() }
        if (words.isEmpty() || from >= fullText.length) return null
        // Whole words only, so a fragment "he" does not match inside "the".
        // Case-insensitive, since the reader may render the text with its case changed (forced lowercase).
        val pattern = Regex(
            words.joinToString(NARRATION_SEPARATOR.pattern) { Regex.escape(it) },
            RegexOption.IGNORE_CASE,
        )
        var found = pattern.find(fullText, from.coerceAtLeast(0))
        while (found != null && !found.range.isWholeWordIn(fullText)) {
            found = pattern.find(fullText, found.range.first + 1)
        }
        val match = found?.range ?: return null
        var start = match.first
        var end = match.last
        while (start > from && fullText[start - 1].isNarrationPunctuation()) start--
        while (end + 1 < fullText.length && fullText[end + 1].isNarrationPunctuation()) end++
        return start..end
    }

    private fun Char.isNarrationPunctuation() = !isWhitespace() && !isLetterOrDigit()

    private fun IntRange.isWholeWordIn(text: String): Boolean {
        val before = text.getOrNull(first - 1)
        val after = text.getOrNull(last + 1)
        return !(before != null && before.isSpacedWordChar() && text[first].isSpacedWordChar()) &&
            !(after != null && after.isSpacedWordChar() && text[last].isSpacedWordChar())
    }

    private fun Char.isSpacedWordChar() = isLetterOrDigit() && Character.UnicodeScript.of(code) !in UNSPACED_SCRIPTS

    private fun currentNarrationTarget(): LoadedChapter? {
        syncCurrentChapterIndexWithCurrentPage()
        return loadedChapters.getOrNull(currentChapterIndex) ?: loadedChapters.firstOrNull()
    }

    private fun startNarration(
        target: LoadedChapter? = currentNarrationTarget(),
        startOffset: Int? = null,
        handoff: Boolean = false,
    ) {
        target ?: return
        if (!handoff) {
            activity.cancelHandoffNavigation()
            cancelNarrationHandoff()
        }
        if (isNarrationBlocked()) {
            narration.stop()
            return
        }
        if (ttsController.isTtsAutoPlay || ttsController.isSpeaking() || ttsController.isPaused() ||
            ttsController.pendingStartRequest != null
        ) {
            ttsController.stop()
        }
        currentChapterIndex = loadedChapters.indexOf(target).coerceAtLeast(0)
        // Chapter handoffs advance from the current page's chapter, so it must be the one narrated.
        if (currentPage?.chapter !== target.chapter) {
            target.chapter.pages?.firstOrNull()?.let { page ->
                progressSaveJob?.cancel()
                pendingSave = null
                lastSavedProgress = 0f
                awaitingFirstScrollSample = true
                currentPage = page
                activity.viewModel.setNovelVisibleChapter(target.chapter.chapter)
                activity.onPageSelected(page)
            }
        }
        narration.play(
            chapterId = target.chapter.chapter.id ?: return,
            chapterUrl = target.chapter.chapter.url,
            html = target.chapter.pages?.firstOrNull()?.text,
            startOffset = startOffset,
            keepPause = handoff,
        )
    }

    private fun stopNarrationForTts() {
        cancelNarrationHandoff()
        if (narration.sessionActive) narration.stop()
    }

    private fun cancelNarrationHandoff() {
        if (pendingNarrationChapterId != null || narrationHandoffJob != null) activity.cancelHandoffNavigation()
        pendingNarrationChapterId = null
        narrationHandoffJob?.cancel()
        narrationHandoffJob = null
    }

    private fun handoffNarrationToNextChapter(endedChapterId: Long) {
        val endedPage = loadedChapters.firstOrNull { it.chapter.chapter.id == endedChapterId }
            ?.chapter?.pages?.firstOrNull()
        if (endedPage != null) {
            val isCurrent = currentPage?.chapter === endedPage.chapter
            if (isCurrent || pendingSave?.first?.chapter === endedPage.chapter) {
                progressSaveJob?.cancel()
                pendingSave = null
            }
            if (isCurrent) lastSavedProgress = 1f
            activity.saveNovelProgress(endedPage, 100)
        }
        // A read-from-here waiting for its overlay lookup owns playback, so no other chapter starts meanwhile.
        if (deferredStartGeneration == ttsStartGeneration) {
            narration.stop()
            return
        }
        if (!preferences.novelTtsAutoNextChapter.get()) {
            narration.stop()
            return
        }
        val endedIndex = loadedChapters.indexOfFirst { it.chapter.chapter.id == endedChapterId }
        val loadedNext = loadedChapters.getOrNull(endedIndex + 1)?.takeIf { endedIndex >= 0 }
        if (loadedNext != null) {
            if (loadedNext.isTextSet) {
                startNarration(loadedNext, handoff = true)
            } else {
                pendingNarrationChapterId = loadedNext.chapter.chapter.id
            }
            return
        }
        val chapters = activity.viewModel.state.value.viewerChapters ?: currentChapters
        if (chapters != null && chapters.currChapter.chapter.id != endedChapterId &&
            chapters.prevChapter?.chapter?.id == endedChapterId
        ) {
            // A manual Next already committed the following chapter: narrate it once it loads.
            pendingNarrationChapterId = chapters.currChapter.chapter.id
            return
        }
        val next = chapters?.nextChapter?.takeIf { chapters.currChapter.chapter.id == endedChapterId }
        if (next == null) {
            narration.stop()
            return
        }
        pendingNarrationChapterId = next.chapter.id
        narrationHandoffJob = activity.loadNextChapterForTtsHandoff(endedChapterId)
    }

    private fun isNarrationBlocked(): Boolean = activity.isTranslationEnabled()

    override fun isNarrationAvailable(): Boolean = isNarrationAvailable(currentNarrationTarget())

    private fun isNarrationAvailable(target: LoadedChapter?): Boolean {
        val url = target?.chapter?.chapter?.url ?: return false
        return !isNarrationBlocked() && narration.isAvailable(url)
    }

    private fun useNarration(target: LoadedChapter? = currentNarrationTarget()): Boolean =
        preferences.novelNarrationPreferred.get() && isNarrationAvailable(target)

    /** Defers [retry] while the overlay lookup of [target] that decides between narration and TTS runs. */
    private fun awaitNarrationLookup(target: LoadedChapter?, retry: () -> Unit): Boolean {
        val url = target?.chapter?.chapter?.url ?: return false
        if (!preferences.novelNarrationPreferred.get() || isNarrationBlocked() || narration.isLookupDone(url)) {
            return false
        }
        val generation = ttsStartGeneration
        val pauses = pauseGeneration
        narration.afterLookup(url) {
            if (deferredStartGeneration == generation) deferredStartGeneration = -1
            if (generation == ttsStartGeneration && pauses == pauseGeneration) retry()
        }
        return true
    }

    /** Flips between narration and TTS, continuing a running session from its sentence. Returns the new preference. */
    override fun toggleNarrationMode(): Boolean {
        // A finished chapter waiting for the next one continues there, not from its last par.
        val handoffTarget = pendingNarrationChapterId.takeIf { narration.sessionActive }
        val location = when {
            handoffTarget != null -> handoffTarget to 0
            narration.sessionActive -> narration.currentLocation ?: narration.pendingLocation
            isTtsActive() -> {
                val paragraphIndex = ttsController.getParagraphProgress().first
                ttsController.ttsPlaybackChapterId?.let { id ->
                    ttsController.currentCharOffset()?.let { offset ->
                        // The offset is in the spoken text; narration expects rendered-text
                        // offsets. The map is only used against the rendered text it was
                        // built from. Bounds and map both come from the playback chapter
                        // resolved by id; paragraphIndex is a paragraph index, not a chapter one.
                        val loaded = loadedChapters.firstOrNull { it.chapter.chapter.id == id }
                        val bounds = loaded?.block?.paragraphBoundsByNewline()
                        val spoken = loaded?.block?.fullText?.let { text -> ttsSpokenForPlayback(text) }
                        val location = when {
                            // Exact conversion against the announcements built for playback.
                            spoken != null -> spoken.toSourceOffset(offset)
                            // No announcement map exists at all (announcements off, or the
                            // chapter has no images): the spoken text equals the rendered
                            // text, so the offset is already a valid rendered-text offset.
                            ttsSpoken == null -> offset
                            // Stale map (built for another chapter or older text): the offset
                            // cannot be converted, so anchor to the start of the current
                            // rendered paragraph (or the last one when the paragraph is out of
                            // bounds). Narration reselects that paragraph from this offset, so
                            // the paragraph's unread remainder is not skipped.
                            else -> {
                                val paragraphStart = bounds?.getOrNull(paragraphIndex)?.first
                                paragraphStart ?: bounds?.lastOrNull()?.first ?: 0
                            }
                        }
                        id to location
                    }
                } ?: pendingTtsTextTarget
            }
            else -> null
        }
        val wasActive = isTtsActive()
        if (wasActive) stopTts() else ttsStartGeneration++
        val preferred = !preferences.novelNarrationPreferred.get()
        preferences.novelNarrationPreferred.set(preferred)
        if (wasActive) {
            val loaded = location?.let { (id, _) -> loadedChapters.firstOrNull { it.chapter.chapter.id == id } }
            val textLength = loaded?.block?.fullText?.length ?: 0
            when {
                handoffTarget != null && loaded?.isTextSet != true -> Unit
                location == null || loaded == null -> startTts()
                // A chapter narration finished continues with the loaded next one, or stays stopped.
                textLength > 0 && location.second >= textLength ->
                    loadedChapters.getOrNull(loadedChapters.indexOf(loaded) + 1)?.let { startReadingAt(it, 0) }
                else -> startReadingAt(loaded, location.second)
            }
        }
        return preferred
    }

    private fun loadNextChapterForTts(anchorChapterIndex: Int = currentChapterIndex) {
        logcat(LogPriority.DEBUG) {
            "TTS: Auto-loading next chapter ts=${System.currentTimeMillis()} ttsPlaybackChapterIndex=${ttsController.ttsPlaybackChapterIndex} ttsPlaybackChapterId=${ttsController.ttsPlaybackChapterId}"
        }

        if (preferences.novelInfiniteScroll.get()) {
            if (moveToLoadedNextChapterForTts(anchorChapterIndex)) {
                // Free chapters well behind the playback head so a long unattended autoplay run
                // doesn't keep every read chapter's views + precomputed text in memory.
                trimReadChaptersForTts()
                // For already-loaded chapters, text is ready - start immediately.
                // For pre-fetched chapters, moveToLoadedNextChapterForTts sets pendingTtsAutoStart
                // and fires setChapterContent; startTts() will be called once the chunks are ready.
                if (!pendingTtsAutoStart) {
                    startTts()
                }
            } else {
                // Nothing prefetched: TTS reads in place, so the scroll-driven prefetch never
                // fired. Fetch the next chapter now and retry the handoff once it's cached.
                logcat(LogPriority.DEBUG) { "TTS: next chapter not ready, prefetching for handoff" }
                pendingTtsHandoffAfterPrefetch = true
                preFetchNextChapterForTts()
            }
            return
        }

        val chapters = currentChapters ?: return
        if (chapters.nextChapter == null) {
            // End of novel: stop so the background service tears down instead of
            // lingering with isTtsAutoPlay stuck true.
            stopTts()
            return
        }

        pendingTtsStart = PendingTtsStart(chapters.nextChapter.chapter.id, fromViewport = false)
        scope.launch {
            // Must NOT use activity.loadNextChapter(): it stops TTS (manual-nav)
            // and clears pendingTtsAutoStart, so playback never resumes.
            activity.loadNextChapterForTtsHandoff()
        }
    }

    private fun preFetchNextChapterForTts() {
        if (!handoffState.isIdle) return
        handoffState = TtsHandoffState.PreFetching(
            anchorChapterId = (loadedChapters.lastOrNull()?.chapter ?: currentChapters?.currChapter)?.chapter?.id,
        )

        scope.launch {
            try {
                val anchor = loadedChapters.lastOrNull()?.chapter ?: currentChapters?.currChapter ?: return@launch
                val preparedChapter = activity.viewModel.prepareNextChapterForInfiniteScroll(anchor) ?: return@launch
                val nextId = preparedChapter.chapter.id ?: return@launch
                if (loadedChapters.any { it.chapter.chapter.id == nextId }) return@launch
                val page = preparedChapter.pages?.firstOrNull() ?: return@launch
                val loader = page.chapter.pageLoader ?: return@launch

                logcat(LogPriority.DEBUG) { "TTS: Pre-fetching next chapter ${preparedChapter.chapter.name}" }

                val textLoaded = try {
                    awaitPageText(page = page, loader = loader, timeoutMs = 30_000)
                } catch (e: Exception) {
                    logcat(LogPriority.WARN) { "TTS: Pre-fetch failed: ${e.message}" }
                    return@launch
                }
                if (!textLoaded) return@launch

                val rawContent = page.text ?: return@launch
                val cfg = ContentConfig.from(
                    preferences,
                    RenderTarget.TEXT_VIEW,
                    preparedChapter.chapter.url,
                    preparedChapter.chapter.name,
                )
                val translator: (suspend (String) -> String)? =
                    if (activity.isTranslationEnabled() && !preferences.novelShowRawHtml.get()) {
                        { activity.translateContentIfEnabled(it) }
                    } else {
                        null
                    }
                val finalContent = withContext(Dispatchers.Default) {
                    contentPipeline.process(rawContent, cfg, translator)
                }

                withContext(Dispatchers.Main) {
                    if (handoffState.cachedOrNull != null) return@withContext
                    if (loadedChapters.any { it.chapter.chapter.id == nextId }) return@withContext

                    val headerView = TextView(activity).apply {
                        text = activity.chapterTitleOrNumber(
                            preparedChapter.chapter.name,
                            preparedChapter.chapter.chapterNumber,
                        )
                        textSize = 18f
                        themed(ChromeColor.MUTED)
                        gravity = Gravity.CENTER
                        setPadding(16, 32, 16, 16)
                        isVisible = false
                    }
                    val cachedChapter = LoadedChapter(
                        chapter = preparedChapter,
                        block = createChapterBlock(),
                        headerView = headerView,
                        isLoaded = true,
                        isTextSet = false,
                        pendingContent = finalContent,
                    )
                    handoffState = TtsHandoffState.Cached(cachedChapter)
                    logcat(LogPriority.DEBUG) { "TTS: Cached next chapter ${preparedChapter.chapter.name}" }

                    if (pendingTtsHandoffAfterPrefetch) {
                        pendingTtsHandoffAfterPrefetch = false
                        loadNextChapterForTts(currentChapterIndex)
                    }
                }
            } finally {
                if (handoffState.isPreFetching) handoffState = TtsHandoffState.Idle
                // Flag still set: prefetch ended without caching (fetch failed or no next
                // chapter). Stop instead of leaving isTtsAutoPlay stuck true.
                if (pendingTtsHandoffAfterPrefetch) {
                    pendingTtsHandoffAfterPrefetch = false
                    stopTts()
                }
            }
        }
    }

    private fun syncCurrentChapterIndexWithCurrentPage(): Boolean {
        val targetChapterId = currentPage?.chapter?.chapter?.id
            ?: currentChapters?.currChapter?.chapter?.id
            ?: return false
        val targetIndex = loadedChapters.indexOfFirst { it.chapter.chapter.id == targetChapterId }
        if (targetIndex < 0) return false
        currentChapterIndex = targetIndex
        return true
    }

    private fun addSeparator(chapter: LoadedChapter) {
        val separator = TextView(activity).apply {
            isVisible = !preferences.novelHideChapterSeparator.get()
            text = "──────────"
            textSize = 16f
            themed(ChromeColor.MUTED)
            gravity = Gravity.CENTER
            setPadding(16, 48, 16, 48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        contentContainer.addView(separator)
        chapter.separatorView = separator
    }

    private fun moveToLoadedNextChapterForTts(anchorChapterIndex: Int = currentChapterIndex): Boolean {
        logcat(LogPriority.DEBUG) {
            "TTS: moveToLoadedNextChapterForTts anchor=$anchorChapterIndex ts=${System.currentTimeMillis()} ttsCurrentChunkIndex=${ttsController.ttsCurrentChunkIndex} ttsResumeChunkIndex=${ttsController.ttsResumeChunkIndex} ttsPlaybackChapterIndex=${ttsController.ttsPlaybackChapterIndex} ttsPlaybackChapterId=${ttsController.ttsPlaybackChapterId}"
        }
        val nextIndex = anchorChapterIndex + 1
        val nextLoaded = loadedChapters.getOrNull(nextIndex)

        if (nextLoaded == null) {
            val cached = handoffState.cachedOrNull ?: return false
            handoffState = TtsHandoffState.Idle

            isRestoringScroll = true
            addSeparator(cached)
            contentContainer.addView(cached.headerView)
            contentContainer.addView(cached.block.container)
            chapterQueue.append(cached)
            scrollView.post { isRestoringScroll = false }

            currentChapterIndex = loadedChapters.size - 1
            cached.chapter.pages?.firstOrNull()?.let { page ->
                currentPage = page
                activity.viewModel.setNovelVisibleChapter(cached.chapter.chapter)
                activity.onPageSelected(page)
                activity.onNovelProgressChanged(0f)
            }
            logcat(LogPriority.DEBUG) {
                "TTS: used pre-fetched chapter ${cached.chapter.chapter.name} ts=${System.currentTimeMillis()}"
            }

            // View is now attached - render the stored content. setChapterContent's coroutine
            // will set pendingTtsAutoStart → startTts() once the chunks are ready.
            val content = cached.pendingContent
            if (content != null) {
                cached.pendingContent = null
                pendingTtsStart = PendingTtsStart(cached.chapter.chapter.id, fromViewport = false)
                setChapterContent(cached, content)
            }
            return true
        }

        currentChapterIndex = nextIndex
        logcat(LogPriority.DEBUG) { "TTS: moved to loaded nextIndex=$nextIndex ts=${System.currentTimeMillis()}" }

        nextLoaded.chapter.pages?.firstOrNull()?.let { page ->
            currentPage = page
            activity.viewModel.setNovelVisibleChapter(nextLoaded.chapter.chapter)
            activity.onPageSelected(page)
            activity.onNovelProgressChanged(0f)
        }

        return true
    }

    // Read chapters kept behind the TTS head for back-scroll; older ones unloaded to bound memory.
    private val ttsKeepBehindChapters = 1

    // Drops chapters far behind the TTS head and scrolls back their height so the read chapter
    // doesn't jump. Autoplay only. Decrements currentChapterIndex and ttsPlaybackChapterIndex by
    // removeCount to match the now-shorter loadedChapters, else reads/progress saves point at the
    // wrong chapter.
    private fun trimReadChaptersForTts() {
        if (!ttsController.isTtsAutoPlay) return
        val removeCount = currentChapterIndex - ttsKeepBehindChapters
        if (removeCount <= 0) return
        val toRemove = loadedChapters.take(removeCount)
        if (toRemove.isEmpty()) return

        var removedHeight = 0
        isRestoringScroll = true
        toRemove.forEach { lc ->
            lc.separatorView?.let { sep ->
                removedHeight += sep.visibleHeight()
                contentContainer.removeView(sep)
            }
            removedHeight += lc.headerView.height
            contentContainer.removeView(lc.headerView)
            removedHeight += lc.block.container.height
            contentContainer.removeView(lc.block.container)
        }
        chapterQueue.removeFirstN(removeCount)
        loadedChapters.firstOrNull()?.let { first ->
            first.separatorView?.let { sep ->
                removedHeight += sep.visibleHeight()
                contentContainer.removeView(sep)
            }
            first.separatorView = null
        }
        currentChapterIndex = (currentChapterIndex - removeCount).coerceAtLeast(0)
        ttsController.shiftPlaybackChapterIndex(removeCount)
        // Removed views were above the viewport; compensate so the read chapter stays put.
        // Post the scrollBy so it runs after the layout pass that follows removeView - a
        // synchronous call here reads stale ScrollView content height and can be re-clamped
        // by the deferred layout, causing a visible jump. isRestoringScroll stays true until
        // after the scroll so the listener doesn't fire chapter detection mid-adjustment.
        scrollView.post {
            if (removedHeight > 0) scrollView.scrollBy(0, -removedHeight)
            isRestoringScroll = false
        }
        logcat(LogPriority.DEBUG) {
            "TTS: trimmed $removeCount read chapter(s), now ${loadedChapters.size} loaded, currentIndex=$currentChapterIndex"
        }
    }

    private fun clearPendingTtsInit() {
        ttsController.pendingStartRequest = null
        pendingTtsPoint = null
        pendingTtsTextTarget = null
        pendingTtsAlignToSentence = null
    }

    override fun startTts() {
        ttsStartGeneration++
        // A newer start replaces a deferred one or a handoff waiting on a prefetch; deferTtsStart
        // installs it again if still needed.
        pendingTtsStart = null
        pendingTtsHandoffAfterPrefetch = false
        clearPendingTtsInit()
        val requested = currentNarrationTarget()
        val deferred = awaitNarrationLookup(requested) {
            when {
                currentNarrationTarget() === requested -> startTts()
                requested != null && requested in loadedChapters -> startReadingAt(requested, null)
            }
        }
        if (deferred) return
        if (useNarration()) {
            startNarration()
            return
        }
        stopNarrationForTts()
        ttsController.ensureInitialized()
        if (!ttsController.ttsInitialized) {
            logcat(LogPriority.WARN) { "TTS: Not initialized yet, waiting..." }
            ttsController.pendingStartRequest = TtsController.StartRequest.NORMAL
            pendingInitStartChapterId = currentPage?.chapter?.chapter?.id ?: currentChapters?.currChapter?.chapter?.id
            return
        }
        ttsController.pendingStartRequest = null
        ttsController.isTtsAutoPlay = true
        syncCurrentChapterIndexWithCurrentPage()
        val target = loadedChapters.getOrNull(currentChapterIndex) ?: loadedChapters.firstOrNull()
        val text = target?.block?.fullText
        if (target == null || text.isNullOrEmpty()) {
            // Chapter text hasn't rendered yet; defer so onChapterTextSet starts playback
            // once it's ready instead of failing the start silently.
            logcat(LogPriority.WARN) {
                "TTS: text not ready, deferring start. loadedChapters=${loadedChapters.size}, currentIndex=$currentChapterIndex"
            }
            deferTtsStart(target, fromViewport = false)
            return
        }
        currentChapterIndex = loadedChapters.indexOf(target)
        val spokenText = spokenTtsText(target, text)
        logcat(LogPriority.DEBUG) { "TTS: Starting to speak ${spokenText.length} characters" }
        ttsController.speak(spokenText, chapterIndex = currentChapterIndex, chapterId = target.chapter.chapter.id)

        // Inf-scroll TTS reads in place, so the scroll listener that normally kicks the
        // prefetch may never reach the load threshold (keep-in-view off, or a chapter shorter
        // than the viewport). Start the prefetch when playback begins on the last loaded
        // chapter so the next chapter is cached before onLastChunkDone hands off; otherwise
        // the handoff stalls on a cold fetch and playback fails to advance. Idempotent: the
        // prefetch no-ops unless handoffState is Idle.
        if (preferences.novelInfiniteScroll.get() &&
            currentChapterIndex == (loadedChapters.size - 1).coerceAtLeast(0)
        ) {
            preFetchNextChapterForTts()
        }
    }

    override fun stopTts() {
        logcat(LogPriority.DEBUG) {
            "TTS: stopTts called ts=${System.currentTimeMillis()} currentChapterIndex=$currentChapterIndex ttsCurrentChunkIndex=${ttsController.ttsCurrentChunkIndex} ttsPlaybackChapterIndex=${ttsController.ttsPlaybackChapterIndex} ttsPlaybackChapterId=${ttsController.ttsPlaybackChapterId}"
        }
        pendingTtsStart = null
        pendingTtsPoint = null
        pendingTtsTextTarget = null
        pendingTtsAlignToSentence = null
        pendingTtsHandoffAfterPrefetch = false
        activity.cancelHandoffNavigation()
        cancelNarrationHandoff()
        pendingNarrationOffset = null
        ttsStartGeneration++
        handoffState = TtsHandoffState.Idle
        if (narration.sessionActive) narration.stop()
        ttsController.stop()
    }

    /**
     * A deferred TTS start ([pendingTtsAutoStart]) waits for [onChapterTextSet], which
     * never fires when the chapter fails to load. Clear the pending session so
     * isTtsAutoPlay doesn't stay stuck true (which would keep the background
     * notification/service alive with nothing playing).
     */
    private fun abortPendingTtsOnLoadFailure() {
        if (pendingTtsAutoStart || pendingNarrationChapterId != null || ttsController.isTtsAutoPlay ||
            ttsController.pendingStartRequest != null
        ) {
            stopTts()
        }
    }

    override fun pauseTts() {
        logcat(LogPriority.DEBUG) {
            "TTS: pauseTts called ts=${System.currentTimeMillis()} ttsCurrentChunkIndex=${ttsController.ttsCurrentChunkIndex}"
        }
        pauseGeneration++
        if (narration.sessionActive) {
            narration.pause()
            return
        }
        ttsController.pause()
    }

    override fun resumeTts() {
        if (narration.sessionActive) {
            narration.resume()
            return
        }
        ttsController.resume()
    }

    override fun ttsNextParagraph() {
        if (narration.sessionActive) {
            narration.step(1)
            return
        }
        ttsController.stepParagraph(1) { startTtsFromViewport() }
    }

    override fun ttsPreviousParagraph() {
        if (narration.sessionActive) {
            narration.step(-1)
            return
        }
        ttsController.stepParagraph(-1) { startTtsFromViewport() }
    }

    override fun isTtsPaused(): Boolean = if (narration.sessionActive) narration.paused else ttsController.isPaused()
    override fun isTtsSpeaking(): Boolean = if (narration.sessionActive) !narration.paused else ttsController.isSpeaking()

    /**
     * High-level "TTS session active" flag for the background-notification
     * sync. Stays `true` across the brief stop/restart gap inside
     * `stepParagraph` so the periodic sync doesn't tear down the foreground
     * service mid-step.
     */
    override fun isTtsActive(): Boolean =
        narration.sessionActive || pendingNarrationChapterId != null ||
            ttsController.isTtsAutoPlay || ttsController.isSpeaking() ||
            ttsController.isPaused() || ttsController.isStarting()

    /** (paragraphIndex, paragraphCount) for the media notification's "paragraph N of M". */
    override fun getTtsParagraphProgress(): Pair<Int, Int> =
        if (narration.sessionActive) narration.progress else ttsController.getParagraphProgress()

    /** Media-notification seek-bar drag: jump straight to [paragraphIndex]. */
    override fun seekTtsToParagraph(paragraphIndex: Int) {
        if (narration.sessionActive) {
            narration.seekToIndex(paragraphIndex)
        } else {
            ttsController.seekToParagraph(paragraphIndex)
        }
    }

    override fun startTtsFromViewport() = startTtsFromPoint(null)

    override fun startTtsAt(windowX: Float, windowY: Float) {
        val origin = IntArray(2)
        scrollView.getLocationInWindow(origin)
        startTtsFromPoint(windowX - origin[0] to (windowY - origin[1]).toInt() + scrollView.scrollY)
    }

    private fun startTtsFromPoint(
        point: Pair<Float, Int>?,
        textTarget: Pair<Long, Int>? = null,
        alignToSentence: Boolean? = null,
    ) {
        syncCurrentChapterIndexWithCurrentPage()
        val pointTarget = textTarget?.let { (chapterId, offset) ->
            loadedChapters.firstOrNull { it.chapter.chapter.id == chapterId }?.let { it to offset }
        } ?: point?.let { (x, y) -> loadedChapters.firstNotNullOfOrNull { locateText(it, y, x) } }
        val target = pointTarget?.first ?: loadedChapters.getOrNull(currentChapterIndex) ?: loadedChapters.firstOrNull()
        val offset = pointTarget?.second ?: target?.let { locateText(it, scrollView.scrollY, null)?.second }
        startReadingAt(
            target,
            offset,
            point,
            alignToSentence = alignToSentence ?: (pointTarget != null),
            fromViewport = true,
        )
    }

    private fun startReadingAt(
        target: LoadedChapter?,
        offset: Int?,
        point: Pair<Float, Int>? = null,
        alignToSentence: Boolean = false,
        fromViewport: Boolean = false,
    ) {
        ttsStartGeneration++
        pendingTtsStart = null
        pendingTtsHandoffAfterPrefetch = false
        val narrationTarget = target ?: currentNarrationTarget()
        clearPendingTtsInit()
        val deferred = awaitNarrationLookup(narrationTarget) {
            val current = target?.let { old ->
                loadedChapters.firstOrNull {
                    it.chapter.chapter.id ==
                        old.chapter.chapter.id
                }
            }
            when {
                target != null && current !== target -> Unit
                fromViewport && offset == null ->
                    if (target == null || currentNarrationTarget() === target) startTtsFromPoint(point)
                else -> startReadingAt(target, offset, point, alignToSentence, fromViewport)
            }
        }
        if (deferred) {
            deferredStartGeneration = ttsStartGeneration
            return
        }
        if (useNarration(narrationTarget)) {
            val pendingId = narrationTarget?.chapter?.chapter?.id
            if ((offset != null || fromViewport) && pendingId != null && narrationTarget.isTextSet == false) {
                cancelNarrationHandoff()
                pendingNarrationOffset =
                    PendingNarrationStart(pendingId, offset, point, ttsStartGeneration, pauseGeneration)
                return
            }
            startNarration(narrationTarget, offset)
            return
        }
        stopNarrationForTts()
        ttsController.ensureInitialized()
        if (!ttsController.ttsInitialized) {
            logcat(LogPriority.WARN) { "TTS: Not initialized yet" }
            ttsController.pendingStartRequest = TtsController.StartRequest.VIEWPORT
            // Keep the resolved position, or a start waiting for TTS falls back to the viewport.
            val resolved = offset?.let { start -> target?.chapter?.chapter?.id?.let { it to start } }
            pendingTtsTextTarget = resolved
            pendingTtsAlignToSentence = alignToSentence.takeIf { resolved != null }
            pendingTtsPoint = if (resolved == null) point else null
            pendingInitStartChapterId = currentPage?.chapter?.chapter?.id ?: currentChapters?.currChapter?.chapter?.id
            return
        }
        ttsController.pendingStartRequest = null
        ttsController.isTtsAutoPlay = true
        val text = target?.block?.fullText
        if (target == null || text.isNullOrEmpty()) {
            // Chapter text not rendered yet; defer to onChapterTextSet rather than no-op.
            logcat(LogPriority.WARN) { "TTS: text not ready for viewport start, deferring" }
            val textTarget = offset?.let { start -> target?.chapter?.chapter?.id?.let { it to start } }
            deferTtsStart(
                target,
                fromViewport = true,
                point = point,
                textTarget = textTarget,
                alignToSentence = alignToSentence.takeIf { textTarget != null || point == null },
            )
            return
        }
        currentChapterIndex = loadedChapters.indexOf(target)
        // Playback hands off from the current page's chapter, so it must be the one read.
        if (currentPage?.chapter !== target.chapter) {
            target.chapter.pages?.firstOrNull()?.let { page ->
                currentPage = page
                activity.viewModel.setNovelVisibleChapter(target.chapter.chapter)
                activity.onPageSelected(page)
            }
        }
        logcat(LogPriority.DEBUG) { "TTS: Starting at offset $offset" }
        val spokenText = spokenTtsText(target, text)
        // Without an announcement map the spoken text is the source text, so the selected offset
        // is used as-is; zero only when the user did not select a start offset at all.
        ttsController.startCharOffset = offset?.let { start -> ttsSpoken?.toSpokenOffset(start) ?: start }
        ttsController.alignStartToSentence = alignToSentence
        ttsController.speak(spokenText, chapterIndex = currentChapterIndex, chapterId = target.chapter.chapter.id)
        if (preferences.novelInfiniteScroll.get() &&
            currentChapterIndex == (loadedChapters.size - 1).coerceAtLeast(0)
        ) {
            preFetchNextChapterForTts()
        }
    }

    /**
     * Text offset in [loaded] at content position [y] of the scroll view, at horizontal position [x] within
     * the line or its start when null. A point between chunks resolves to the next chunk below it.
     */
    private fun locateText(loaded: LoadedChapter, y: Int, x: Float?): Pair<LoadedChapter, Int>? {
        if (!loaded.isLoaded || !loaded.isTextSet) return null
        val containerTop = loaded.block.container.top
        for ((i, chunkView) in loaded.block.chunkViews.withIndex()) {
            val chunkTop = containerTop + chunkView.top
            if (chunkTop + chunkView.height <= y) continue
            val layout = chunkView.layout ?: return null
            if (layout.lineCount == 0) continue
            val line = layout.getLineForVertical((y - chunkTop - chunkView.totalPaddingTop).coerceIn(0, layout.height))
            val local = if (x == null) {
                layout.getLineStart(line)
            } else {
                layout.getOffsetForHorizontal(line, x - chunkView.left - chunkView.totalPaddingLeft)
            }
            val chunkStart = loaded.block.chunkStarts.getOrNull(i) ?: 0
            return loaded to (chunkStart + local).coerceAtLeast(0)
        }
        return null
    }

    override fun destroy() {
        // Save the live per-chapter progress, not a recomputed whole-document ratio.
        // lastSavedProgress is 0 until restore/scroll, and a teardown before that (orientation
        // lock recreates the activity) must not persist 0 and wipe the saved progress.
        // Flush synchronously, cancel the debounce first so scope.cancel() can't drop a pending save.
        progressSaveJob?.cancel()
        flushRetainedSave()
        if (lastSavedProgress > 0f && !awaitingFirstScrollSample) saveProgress(lastSavedProgress)

        ttsController.destroy()
        narration.release()
        scope.cancel() // cancels loadJob and all other child coroutines
        chapterQueue.clear()
        attachListener?.let(container::removeOnAttachStateChangeListener)
        attachListener = null
    }

    override fun getView(): View {
        return container
    }

    override fun reloadWithTranslation() {
        val generation = ++renderGeneration
        if (activity.isTranslationEnabled()) {
            cancelNarrationHandoff()
            if (narration.sessionActive) narration.stop()
        }
        loadedChapters.forEach { loadedChapter ->
            val page = loadedChapter.chapter.pages?.firstOrNull() ?: return@forEach
            val content = page.text ?: return@forEach
            val block = loadedChapter.block
            val cfg = ContentConfig.from(
                preferences,
                RenderTarget.TEXT_VIEW,
                loadedChapter.chapter.chapter.url,
                loadedChapter.chapter.chapter.name,
            )

            scope.launch {
                val pre = withContext(Dispatchers.Default) { contentPipeline.preTranslate(content, cfg) }
                val processed = if (activity.isTranslationEnabled()) {
                    val chapterId = loadedChapter.chapter.chapter.id
                    val labelRes = if (activity.hasCachedTranslation(chapterId)) {
                        TDMR.strings.novel_chapter_translating_from_cache
                    } else {
                        TDMR.strings.novel_chapter_translating_from_api
                    }
                    block.showPlaceholder(activity.stringResource(labelRes))
                    withContext(Dispatchers.Default) {
                        contentPipeline.finalize(pre, cfg) { activity.translateContentIfEnabled(it, chapterId) }
                    }
                } else {
                    withContext(Dispatchers.Default) { contentPipeline.finalize(pre, cfg) }
                }
                if (generation != renderGeneration) return@launch
                if (!block.container.isAttachedToWindow) return@launch
                setChapterContent(loadedChapter, processed)
            }
        }
    }

    // Needs the old content still attached: NestedScrollView ignores a DOWN without children,
    // and only a DOWN aborts a running fling.
    private fun resetScrollGestureState() {
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 0f, 0f, 0)
        scrollView.onTouchEvent(down)
        down.recycle()
        val cancel = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        gestureDetector.onTouchEvent(cancel)
        scrollView.onInterceptTouchEvent(cancel)
        scrollView.onTouchEvent(cancel)
        cancel.recycle()
        scrollView.stopNestedScroll(ViewCompat.TYPE_TOUCH)
        scrollView.stopNestedScroll(ViewCompat.TYPE_NON_TOUCH)
        isRestoringScroll = false
        pendingRestoreChapterId = null
        contentGeneration++
    }

    private fun clearChapters() {
        resetScrollGestureState()
        contentContainer.removeAllViews()
        chapterQueue.clear()
    }

    override fun setChapters(chapters: ViewerChapters) {
        if (NovelChapterLoadError.isHandled(
                chapters.currChapter,
                shown = shownLoadError.takeIf { shownErrorView?.parent === contentContainer },
                loadingPage = currentPage.takeIf { loadJob?.isActive == true },
            )
        ) {
            currentChapters = chapters
            return
        }
        renderGeneration++
        val newChapterId = chapters.currChapter.chapter.id
        // A move to another chapter abandons a link target still loading. A re-render of the shown
        // chapter passes it again and keeps the target.
        if (pendingLink?.chapterId != newChapterId && newChapterId != currentChapters?.currChapter?.chapter?.id) {
            pendingLink = null
        }
        // A getPageList failure leaves the chapter in Error state with no pages - must be checked
        // before the null-pages early return below, which would otherwise swallow it silently.
        val chapterLoadError = (chapters.currChapter.state as? ReaderChapter.State.Error)?.error
        if (chapterLoadError != null) {
            dropPendingLinkFor(newChapterId)
            hideLoadingIndicator()
            abortPendingTtsOnLoadFailure()
            displayError(chapterLoadError)
            return
        }
        val page = chapters.currChapter.pages?.firstOrNull() ?: return

        val isAlreadyLoaded = loadedChapters.any { it.chapter.chapter.id == newChapterId }
        val clearsQueue = !preferences.novelInfiniteScroll.get() || !isAlreadyLoaded

        // A move to some other chapter abandons a start still waiting for its chapter, also when that
        // chapter is loaded but about to be cleared with the queue.
        val pendingChapterId = pendingTtsStart?.chapterId
        if (pendingChapterId != null && pendingChapterId != newChapterId &&
            newChapterId != currentChapters?.currChapter?.chapter?.id &&
            (clearsQueue || loadedChapters.none { it.chapter.chapter.id == pendingChapterId })
        ) {
            stopTts()
        } else if (pendingTtsStart == null && clearsQueue && ttsController.isTtsAutoPlay &&
            ttsController.ttsPlaybackChapterId != newChapterId
        ) {
            // A handoff a newer start replaced still navigates here; the chapter being read is about
            // to be cleared, so its playback can't continue against the new content.
            stopTts()
        } else if (clearsQueue && narration.sessionActive && pendingNarrationChapterId != newChapterId &&
            narration.requestedChapterId != newChapterId
        ) {
            stopTts()
        }

        loadJob?.cancel()
        val previousChapterId = currentPage?.chapter?.chapter?.id
        currentPage = page
        currentChapters = chapters
        activity.dismissFindBar()
        resetFindState()
        activity.onNovelFindResult(0, -1)

        if (preferences.novelInfiniteScroll.get() && loadedChapters.isNotEmpty() && isAlreadyLoaded) {
            return
        }

        if (clearsQueue) {
            clearChapters()
        }

        // The baseline still holds the outgoing chapter's position, which its debounced save already carries,
        // and only a restore clears it. A load that fails never restores, so a later flush (onPause, destroy)
        // would save that position onto the failed chapter and could mark it read.
        if (previousChapterId != null && previousChapterId != newChapterId) {
            lastSavedProgress = 0f
            awaitingFirstScrollSample = false
        }

        if (page.status == Page.State.Ready && !page.text.isNullOrEmpty()) {
            hideLoadingIndicator()
            displayChapter(chapters.currChapter, page)
            restoreProgress(page)
            activity.viewModel.setNovelVisibleChapter(page.chapter.chapter)
            return
        }

        showLoadingIndicator()

        loadJob = scope.launch {
            val loader = page.chapter.pageLoader
            if (loader == null) {
                logcat(LogPriority.ERROR) { "NovelViewer: No page loader available" }
                dropPendingLinkFor(newChapterId)
                hideLoadingIndicator()
                abortPendingTtsOnLoadFailure()
                return@launch
            }

            launch(Dispatchers.IO) { loader.loadPage(page) }

            val state = try {
                withTimeout(30_000L) {
                    page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
                }
            } catch (e: TimeoutCancellationException) {
                dropPendingLinkFor(newChapterId)
                hideLoadingIndicator()
                abortPendingTtsOnLoadFailure()
                displayError(e)
                return@launch
            }
            when (state) {
                Page.State.Ready -> {
                    hideLoadingIndicator()
                    displayChapter(chapters.currChapter, page)
                    restoreProgress(page)
                    activity.viewModel.setNovelVisibleChapter(page.chapter.chapter)
                }
                is Page.State.Error -> {
                    dropPendingLinkFor(newChapterId)
                    hideLoadingIndicator()
                    abortPendingTtsOnLoadFailure()
                    displayError(state.error)
                }
                else -> {}
            }
        }
    }

    private fun displayChapter(chapter: ReaderChapter, page: ReaderPage) {
        val rawContent = page.text
        if (rawContent.isNullOrBlank()) {
            logcat(LogPriority.ERROR) { "NovelViewer: Page text is null or blank for chapter ${chapter.chapter.name}" }
            abortPendingTtsOnLoadFailure()
            displayError(Exception(activity.stringResource(TDMR.strings.novel_error_empty_chapter)))
            return
        }

        val existingIndex = loadedChapters.indexOfFirst { it.chapter.chapter.id == chapter.chapter.id }
        if (existingIndex >= 0) {
            logcat(LogPriority.DEBUG) {
                "NovelViewer: Chapter ${chapter.chapter.id} already in loadedChapters at index $existingIndex, skipping display"
            }
            currentChapterIndex = existingIndex
            return
        }

        logcat(LogPriority.DEBUG) {
            "NovelViewer: Displaying chapter ${chapter.chapter.id}, infinite scroll enabled: ${preferences.novelInfiniteScroll.get()}, loaded count: ${loadedChapters.size}"
        }

        val headerView = TextView(activity).apply {
            text = activity.chapterTitleOrNumber(chapter.chapter.name, chapter.chapter.chapterNumber)
            textSize = 18f
            themed(ChromeColor.MUTED)
            gravity = Gravity.CENTER
            setPadding(16, 32, 16, 16)
            // Never show a chapter boundary indicator during infinite scroll.
            isVisible = false
        }

        val block = createChapterBlock()

        val loadedChapter = LoadedChapter(
            chapter = chapter,
            block = block,
            headerView = headerView,
            isLoaded = true,
        )

        val isAppend = loadedChapters.isNotEmpty() && preferences.novelInfiniteScroll.get()

        reachedNovelEnd = false
        // A fresh chapter load (toolbar next/prev) clears a prior auto-append failure latch that
        // would otherwise stick forever once its inline retry banner is destroyed. On an append the
        // caller's finally block owns this flag.
        if (!isAppend) nextLoadRequiresManualRetry = false

        chapterQueue.append(loadedChapter)

        if (!isAppend) {
            currentChapterIndex = loadedChapters.size - 1
        }

        // Suppress scroll events for the entire view-hierarchy modification.
        // addView/removeView trigger layout recalculation whose scroll events would see
        // stale textView.bottom coordinates → wrong chapter detection.
        // Reset is deferred to scrollView.post{} so it happens AFTER the layout pass.
        isRestoringScroll = true

        if (isAppend) addSeparator(loadedChapter)

        contentContainer.addView(headerView)
        contentContainer.addView(block.container)

        val cfg = ContentConfig.from(
            preferences,
            RenderTarget.TEXT_VIEW,
            chapter.chapter.url,
            chapter.chapter.name,
        )
        scope.launch {
            val pre = withContext(Dispatchers.Default) { contentPipeline.preTranslate(rawContent, cfg) }
            val finalProcessed = if (activity.isTranslationEnabled() && !preferences.novelShowRawHtml.get()) {
                val chapterId = chapter.chapter.id
                val labelRes = if (activity.hasCachedTranslation(chapterId)) {
                    TDMR.strings.novel_chapter_translating_from_cache
                } else {
                    TDMR.strings.novel_chapter_translating_from_api
                }
                block.showPlaceholder(activity.stringResource(labelRes))
                withContext(Dispatchers.Default) {
                    contentPipeline.finalize(pre, cfg) { activity.translateContentIfEnabled(it, chapterId) }
                }
            } else {
                withContext(Dispatchers.Default) { contentPipeline.finalize(pre, cfg) }
            }

            // Raw HTML wasn't blank, but the pipeline's selectors can still extract it to nothing;
            // header/block were already attached above, so undo that instead of displaying it empty.
            if (!NovelProgress.isUsableChapterText(finalProcessed.text)) {
                logcat(LogPriority.ERROR) {
                    "NovelViewer: Chapter ${chapter.chapter.name} extracted to unusable content"
                }
                contentContainer.removeView(headerView)
                contentContainer.removeView(block.container)
                loadedChapter.separatorView?.let { contentContainer.removeView(it) }
                chapterQueue.removeById(chapter.chapter.id)
                val waitsOnInit = ttsController.pendingStartRequest != null &&
                    pendingInitStartChapterId == chapter.chapter.id
                if (pendingTtsStart?.chapterId == chapter.chapter.id || waitsOnInit ||
                    pendingNarrationChapterId == chapter.chapter.id
                ) {
                    abortPendingTtsOnLoadFailure()
                }
                if (!isAppend) {
                    currentChapterIndex = (loadedChapters.size - 1).coerceAtLeast(0)
                }
                if (isAppend) {
                    nextLoadRequiresManualRetry = true
                    inlineFeedback.showInlineError(
                        activity.stringResource(TDMR.strings.novel_error_empty_chapter),
                        isPrepend = false,
                        onRetry = {
                            nextLoadRequiresManualRetry = false
                            loadNextChapterIfAvailable()
                        },
                    )
                } else {
                    abortPendingTtsOnLoadFailure()
                    displayError(Exception(activity.stringResource(TDMR.strings.novel_error_empty_chapter)))
                }
                return@launch
            }

            setChapterContent(loadedChapter, finalProcessed)
        }

        applyBackgroundColor()

        if (!preferences.novelInfiniteScroll.get()) {
            addNextChapterButton()
        }

        cleanupDistantChapters()

        // Defer re-enabling scroll events until AFTER the layout pass completes.
        // This ensures textView.bottom coordinates are up-to-date before
        // updateCurrentChapterFromScroll can run again.
        scrollView.post {
            isRestoringScroll = false
            chapterEntryTime = System.currentTimeMillis()
            syncShortChapterProgressIfNeeded()
        }
    }

    /**
     * Adds a "Next Chapter" navigation button at the bottom of the content
     * when infinite scroll is off.
     */
    private fun addNextChapterButton() {
        contentContainer.findViewWithTag<View>(NEXT_CHAPTER_BUTTON_TAG)?.let {
            contentContainer.removeView(it)
        }

        val chapters = currentChapters ?: return
        val hasNext = chapters.nextChapter != null

        if (!hasNext) return

        val buttonContainer = LinearLayout(activity).apply {
            tag = NEXT_CHAPTER_BUTTON_TAG
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 48, 32, 48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val nextButton = android.widget.Button(activity).apply {
            text = activity.stringResource(TDMR.strings.novel_chapter_next)
            isAllCaps = false
            textSize = 16f
            themed(ChromeColor.BUTTON)
            setPadding(32, 24, 32, 24)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { activity.loadNextChapter() }
        }
        buttonContainer.addView(nextButton)

        contentContainer.addView(buttonContainer)
    }

    private fun linkSpanAt(e: MotionEvent): Pair<ClickableSpan, TextView>? {
        val location = IntArray(2)
        for (loaded in loadedChapters) {
            for (view in loaded.block.chunkViews) {
                val text = view.text as? Spanned ?: continue
                val layout = view.layout ?: continue
                view.getLocationOnScreen(location)
                val x = e.rawX - location[0] - view.totalPaddingLeft
                val y = e.rawY - location[1] - view.totalPaddingTop
                if (y < 0 || y > layout.height || x < 0) continue
                val line = layout.getLineForVertical(y.toInt())
                if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) continue
                // The nearest gap between characters; past a character's middle (half an image) it's the next one.
                val gap = layout.getOffsetForHorizontal(line, x)
                val onPrevious = gap > layout.getLineStart(line) &&
                    (x < layout.getPrimaryHorizontal(gap)) != layout.isRtlCharAt(gap - 1)
                val offset = if (onPrevious) gap - 1 else gap
                val span = text.getSpans(offset, offset, ClickableSpan::class.java).firstOrNull {
                    offset >= text.getSpanStart(it) && offset < text.getSpanEnd(it)
                } ?: return null
                return span to view
            }
        }
        return null
    }

    // Links to this novel's chapters open in the reader, other sites in the browser.
    private fun onLinkClicked(span: NovelLinkSpan, view: View) {
        linkTapDownTime = touchDownTime
        val loaded = loadedChapters.firstOrNull { view in it.block.chunkViews } ?: return
        if (activity.viewModel.state.value.isLoadingAdjacentChapter) return
        scope.launch {
            val base = withContext(Dispatchers.IO) {
                activity.viewModel.source?.getChapterUrlOrNull(loaded.chapter.chapter.toSChapter())
            }?.toHttpUrlOrNull() ?: NovelWebViewHosts.LOCAL_BASE_URL.toHttpUrlOrNull() ?: return@launch
            val url = base.resolve(span.url.trim())?.toString() ?: return@launch
            val chapter = activity.viewModel.findNovelChapterByLink(url)
            if (chapter == null) {
                if (!NovelWebViewHosts.isReserved(url)) activity.openInBrowser(url)
                return@launch
            }
            val chapterId = chapter.chapter.id ?: return@launch
            // Another tap may have started loading while this one looked the chapter up.
            if (activity.viewModel.state.value.isLoadingAdjacentChapter) return@launch
            val targetIndex = loadedChapters.indexOfFirst { it.chapter.chapter.id == chapterId }
            if (targetIndex >= 0) {
                activity.stopNovelTtsForManualNav()
                // Select the target first without saving: the scroll is a jump, not reading, so the
                // chapters it passes must not be marked read. The entry grace then skips detection.
                if (targetIndex != currentChapterIndex) {
                    lastChapterSwitchTime = 0L
                    onChapterChanged(oldIndex = currentChapterIndex, newIndex = targetIndex, persist = false)
                }
                lastSavedProgress = 0f
                activity.onNovelProgressChanged(0f)
                scrollView.scrollTo(0, loadedChapters[targetIndex].block.container.top.coerceAtLeast(0))
                return@launch
            }
            val link = PendingLink(chapterId)
            pendingLink = link
            if (!activity.loadNovelChapterFromLink(chapter) && pendingLink === link) pendingLink = null
        }
    }

    private fun cleanupDistantChapters() {
        val maxChapters = 3
        while (loadedChapters.size > maxChapters && currentChapterIndex > 0) {
            val toRemove = loadedChapters.first()
            if (narration.sessionActive && toRemove.chapter.chapter.id == narration.requestedChapterId) break
            var removedHeight = toRemove.headerView.height + toRemove.block.container.height

            toRemove.separatorView?.let { sep ->
                removedHeight += sep.visibleHeight()
                contentContainer.removeView(sep)
            }

            contentContainer.removeView(toRemove.headerView)
            contentContainer.removeView(toRemove.block.container)
            chapterQueue.removeFirst()
            val trimmedId = toRemove.chapter.chapter.id
            val waitsOnInit = ttsController.pendingStartRequest != null && pendingInitStartChapterId == trimmedId
            if (pendingTtsStart?.chapterId == trimmedId || waitsOnInit || pendingNarrationChapterId == trimmedId) {
                abortPendingTtsOnLoadFailure()
            }

            if (loadedChapters.isNotEmpty()) {
                loadedChapters.first().separatorView?.let { sep ->
                    removedHeight += sep.visibleHeight()
                    contentContainer.removeView(sep)
                    loadedChapters.first().separatorView = null
                }
            }

            scrollView.scrollBy(0, -removedHeight)

            logcat(LogPriority.DEBUG) { "NovelViewer: Removed distant chapter, adjusted scroll by -$removedHeight" }
        }
    }

    // A failed load of the link target must not make a later normal open of it start at the top.
    private fun dropPendingLinkFor(chapterId: Long?) {
        if (pendingLink?.chapterId == chapterId) pendingLink = null
    }

    private fun restoreProgress(page: ReaderPage) {
        // A chapter opened from a link starts at its top, not at its saved position.
        // Restores of other chapters, such as a re-render while the target loads, keep the target.
        val opensAtLink = pendingLink?.chapterId == page.chapter.chapter.id
        if (opensAtLink) pendingLink = null
        val jumpProgress = if (opensAtLink) null else activity.viewModel.takeJumpProgress(page.chapter)
        val savedProgress = jumpProgress ?: page.chapter.chapter.lastPageRead
        val isRead = page.chapter.chapter.read
        logcat(LogPriority.DEBUG) {
            "NovelViewer: Restoring progress, savedProgress=$savedProgress, isRead=$isRead for ${page.chapter.chapter.name}"
        }

        val shouldRestore = if (opensAtLink) {
            false
        } else if (jumpProgress != null) {
            true
        } else if (!isRead) {
            savedProgress in 1..100
        } else {
            libraryPreferences.novelReadProgress100.get() && savedProgress in 1..100
        }
        if (shouldRestore) {
            val progress = (savedProgress / 100f).coerceIn(0f, 1f)
            lastSavedProgress = progress
            // Chapter content renders async (displayChapter -> setChapterContent -> onChapterTextSet).
            // Defer the scroll to onChapterTextSet so it runs against the rendered height instead of
            // the empty block seen during the recreate that a rotation triggers.
            pendingRestoreChapterId = page.chapter.chapter.id
            pendingRestoreProgress = progress
        } else {
            lastSavedProgress = 0f
            val generation = contentGeneration
            scrollView.post {
                if (generation != contentGeneration) return@post
                isRestoringScroll = true
                scrollView.scrollTo(0, 0)
                isRestoringScroll = false
            }
        }
    }

    private fun applyTextViewStyles(textView: TextView) {
        val fontSize = preferences.novelFontSize.get()
        val lineHeight = preferences.novelLineHeight.get()
        val marginLeft = preferences.novelMarginLeft.get()
        val marginRight = preferences.novelMarginRight.get()
        val marginTop = preferences.novelMarginTop.get()
        val marginBottom = preferences.novelMarginBottom.get()
        val theme = preferences.novelTheme.get()
        val textAlign = preferences.novelTextAlign.get()
        val fontFamily = preferences.novelFontFamily.get()

        val density = activity.resources.displayMetrics.density
        val leftPx = (marginLeft * density).toInt()
        val rightPx = (marginRight * density).toInt()
        val topPx = (marginTop * density).toInt()
        val bottomPx = (marginBottom * density).toInt()
        textView.setPadding(leftPx, topPx, rightPx, bottomPx)

        textView.textSize = fontSize.toFloat()
        textView.setLineSpacing(0f, lineHeight)
        // Drop the font's leading pad on the first/last line so spacing matches the WebView, which
        // has no such padding.
        textView.includeFontPadding = false

        textView.typeface = when {
            fontFamily.startsWith("file://") || fontFamily.startsWith("content://") -> {
                if (fontFamily == cachedFontUri && cachedTypeface != null) {
                    cachedTypeface!!
                } else {
                    try {
                        val fontUri = fontFamily.toUri()
                        val fontFile = if (fontFamily.startsWith("content://")) {
                            val tempFile = java.io.File(activity.cacheDir, "custom_font.ttf")
                            activity.contentResolver.openInputStream(fontUri)?.use { input ->
                                tempFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            tempFile
                        } else {
                            java.io.File(fontUri.path ?: fontFamily.removePrefix("file://"))
                        }
                        android.graphics.Typeface.createFromFile(fontFile).also {
                            cachedFontUri = fontFamily
                            cachedTypeface = it
                        }
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR) { "Failed to load custom font: ${e.message}" }
                        android.graphics.Typeface.SANS_SERIF
                    }
                }
            }
            fontFamily.contains("serif", ignoreCase = true) && !fontFamily.contains("sans", ignoreCase = true) ->
                android.graphics.Typeface.SERIF
            fontFamily.contains("monospace", ignoreCase = true) ->
                android.graphics.Typeface.MONOSPACE
            else -> android.graphics.Typeface.SANS_SERIF
        }

        textView.gravity = when (textAlign) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "right" -> Gravity.END
            "justify" -> Gravity.START // Android doesn't have justify, fallback to start
            else -> Gravity.START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            textView.justificationMode = if (textAlign == "justify") {
                LineBreaker.JUSTIFICATION_MODE_INTER_WORD
            } else {
                LineBreaker.JUSTIFICATION_MODE_NONE
            }
        }

        val (themeBgColor, themeTextColor) = getThemeColors(theme)
        textView.setTextColor(themeTextColor)
        textView.setLinkTextColor(ThemeUtils.getLinkColor(activity, themeBgColor, themeTextColor))

        // textSize/typeface above can drift from the metrics baked into an existing
        // PrecomputedText, and the framework's own drag-thumbnail path (long-press to
        // select) re-sets that stale PrecomputedText without a param check, crashing with
        // IllegalArgumentException. Strip it back to a plain Spannable so TextView measures
        // against the live paint instead.
        PlatformPrecomputedText.toPlainSpannable(textView.text)?.let {
            textView.text = it
            textView.clearCursor()
        }
    }

    private fun applyBackgroundColor() {
        val (finalBgColor, _) = getThemeColors(preferences.novelTheme.get())
        scrollView.setBackgroundColor(finalBgColor)
    }

    private fun getThemeColors(theme: String): Pair<Int, Int> =
        ThemeUtils.getThemeColors(activity, preferences, theme)

    private fun TextView.themed(role: ChromeColor) {
        themedChrome[this] = role
        applyChromeColor(this, role)
    }

    private fun applyChromeColor(view: TextView, role: ChromeColor) {
        val (bg, text) = getThemeColors(preferences.novelTheme.get())
        when (role) {
            ChromeColor.MUTED -> view.setTextColor(ThemeUtils.getMutedColor(bg, text))
            ChromeColor.ACCENT -> view.setTextColor(ThemeUtils.getLinkColor(activity, bg, text))
            ChromeColor.ERROR -> view.setTextColor(ThemeUtils.getErrorColor(bg))
            ChromeColor.BUTTON -> {
                view.setTextColor(text)
                view.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(text, 0x26))
                    setStroke(2, text)
                    cornerRadius = 12f
                }
            }
        }
    }

    private fun setChapterContent(loaded: LoadedChapter, processed: ProcessedContent) {
        textRenderer.render(
            block = loaded.block,
            processed = processed,
            onTextSet = { onChapterTextSet(loaded) },
        )
    }

    private fun onChapterTextSet(loaded: LoadedChapter) {
        loaded.isTextSet = true
        narration.prefetch(loaded.chapter.chapter.url)
        loaded.chapter.chapter.id?.let(narration::onChapterRendered)
        if (pendingNarrationChapterId == loaded.chapter.chapter.id) {
            pendingNarrationChapterId = null
            startNarration(loaded, handoff = true)
        }
        pendingNarrationOffset?.takeIf { it.chapterId == loaded.chapter.chapter.id }?.let { pending ->
            pendingNarrationOffset = null
            if (pending.generation != ttsStartGeneration || pending.pauses != pauseGeneration ||
                !useNarration(loaded)
            ) {
                return@let
            }
            val offset = pending.offset
            if (offset != null) {
                startNarration(loaded, offset)
            } else {
                loaded.block.container.doOnLayout {
                    if (pending.generation != ttsStartGeneration || pending.pauses != pauseGeneration) {
                        return@doOnLayout
                    }
                    val point = pending.point
                    if (point != null) {
                        startTtsFromPoint(point)
                    } else {
                        // The recorded chapter, not the current page, which a scroll may have moved meanwhile.
                        val offset = locateText(loaded, scrollView.scrollY, null)?.second ?: 0
                        startReadingAt(loaded, offset, fromViewport = true)
                    }
                }
            }
        }

        val restoresScroll = loaded.chapter.chapter.id == pendingRestoreChapterId
        if (restoresScroll) {
            pendingRestoreChapterId = null
            val progress = pendingRestoreProgress
            val generation = contentGeneration
            // doOnPreDraw fires once, after measure and layout, so setScrollProgress uses the final
            // content height rather than the empty block height present when restoreProgress ran.
            scrollView.doOnPreDraw {
                if (generation != contentGeneration) return@doOnPreDraw
                isRestoringScroll = true
                setScrollProgress(progress)
                logcat(LogPriority.DEBUG) { "NovelViewer: Scroll restored to ${(progress * 100).toInt()}%" }
                isRestoringScroll = false
                lastSavedProgress = progress
                activity.onNovelProgressChanged(progress)
            }
        }

        val pending = pendingTtsStart
        // A start saved before any chapter id was known takes the first chapter that renders.
        if (pending != null && (pending.chapterId == null || pending.chapterId == loaded.chapter.chapter.id)) {
            pendingTtsStart = null
            if (loaded.block.fullText.isNullOrEmpty()) {
                logcat(LogPriority.WARN) { "TTS: deferred chapter rendered no text, stopping" }
                stopTts()
                return
            }
            val loadedIdx = loadedChapters.indexOf(loaded)
            // Scrolling while the block was still empty can move the current chapter back.
            if (loadedIdx >= 0 && currentPage?.chapter !== loaded.chapter) {
                currentChapterIndex = loadedIdx
                loaded.chapter.pages?.firstOrNull()?.let { page ->
                    currentPage = page
                    activity.viewModel.setNovelVisibleChapter(loaded.chapter.chapter)
                    activity.onPageSelected(page)
                    activity.onNovelProgressChanged(0f)
                }
            }
            if (pending.fromViewport) {
                // The visible paragraph is only known once the new text is laid out, and after the saved
                // position is restored when that is pending too: pre-draw listeners run in the order
                // added, so this one runs after the restore above.
                val generation = ttsStartGeneration
                val start = {
                    if (generation == ttsStartGeneration && ttsController.isTtsAutoPlay && pendingTtsStart == null) {
                        startTtsFromPoint(pending.point, pending.textTarget, pending.alignToSentence)
                    }
                }
                if (restoresScroll) {
                    scrollView.doOnPreDraw { start() }
                } else {
                    loaded.block.container.doOnLayout { start() }
                }
            } else {
                startTts()
            }
        }

        if (loaded === loadedChapters.getOrNull(currentChapterIndex)) {
            refreshFindForCurrentChapter()
        }
    }

    private var initialLoadingView: TextView? = null

    private fun showLoadingIndicator() {
        resetScrollGestureState()
        contentContainer.removeAllViews()

        initialLoadingView = TextView(activity).apply {
            text = activity.stringResource(TDMR.strings.novel_chapter_loading)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(32, 64, 32, 64)
            themed(ChromeColor.MUTED)
        }

        contentContainer.addView(initialLoadingView)
        applyBackgroundColor()
    }

    private fun hideLoadingIndicator() {
        initialLoadingView?.let { view ->
            contentContainer.removeView(view)
        }
        initialLoadingView = null
    }

    private fun displayError(error: Throwable) {
        val fmt = ErrorFormatter.format(error)
        logcat(LogPriority.ERROR) { "NovelViewer: Chapter load failed\n${fmt.stackTrace}" }

        val errorContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1f,
            )
            setPadding(48, 64, 48, 64)
        }

        val categoryView = TextView(activity).apply {
            text = fmt.category.localized(activity)
            textSize = 16f
            themed(ChromeColor.ERROR)
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 12 }
        }

        val summaryView = TextView(activity).apply {
            text = fmt.summary
            textSize = 14f
            themed(ChromeColor.MUTED)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 32 }
        }

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val retryButton = android.widget.Button(activity).apply {
            text = activity.stringResource(TDMR.strings.novel_error_retry)
            isAllCaps = false
            textSize = 14f
            themed(ChromeColor.ACCENT)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = 16 }
            setOnClickListener { activity.viewModel.reloadChapter(fromSource = false) }
        }

        val copyButton = android.widget.Button(activity).apply {
            text = activity.stringResource(TDMR.strings.novel_error_copy_details)
            isAllCaps = false
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener {
                val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("error", fmt.stackTrace))
                activity.toast(activity.stringResource(TDMR.strings.novel_error_copied))
            }
        }

        buttonRow.addView(retryButton)
        buttonRow.addView(copyButton)

        errorContainer.addView(categoryView)
        errorContainer.addView(summaryView)
        errorContainer.addView(buttonRow)

        resetScrollGestureState()
        contentContainer.removeAllViews()
        contentContainer.addView(errorContainer)
        shownErrorView = errorContainer
        shownLoadError = error
    }

    // The error view on screen and the error it shows; the view leaves the container once anything replaces it.
    private var shownErrorView: View? = null
    private var shownLoadError: Throwable? = null

    fun startAutoScroll() {
        // Pref is half-steps (speed x2); level is 1.0..10.0 in 0.5 increments.
        val level = preferences.novelAutoScrollLevel()
        isAutoScrolling = true

        autoScrollJob?.cancel()
        autoScrollJob = scope.launch {
            // Accumulate the fractional per-tick amount so half-step speeds (and levels below 1px per
            // tick) still scroll smoothly instead of truncating to 0. Instant per-tick scroll matches
            // the WebView path; smoothScrollBy re-arms a ~250ms animation every 50ms and juddered.
            var acc = 0f
            while (isActive && isAutoScrolling) {
                acc += level
                val step = acc.toInt()
                if (step > 0) {
                    scrollView.scrollBy(0, step)
                    acc -= step
                }
                delay(50L)
            }
        }
    }

    override fun stopAutoScroll() {
        isAutoScrolling = false
        autoScrollJob?.cancel()
    }

    override fun toggleAutoScroll() {
        if (isAutoScrolling) {
            stopAutoScroll()
        } else {
            startAutoScroll()
        }
    }

    override fun isAutoScrollActive(): Boolean = isAutoScrolling

    override fun scrollToTop() {
        scrollView.scrollTo(0, 0)
    }

    override fun getProgressPercent(): Int {
        val scrollY = scrollView.scrollY
        if (loadedChapters.size > 1 && preferences.novelInfiniteScroll.get()) {
            val progress = calculateCurrentChapterProgress(scrollY)
            return NovelProgress.progressToPercent(NovelProgress.snapProgress(progress))
        }
        val child = scrollView.getChildAt(0)
        val totalHeight = if (child != null) child.height - scrollView.height else 0
        if (totalHeight <= 0) {
            return if (shouldAutoMarkShortChapter(currentPage)) {
                100
            } else {
                NovelProgress.progressToPercent(lastSavedProgress)
            }
        }
        val progress = scrollY.toFloat() / totalHeight
        return NovelProgress.progressToPercent(NovelProgress.snapProgress(progress))
    }

    fun setScrollProgress(progress: Float) {
        if (loadedChapters.size <= 1 || !preferences.novelInfiniteScroll.get()) {
            val child = scrollView.getChildAt(0) ?: return
            val totalHeight = child.height - scrollView.height
            val scrollY = (totalHeight * progress).toInt()
            scrollView.scrollTo(0, scrollY)
            return
        }

        var accumulatedHeight = 0
        for ((index, loadedChapter) in loadedChapters.withIndex()) {
            val separatorHeight = loadedChapter.separatorView?.visibleHeight() ?: 0
            if (index == currentChapterIndex) {
                val chapterHeight =
                    loadedChapter.headerView.height + loadedChapter.block.container.height + separatorHeight
                val visibleHeight = scrollView.height
                val effectiveChapterHeight = (chapterHeight - visibleHeight).coerceAtLeast(1)
                val chapterScrollY = accumulatedHeight + (effectiveChapterHeight * progress).toInt()
                scrollView.scrollTo(0, chapterScrollY)
                return
            }
            accumulatedHeight +=
                loadedChapter.headerView.height + loadedChapter.block.container.height + separatorHeight
        }
    }

    override fun setProgressPercent(percent: Int) {
        val progress = percent.coerceIn(0, 100) / 100f
        setScrollProgress(progress)
        maybeLoadNextChapterFromSlider()
    }

    private fun maybeLoadNextChapterFromSlider() {
        if (!preferences.novelInfiniteScroll.get()) return
        if (ttsController.isTtsAutoPlay || isLoadingNext || isScrollGuarded) return
        scrollView.post {
            if (ttsController.isTtsAutoPlay) return@post
            val onLastLoaded = currentChapterIndex == (loadedChapters.size - 1).coerceAtLeast(0)
            if (!onLastLoaded) return@post
            val autoLoadAt = preferences.novelAutoLoadNextChapterAt.get()
            val effectiveThreshold = if (autoLoadAt > 0) autoLoadAt / 100f else 0.95f
            val chapterProgress = calculateCurrentChapterProgress(scrollView.scrollY)
            if (chapterProgress >= effectiveThreshold && !isLoadingNext) {
                logcat(LogPriority.DEBUG) { "NovelViewer: slider jump hit threshold ($chapterProgress), loading next" }
                loadNextChapterIfAvailable()
            }
        }
    }

    override fun moveToPage(page: ReaderPage) {
    }

    override fun handleKeyEvent(event: KeyEvent): Boolean {
        val isUp = event.action == KeyEvent.ACTION_UP

        when (event.keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                if (isUp) activity.toggleMenu()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (preferences.novelVolumeKeysScroll.get() && !activity.viewModel.state.value.menuVisible) {
                    if (!isUp) volumeScroll(down = true)
                    return true
                }
                return false
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (preferences.novelVolumeKeysScroll.get() && !activity.viewModel.state.value.menuVisible) {
                    if (!isUp) volumeScroll(down = false)
                    return true
                }
                return false
            }
            KeyEvent.KEYCODE_SPACE -> {
                if (!isUp) {
                    if (event.isShiftPressed) {
                        scrollView.pageScroll(View.FOCUS_UP)
                    } else {
                        scrollView.pageScroll(View.FOCUS_DOWN)
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                if (!isUp) scrollView.pageScroll(View.FOCUS_UP)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (!isUp) scrollView.pageScroll(View.FOCUS_DOWN)
                return true
            }
        }
        return false
    }

    override fun handleGenericMotionEvent(event: MotionEvent): Boolean {
        return false
    }

    fun getSelectedText(): String? {
        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return null
        return loaded.block.selectedText()
    }

    fun getSelectedParagraphIndex(): Int? {
        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return null
        return loaded.block.selectedParagraphIndex()
    }

    override fun getCurrentChapterName(): String? {
        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return null
        return activity.chapterTitleOrNumber(
            loaded.chapter.chapter.name,
            loaded.chapter.chapter.chapterNumber,
        )
    }

    override fun quoteSelectionText(): String? = getSelectedText()

    override fun quoteSelectionParagraphIndex(): Int? = getSelectedParagraphIndex()

    override fun clearQuoteSelection() = clearTextSelection()

    fun clearTextSelection() {
        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return
        loaded.block.clearSelections()
    }

    private fun onRememberSelectedText() {
        val selectedText = getSelectedText()
        val chapterName = getCurrentChapterName()

        if (selectedText != null && chapterName != null) {
            activity.onRememberSelectedText()
            clearTextSelection()
        } else {
            activity.toast("No text selected")
        }
    }
}

private val NARRATION_SEPARATOR = Regex("[^\\p{L}\\p{N}]+")

private val UNSPACED_SCRIPTS = setOf(
    Character.UnicodeScript.HAN,
    Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.THAI,
    Character.UnicodeScript.LAO,
    Character.UnicodeScript.KHMER,
    Character.UnicodeScript.MYANMAR,
)
