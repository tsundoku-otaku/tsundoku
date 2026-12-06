package eu.kanade.tachiyomi.ui.reader.narration

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.archive.MediaOverlay
import mihon.core.archive.Par
import tachiyomi.core.common.util.system.logcat

/** Plays a [MediaOverlay] with one ExoPlayer media item per audio segment, from the main thread only. */
class NarrationController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val audioSource: NarrationAudioSource,
    private val callbacks: Callbacks,
) {

    interface Callbacks {
        fun onParChanged(parIndex: Int, par: Par)
        fun onPlayingChanged(playing: Boolean)
        fun onEnded()
        fun onError(error: Throwable)
    }

    private var player: ExoPlayer? = null
    private var timeline: NarrationTimeline? = null
    private var pollJob: Job? = null
    private var loadJob: Job? = null
    private var playWhenLoaded = false
    private var startParWhenLoaded: Int? = null
    private var lastOverlay: MediaOverlay? = null
    private var failureAtEnd: Exception? = null
    private var requestCount = 0

    var currentPar: Int = -1
        private set
    var rate: Float = 1f
        private set

    val isPlaying: Boolean get() = player?.isPlaying == true
    val wantsToPlay: Boolean get() = player?.playWhenReady ?: playWhenLoaded
    val isLoaded: Boolean get() = player != null
    val parCount: Int get() = timeline?.pars?.size ?: 0

    val effectivePar: Int get() = currentPar.takeIf { it >= 0 } ?: startParWhenLoaded ?: -1

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            callbacks.onPlayingChanged(isPlaying)
            if (isPlaying) startPolling() else stopPolling()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_ENDED) return
            val failure = failureAtEnd
            if (failure == null) {
                callbacks.onEnded()
            } else {
                val resumePar = timeline?.pars?.size ?: 0
                val request = requestCount
                scope.launch { if (request == requestCount) failAt(failure, resumePar) }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = publishPosition()

        override fun onPlayerError(error: PlaybackException) {
            logcat(LogPriority.ERROR, error) { "Narration playback error" }
            val resumePar = currentPar.coerceAtLeast(0)
            val request = requestCount
            scope.launch { if (request == requestCount) failAt(error, resumePar) }
        }
    }

    /** Keeps [overlay] ready at [startPar]; its audio is extracted on the first [play]. */
    fun prepare(overlay: MediaOverlay, startPar: Int = 0) {
        release()
        val timeline = NarrationTimeline(overlay.pars)
        if (timeline.pars.isEmpty()) return
        lastOverlay = overlay
        this.timeline = timeline
        startParWhenLoaded = startPar.coerceIn(timeline.pars.indices)
    }

    /** Extracts the audio and prepares playback at [startPar] without starting it. */
    fun load(overlay: MediaOverlay, startPar: Int = 0) {
        release()
        val timeline = NarrationTimeline(overlay.pars)
        if (timeline.pars.isEmpty()) return
        lastOverlay = overlay
        startParWhenLoaded = startPar.coerceIn(timeline.pars.indices)
        this.timeline = timeline

        loadJob = scope.launch {
            var laterFailure: Exception? = null
            val items = try {
                withContext(Dispatchers.IO) {
                    val built = ArrayList<MediaItem>()
                    for (index in timeline.segments.indices) {
                        ensureActive()
                        try {
                            built += mediaItem(timeline, index) { isActive }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (built.isEmpty()) throw e
                            logcat(LogPriority.ERROR, e) { "Narration audio extraction failed at segment $index" }
                            laterFailure = e
                            break
                        }
                    }
                    built
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launch
                logcat(LogPriority.ERROR, e) { "Narration audio extraction failed" }
                audioSource.release()
                callbacks.onError(e)
                return@launch
            }
            val playable = if (items.size < timeline.segments.size) {
                NarrationTimeline(timeline.pars.subList(0, timeline.segments[items.size].firstPar))
            } else {
                timeline
            }
            val failure = laterFailure

            val requested = startParWhenLoaded ?: 0
            if (failure != null && requested >= playable.pars.size) {
                failAt(failure, requested)
                return@launch
            }
            val start = requested.coerceIn(playable.pars.indices)
            // MP3s without a seek table are otherwise unseekable, so a clip starting past 0 could not play.
            val extractors = DefaultExtractorsFactory()
                .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
                .setConstantBitrateSeekingEnabled(true)
            var created: ExoPlayer? = null
            val exo = try {
                ExoPlayer.Builder(context, DefaultMediaSourceFactory(context, extractors))
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                            .setUsage(C.USAGE_MEDIA)
                            .build(),
                        true,
                    )
                    .setHandleAudioBecomingNoisy(true)
                    .setWakeMode(C.WAKE_MODE_LOCAL)
                    .build()
                    .also { created = it }
                    .apply {
                        addListener(playerListener)
                        setMediaItems(items)
                        playbackParameters = PlaybackParameters(rate)
                        val (segment, position) = playable.seekTarget(start)
                        seekTo(segment, position)
                        prepare()
                    }
            } catch (e: Exception) {
                created?.release()
                if (!isActive) return@launch
                audioSource.release()
                logcat(LogPriority.ERROR, e) { "Narration player setup failed" }
                callbacks.onError(e)
                return@launch
            }
            player = exo
            this@NarrationController.timeline = playable
            failureAtEnd = failure
            startParWhenLoaded = null
            publishPar(start)
            if (playWhenLoaded) {
                playWhenLoaded = false
                exo.play()
            }
        }
    }

    private fun mediaItem(timeline: NarrationTimeline, segmentIndex: Int, isActive: () -> Boolean): MediaItem {
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(timeline.clipStartMs(segmentIndex))
            .apply { timeline.clipEndMs(segmentIndex)?.let { setEndPositionMs(it) } }
            // Fragmented MP4 without an index is unseekable; it is then played up to the clip start instead.
            .setAllowUnseekableMedia(true)
            .build()
        return MediaItem.Builder()
            .setUri(Uri.fromFile(audioSource.fileFor(timeline.segments[segmentIndex].audioHref, isActive)))
            .setClippingConfiguration(clipping)
            .build()
    }

    fun play() {
        requestCount++
        val loaded = player
        if (loaded == null) {
            val overlay = lastOverlay
            if (loadJob?.isActive != true && overlay != null) {
                // Not extracted yet, or the extraction failed: start from the requested or current position.
                load(overlay, startParWhenLoaded ?: currentPar.coerceAtLeast(0))
            }
            playWhenLoaded = loadJob?.isActive == true
            return
        }
        // A Resume that runs before the queued report of a truncated end reports it instead of staying silent.
        val failure = failureAtEnd
        if (loaded.playbackState == Player.STATE_ENDED && failure != null) {
            failAt(failure, timeline?.pars?.size ?: 0)
            return
        }
        // A player stays idle after an error until it is prepared again.
        if (loaded.playbackState == Player.STATE_IDLE) loaded.prepare()
        loaded.play()
    }

    fun pause() {
        playWhenLoaded = false
        player?.pause()
    }

    fun cancelLoad() {
        if (loadJob?.isActive != true) return
        loadJob?.cancel()
        playWhenLoaded = false
        audioSource.release()
    }

    fun seekToPar(parIndex: Int): Boolean {
        requestCount++
        val timeline = timeline ?: run {
            lastOverlay?.pars?.indices?.takeIf { !it.isEmpty() }?.let { startParWhenLoaded = parIndex.coerceIn(it) }
            return true
        }
        val target = parIndex.coerceIn(timeline.pars.indices)
        val loaded = player
        if (loaded == null) {
            startParWhenLoaded = target
            return true
        }
        loaded.playerError?.let {
            failAt(it, target)
            return false
        }
        val failure = failureAtEnd
        if (failure != null && parIndex >= timeline.pars.size) {
            failAt(failure, parIndex)
            return false
        }
        val (segment, position) = timeline.seekTarget(target)
        loaded.seekTo(segment, position)
        publishPar(target)
        return true
    }

    /** Publishes the current par again, for a new session on a player that kept its position. */
    fun republishPar() {
        val timeline = timeline ?: return
        if (currentPar in timeline.pars.indices) callbacks.onParChanged(currentPar, timeline.pars[currentPar])
    }

    fun step(delta: Int, skipSkippable: Boolean = false) {
        require(delta == 1 || delta == -1)
        val pars = lastOverlay?.pars ?: return
        val from = (if (player == null) startParWhenLoaded ?: currentPar else currentPar).coerceAtLeast(0)
        // The whole overlay, not the playable prefix, so Next can still reach a par whose audio failed.
        NarrationTimeline.step(pars, from, delta, skipSkippable)?.let(::seekToPar)
    }

    fun seekToFragment(fragmentId: String): Boolean {
        val index = lastOverlay?.pars?.indexOfFirst { it.fragmentId == fragmentId }?.takeIf { it >= 0 } ?: return true
        return seekToPar(index)
    }

    fun setRate(value: Float) {
        if (value.isNaN()) return
        rate = value.coerceIn(MIN_RATE, MAX_RATE)
        player?.playbackParameters = PlaybackParameters(rate)
    }

    fun release() {
        loadJob?.cancel()
        playWhenLoaded = false
        stopPolling()
        player?.apply {
            removeListener(playerListener)
            release()
        }
        player = null
        timeline = null
        startParWhenLoaded = null
        currentPar = -1
        failureAtEnd = null
        requestCount++
        audioSource.release()
    }

    private fun failAt(error: Exception, resumePar: Int) {
        release()
        startParWhenLoaded = resumePar
        callbacks.onError(error)
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                publishPosition()
                delay(nextParDelayMs() ?: POLL_INTERVAL_MS)
            }
        }
    }

    private fun nextParDelayMs(): Long? {
        val exo = player ?: return null
        val timeline = timeline ?: return null
        val segment = exo.currentMediaItemIndex.takeIf { it in timeline.segments.indices } ?: return null
        val next = currentPar + 1
        if (next !in timeline.pars.indices || timeline.segmentOfPar(next) != segment) return null
        val untilNext = timeline.pars[next].clipBeginMs - timeline.clipStartMs(segment) - exo.currentPosition
        return (untilNext / rate).toLong().coerceIn(1L, POLL_INTERVAL_MS)
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun publishPosition() {
        val exo = player ?: return
        val timeline = timeline ?: return
        val segment = exo.currentMediaItemIndex.takeIf { it in timeline.segments.indices } ?: return
        val par = timeline.parAt(segment, exo.currentPosition)
        val current = timeline.pars.getOrNull(currentPar)
        if (current != null && current.clipBeginMs == timeline.pars[par].clipBeginMs &&
            timeline.segmentOfPar(currentPar) == segment
        ) {
            return
        }
        publishPar(par)
    }

    private fun publishPar(parIndex: Int) {
        val timeline = timeline ?: return
        if (parIndex == currentPar) return
        currentPar = parIndex
        callbacks.onParChanged(parIndex, timeline.pars[parIndex])
    }

    companion object {
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 3f
        private const val POLL_INTERVAL_MS = 100L
    }
}
