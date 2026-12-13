package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import java.text.BreakIterator

object TtsTextUtils {

    // Decorative divider lines: runs of dashes, equals, underscores, tildes, asterisks, hashes
    // or bullets, with no letter or digit. \p{Pd} covers -, ‐, –, — and ― in one class.
    private val separatorLineRegex = Regex("^[=\\p{Pd}~*#_·•\\s]{3,}$")

    /**
     * True for decorative separator lines ("=====", "***", "---"). They are detected as
     * paragraphs so paragraph indexes stay aligned with the viewers' paragraph lists, but
     * TTS produces no chunks for them instead of reading the punctuation aloud.
     */
    fun isSeparatorOnly(text: String): Boolean = separatorLineRegex.matches(text.trim())

    fun newlineParagraphBounds(text: String): List<Pair<Int, Int>> {
        val bounds = mutableListOf<Pair<Int, Int>>()
        var offset = 0
        for (line in text.split("\n")) {
            if (line.isNotBlank()) bounds.add(offset to offset + line.length)
            offset += line.length + 1
        }
        return bounds
    }

    fun splitTextForTts(text: String, maxLength: Int): List<String> {
        val chunks = mutableListOf<String>()
        val hasSpaces = ' ' in text
        var remaining = text

        while (remaining.isNotEmpty()) {
            if (remaining.length <= maxLength) {
                chunks.add(remaining)
                break
            }

            var breakPoint = maxLength

            val slice = remaining.substring(0, maxLength)
            val sentenceEnd = slice.lastIndexOfAny(charArrayOf('.', '!', '?', '\n'))
            if (sentenceEnd > maxLength / 2) {
                breakPoint = sentenceEnd + 1
            } else {
                val lastSpace = slice.lastIndexOf(' ')
                if (lastSpace > maxLength / 2) {
                    breakPoint = lastSpace + 1
                } else if (hasSpaces) {
                    val nextSpace = remaining.indexOf(' ')
                    if (nextSpace > 0) {
                        breakPoint = nextSpace + 1
                    } else {
                        chunks.add(remaining.trim())
                        break
                    }
                }
            }

            chunks.add(remaining.substring(0, breakPoint).trim())
            remaining = remaining.substring(breakPoint).trim()
        }

        return chunks
    }

    fun sentenceStart(text: String, offset: Int): Int {
        if (offset <= 0 || text.isEmpty()) return 0
        val iterator = BreakIterator.getSentenceInstance()
        iterator.setText(text)
        val target = offset.coerceAtMost(text.length - 1)
        return if (iterator.isBoundary(target)) target else iterator.preceding(target).coerceAtLeast(0)
    }

    fun getChunkIndexFromOffset(charOffset: Int, ttsChunks: List<String>): Int {
        var currentOffset = 0
        for ((index, chunk) in ttsChunks.withIndex()) {
            if (currentOffset + chunk.length > charOffset) return index
            currentOffset += chunk.length
        }
        return (ttsChunks.size - 1).coerceAtLeast(0)
    }

    fun computeTtsStepTargetChunk(
        delta: Int,
        ttsPaused: Boolean,
        ttsResumeChunkIndex: Int,
        ttsCurrentChunkIndex: Int,
        ttsChunks: List<String>,
        ttsChunkParagraphIndexes: List<Int>,
    ): Int {
        val currentChunk = (if (ttsPaused) ttsResumeChunkIndex else ttsCurrentChunkIndex)
            .coerceIn(0, (ttsChunks.size - 1).coerceAtLeast(0))
        val currentParagraph = ttsChunkParagraphIndexes.getOrElse(currentChunk) { currentChunk }
        val maxParagraph = (ttsChunkParagraphIndexes.maxOrNull() ?: currentParagraph).coerceAtLeast(0)
        val targetParagraph = (currentParagraph + delta).coerceIn(0, maxParagraph)
        return ttsChunkParagraphIndexes.indexOfFirst { it >= targetParagraph }
            .takeIf { it >= 0 }
            ?: currentChunk
    }

    /** Midpoint chunk of the chunks whose paragraph falls in [paragraphRange], or of all chunks when it is null. */
    fun midpointChunkIndex(chunkParagraphIndexes: List<Int>, paragraphRange: IntRange?): Int? {
        if (paragraphRange == null) return chunkParagraphIndexes.size.takeIf { it > 0 }?.let { it / 2 }
        val first = chunkParagraphIndexes.indexOfFirst { it in paragraphRange }
        if (first < 0) return null
        val last = chunkParagraphIndexes.indexOfLast { it in paragraphRange }
        return first + (last - first + 1) / 2
    }
}
