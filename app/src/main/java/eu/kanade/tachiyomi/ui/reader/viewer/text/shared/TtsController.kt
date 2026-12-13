package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import logcat.LogPriority
import logcat.logcat
import java.util.Locale

class TtsController(
    private val context: Context,
    private val preferences: ReaderPreferences,
    private val scope: CoroutineScope,
    private val callbacks: Callbacks,
) : TextToSpeech.OnInitListener {

    interface Callbacks {
        fun onInitialized(pendingRequest: StartRequest?)
        fun getCurrentPage(): ReaderPage?
        fun onHighlightChunk(chunkIndex: Int, chunk: String, startOffset: Int, paragraphIndex: Int)
        fun onChunkStart(chunkIndex: Int) {}
        fun onClearHighlights()
        fun onLastChunkDone()
        fun runOnUiThread(action: () -> Unit)
    }

    enum class StartRequest { NORMAL, VIEWPORT }

    private var tts: TextToSpeech? = null
    var ttsInitialized = false
        private set

    var isTtsAutoPlay = false
    var ttsPaused = false

    var ttsChunks: List<String> = emptyList()
        private set
    var ttsChunkParagraphIndexes: List<Int> = emptyList()
        private set
    var ttsChunkStartOffsets: List<Int> = emptyList()
        private set

    var ttsPlaybackChapterIndex: Int = 0
        private set
    var ttsPlaybackChapterId: Long? = null
        private set

    @Volatile var ttsCurrentChunkIndex = 0

    @Volatile var ttsResumeChunkIndex: Int = 0
    var ttsViewportParagraphIndex: Int = 0
    var hasViewportStartOverride: Boolean = false
    var startCharOffset: Int? = null

    // Dragged starts back up to the sentence start; a tap keeps the exact first visible line.
    var alignStartToSentence: Boolean = false
    var pendingStartRequest: StartRequest? = null

    @Volatile private var cutChunkIndex = -1
    private var cutChunkOffset = 0

    fun ensureInitialized() {
        if (tts == null) {
            try {
                tts = TextToSpeech(context, this)
                logcat(LogPriority.DEBUG) { "TTS: Initialization started" }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "TTS: Failed to create instance: ${e.message}" }
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsInitialized = true
            applySettings()
            setupListener()
            val pending = pendingStartRequest
            pendingStartRequest = null
            callbacks.runOnUiThread {
                callbacks.onInitialized(pending)
            }
        } else {
            ttsInitialized = false
            logcat(LogPriority.ERROR) { "TTS initialization failed with status: $status" }
        }
    }

    @Volatile private var speakRequest = 0

    // Where the engine is inside the utterance of spokenRangeChunk, relative to the text it was given.
    @Volatile private var spokenRangeChunk = -1

    @Volatile private var spokenRangeStart = 0

    // The range start reached in the resume chunk when paused, for engines that report ranges.
    private var pausedSpokenStart = 0
    private var pausedSpokenChunk = -1

    private fun utteranceRequest(utteranceId: String?): Int? =
        utteranceId?.removePrefix("tts_utterance_")?.substringBefore('_')?.toIntOrNull()

    private fun currentUtteranceChunk(utteranceId: String?): Int? {
        val parts = utteranceId?.removePrefix("tts_utterance_")?.split('_') ?: return null
        if (parts.size != 2 || parts[0].toIntOrNull() != speakRequest) return null
        return parts[1].toIntOrNull()
    }

    private fun setupListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                currentUtteranceChunk(utteranceId)?.let { chunkIndex ->
                    ttsCurrentChunkIndex = chunkIndex
                    spokenRangeChunk = -1
                    if (chunkIndex != cutChunkIndex) cutChunkIndex = -1
                    callbacks.runOnUiThread { callbacks.onChunkStart(chunkIndex) }
                    if (preferences.novelTtsEnableHighlight.get()) {
                        val fullChunk = ttsChunks.getOrNull(chunkIndex) ?: return
                        // Only the spoken part of a chunk the start cut into.
                        val cut = if (chunkIndex == cutChunkIndex) cutChunkOffset.coerceIn(0, fullChunk.length) else 0
                        val chunk = fullChunk.substring(cut)
                        val startOffset = ttsChunkStartOffsets.getOrElse(chunkIndex) { 0 } + cut
                        val paragraphIndex = ttsChunkParagraphIndexes.getOrElse(chunkIndex) { chunkIndex }
                        callbacks.runOnUiThread {
                            callbacks.onHighlightChunk(chunkIndex, chunk, startOffset, paragraphIndex)
                        }
                    }
                }
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                val chunkIndex = currentUtteranceChunk(utteranceId) ?: return
                spokenRangeStart = start
                spokenRangeChunk = chunkIndex
            }

            override fun onDone(utteranceId: String?) {
                val finishedIndex = currentUtteranceChunk(utteranceId) ?: return
                val isLastChunk = finishedIndex >= ttsChunks.size - 1
                if (isLastChunk && isTtsAutoPlay && preferences.novelTtsAutoNextChapter.get()) {
                    // The validated utterance's own request, since a pause can bump speakRequest meanwhile.
                    val request = utteranceRequest(utteranceId)
                    callbacks.runOnUiThread {
                        scope.launch {
                            delay(LAST_CHUNK_DONE_DELAY_MS)
                            if (request == speakRequest && isTtsAutoPlay && !ttsPaused && !isSpeaking()) {
                                callbacks.onLastChunkDone()
                            }
                        }
                    }
                } else if (isLastChunk) {
                    callbacks.runOnUiThread {
                        callbacks.onClearHighlights()
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                logcat(LogPriority.ERROR) { "TTS error on utterance: $utteranceId" }
            }
        })
    }

    /**
     * Shift the cached playback chapter index when chapters are removed from the front of the
     * loaded queue (TTS chapter trimming). [ttsPlaybackChapterId] is unaffected, so id-based
     * lookups stay correct regardless. Floors at 0.
     */
    fun shiftPlaybackChapterIndex(removedFromFront: Int) {
        ttsPlaybackChapterIndex = (ttsPlaybackChapterIndex - removedFromFront).coerceAtLeast(0)
    }

    fun speak(text: String, chapterIndex: Int = 0, chapterId: Long? = null, stayPaused: Boolean = false) {
        if (!ttsInitialized || tts == null) {
            logcat(LogPriority.WARN) { "TTS not initialized, cannot speak" }
            return
        }
        ttsPlaybackChapterIndex = chapterIndex
        ttsPlaybackChapterId = chapterId
        applySettings()
        ttsPaused = false

        val maxLength = TextToSpeech.getMaxSpeechInputLength().takeIf { it > 0 } ?: 4000
        // Paragraph indexes stay the newline-bounds indexes the viewers use; separator-only
        // paragraphs keep their index but produce no chunks, so playback and paragraph stepping
        // skip over them instead of reading the divider aloud.
        val chunks = mutableListOf<String>()
        val chunkParagraphIndexes = mutableListOf<Int>()
        for ((paragraphIndex, bound) in TtsTextUtils.newlineParagraphBounds(text).withIndex()) {
            val paragraph = text.substring(bound.first, bound.second)
            if (TtsTextUtils.isSeparatorOnly(paragraph)) continue
            val parts = if (paragraph.length <= maxLength) {
                listOf(paragraph)
            } else {
                TtsTextUtils.splitTextForTts(paragraph, maxLength)
            }
            repeat(parts.size) { chunkParagraphIndexes.add(paragraphIndex) }
            chunks.addAll(parts)
        }
        ttsChunks = chunks
        ttsChunkParagraphIndexes = chunkParagraphIndexes

        if (chunks.isEmpty()) {
            // Nothing speakable (blank or separator-only chapter): reset the start state and stop.
            ttsCurrentChunkIndex = 0
            ttsResumeChunkIndex = 0
            hasViewportStartOverride = false
            startCharOffset = null
            alignStartToSentence = false
            cutChunkIndex = -1
            cutChunkOffset = 0
            return
        }

        // Compute char offset per chunk so Spannable-based highlight can locate the right occurrence.
        val offsets = mutableListOf<Int>()
        var searchFrom = 0
        for (chunk in ttsChunks) {
            val idx = text.indexOf(chunk, searchFrom)
            if (idx >= 0) {
                offsets.add(idx)
                searchFrom = idx + chunk.length
            } else {
                offsets.add(searchFrom)
            }
        }
        ttsChunkStartOffsets = offsets

        ttsCurrentChunkIndex = 0
        val charOffset = startCharOffset
        var firstChunkCut = 0
        val startIndex = if (charOffset != null) {
            val index = offsets.indexOfLast { it <= charOffset }.coerceAtLeast(0)
            offsets.getOrNull(index)?.let { chunkStart ->
                val local = (charOffset - chunkStart).coerceIn(0, ttsChunks[index].length)
                firstChunkCut = (if (alignStartToSentence) TtsTextUtils.sentenceStart(ttsChunks[index], local) else local)
                    .takeIf { it < ttsChunks[index].length } ?: 0
            }
            index
        } else if (hasViewportStartOverride) {
            ttsChunkParagraphIndexes.indexOfFirst { it >= ttsViewportParagraphIndex }
                .takeIf { it >= 0 } ?: 0
        } else {
            0
        }
        hasViewportStartOverride = false
        startCharOffset = null
        alignStartToSentence = false

        val clampedStart = startIndex.coerceIn(0, (ttsChunks.size - 1).coerceAtLeast(0))
        cutChunkIndex = if (firstChunkCut > 0) clampedStart else -1
        cutChunkOffset = firstChunkCut
        ttsCurrentChunkIndex = clampedStart
        if (stayPaused) {
            // Chunks are prepared but nothing is queued; resume() picks up from clampedStart.
            ttsPaused = true
            ttsResumeChunkIndex = clampedStart
            spokenRangeChunk = -1
            pausedSpokenChunk = -1
            return
        }
        speakChunksFrom(clampedStart, firstChunkCut)
    }

    fun speakChunksFrom(startIndex: Int, firstChunkCut: Int = 0) {
        if (ttsChunks.isEmpty() || startIndex >= ttsChunks.size) return
        val request = ++speakRequest
        spokenRangeChunk = -1
        ttsChunks.drop(startIndex).forEachIndexed { i, chunk ->
            val actualIndex = startIndex + i
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val spoken = if (i == 0 && firstChunkCut in 1 until chunk.length) chunk.substring(firstChunkCut) else chunk
            tts?.speak(spoken, mode, null, "tts_utterance_${request}_$actualIndex")
        }
    }

    fun pause() {
        if (ttsInitialized && tts?.isSpeaking == true) {
            ttsPaused = true
            ttsResumeChunkIndex = ttsCurrentChunkIndex
            pausedSpokenChunk = spokenRangeChunk
            pausedSpokenStart = spokenRangeStart
            speakRequest++
            tts?.stop()
        }
    }

    fun resume() {
        if (ttsPaused && ttsChunks.isNotEmpty()) {
            ttsPaused = false
            val base = if (ttsResumeChunkIndex == cutChunkIndex) cutChunkOffset else 0
            // Resumes at the word the engine reached, not the start of the chunk.
            val spoken = if (ttsResumeChunkIndex == pausedSpokenChunk) pausedSpokenStart else 0
            val cut = base + spoken
            if (spoken > 0) {
                cutChunkIndex = ttsResumeChunkIndex
                cutChunkOffset = cut
            }
            speakChunksFrom(ttsResumeChunkIndex, cut)
        }
    }

    fun stop() {
        isTtsAutoPlay = false
        ttsPaused = false
        pendingStartRequest = null
        ttsChunks = emptyList()
        ttsChunkParagraphIndexes = emptyList()
        ttsChunkStartOffsets = emptyList()
        ttsCurrentChunkIndex = 0
        ttsResumeChunkIndex = 0
        hasViewportStartOverride = false
        startCharOffset = null
        alignStartToSentence = false
        cutChunkIndex = -1
        spokenRangeChunk = -1
        speakRequest++
        if (ttsInitialized) tts?.stop()
        ttsPlaybackChapterIndex = 0
        ttsPlaybackChapterId = null
        callbacks.runOnUiThread { callbacks.onClearHighlights() }
    }

    fun stepParagraph(delta: Int, onEmpty: () -> Unit) {
        if (delta == 0) return
        if (ttsChunks.isEmpty()) {
            onEmpty()
            return
        }

        val target = TtsTextUtils.computeTtsStepTargetChunk(
            delta,
            ttsPaused,
            ttsResumeChunkIndex,
            ttsCurrentChunkIndex,
            ttsChunks,
            ttsChunkParagraphIndexes,
        )
        startFromChunk(target)
    }

    /**
     * Jumps directly to the first chunk of [paragraphIndex] (a media-notification seek, or any
     * future direct paragraph-jump caller) - as opposed to [stepParagraph]'s relative +/-1 move.
     * No-ops if nothing is loaded; clamps past the end to the last chunk.
     */
    fun seekToParagraph(paragraphIndex: Int) {
        if (ttsChunks.isEmpty()) return
        val target = ttsChunkParagraphIndexes.indexOfFirst { it >= paragraphIndex }
            .takeIf { it >= 0 } ?: (ttsChunks.size - 1)
        startFromChunk(target)
    }

    private fun startFromChunk(target: Int) {
        cutChunkIndex = -1
        ttsResumeChunkIndex = target
        ttsCurrentChunkIndex = target
        ttsPaused = false
        tts?.stop()
        speakChunksFrom(target)
    }

    fun currentCharOffset(): Int? {
        if (ttsChunks.isEmpty()) return null
        val current = (if (ttsPaused) ttsResumeChunkIndex else ttsCurrentChunkIndex).coerceIn(0, ttsChunks.size - 1)
        val cut = if (current == cutChunkIndex) cutChunkOffset else 0
        val spoken = when {
            ttsPaused -> if (current == pausedSpokenChunk) pausedSpokenStart else 0
            current == spokenRangeChunk -> spokenRangeStart
            else -> 0
        }
        return ttsChunkStartOffsets.getOrNull(current)?.plus(cut + spoken)
    }

    fun isSpeaking(): Boolean = ttsInitialized && tts?.isSpeaking == true
    fun isPaused(): Boolean = ttsPaused
    fun isStarting(): Boolean =
        pendingStartRequest != null || (!ttsInitialized && tts != null) || (ttsChunks.isEmpty() && isTtsAutoPlay)

    /**
     * Current (paragraphIndex, paragraphCount) - distinct from chunk index/count: a paragraph too
     * long for a single TTS utterance splits into multiple chunks (see [speak]), so paragraph
     * count is always <= chunk count. Used by the media notification for a "paragraph N of M"
     * display and as the seek-bar's position/duration basis.
     */
    fun getParagraphProgress(): Pair<Int, Int> {
        if (ttsChunks.isEmpty()) return 0 to 0
        val current = (if (ttsPaused) ttsResumeChunkIndex else ttsCurrentChunkIndex)
            .coerceIn(0, ttsChunks.size - 1)
        val paragraphIndex = ttsChunkParagraphIndexes.getOrElse(current) { current }
        val paragraphCount = (ttsChunkParagraphIndexes.maxOrNull() ?: current) + 1
        return paragraphIndex to paragraphCount
    }

    fun applySettings() {
        tts?.let { engine ->
            val voicePref = preferences.novelTtsVoice.get()
            if (voicePref.isNotEmpty()) {
                val selected = engine.voices?.find { it.name == voicePref }
                if (selected != null) {
                    engine.voice = selected
                } else {
                    try {
                        engine.language = Locale.forLanguageTag(voicePref)
                    } catch (e: Exception) {
                        engine.language = Locale.getDefault()
                    }
                }
            } else {
                engine.language = Locale.getDefault()
            }
            engine.setSpeechRate(preferences.novelTtsSpeed.get())
            engine.setPitch(preferences.novelTtsPitch.get())
        }
    }

    fun getAvailableVoices(): List<Pair<String, String>> =
        tts?.voices?.map { voice ->
            Pair(voice.name, "${voice.locale.displayLanguage} (${voice.name})")
        }?.sortedBy { it.second } ?: emptyList()

    fun getCurrentVoiceName(): String =
        tts?.voice?.name ?: preferences.novelTtsVoice.get()

    fun destroy() {
        tts?.stop()
        callbacks.runOnUiThread { callbacks.onClearHighlights() }
        tts?.shutdown()
        tts = null
        ttsInitialized = false
    }

    companion object {
        private const val LAST_CHUNK_DONE_DELAY_MS = 500L
    }
}
