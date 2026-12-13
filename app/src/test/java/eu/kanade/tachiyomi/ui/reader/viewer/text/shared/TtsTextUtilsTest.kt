package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TtsTextUtilsTest {

    // ── splitTextForTts ──────────────────────────────────────────────────────

    @Test
    fun `splitTextForTts returns single chunk when text fits within maxLength`() {
        val text = "Short sentence."
        val chunks = TtsTextUtils.splitTextForTts(text, 100)
        assertEquals(listOf("Short sentence."), chunks)
    }

    @Test
    fun `splitTextForTts splits at sentence boundary when available`() {
        val sentence1 = "This is the first sentence."
        val sentence2 = "This is the second sentence which makes the combined text too long for the limit."
        val text = "$sentence1 $sentence2"
        val chunks = TtsTextUtils.splitTextForTts(text, sentence1.length + 5)
        // First chunk should end at the sentence boundary (after the period).
        assertTrue(chunks.first().endsWith("."), "Expected first chunk to end at sentence boundary")
        assertTrue(chunks.size >= 2)
        // Reconstruct: trimmed chunks should cover all meaningful content.
        val rejoined = chunks.joinToString(" ")
        assertTrue(rejoined.contains("first sentence"))
        assertTrue(rejoined.contains("second sentence"))
    }

    @Test
    fun `splitTextForTts splits at word boundary when no sentence end found in first half`() {
        // 30 chars, no sentence ender in first 15 chars, but has a space
        val text = "abcdefghij klmnopqrstuvwxyzabcde"
        val chunks = TtsTextUtils.splitTextForTts(text, 15)
        // The break should land at the space (index 10), not mid-word.
        assertTrue(chunks.first().trim().isNotEmpty())
        chunks.forEach { chunk -> assertTrue(chunk.isNotEmpty()) }
        assertEquals(text.replace("\\s+".toRegex(), " ").trim(), chunks.joinToString(" ").trim())
    }

    @Test
    fun `splitTextForTts handles text exactly at maxLength`() {
        val text = "x".repeat(100)
        val chunks = TtsTextUtils.splitTextForTts(text, 100)
        assertEquals(1, chunks.size)
        assertEquals(text, chunks[0])
    }

    @Test
    fun `splitTextForTts produces chunks all within maxLength`() {
        val text = "Word ".repeat(200).trim() // 1000 chars
        val maxLen = 50
        val chunks = TtsTextUtils.splitTextForTts(text, maxLen)
        assertTrue(chunks.isNotEmpty())
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= maxLen, "Chunk exceeded maxLength: '${chunk.take(60)}…'")
        }
    }

    @Test
    fun `splitTextForTts empty string returns empty list`() {
        val chunks = TtsTextUtils.splitTextForTts("", 100)
        assertTrue(chunks.isEmpty() || chunks == listOf(""))
    }

    @Test
    fun `splitTextForTts respects maxLength when text has no spaces`() {
        // A long URL or CJK string with no spaces must still be capped at maxLength,
        // not returned as one oversized chunk.
        val text = "a".repeat(300)
        val maxLen = 100
        val chunks = TtsTextUtils.splitTextForTts(text, maxLen)
        assertTrue(chunks.isNotEmpty())
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= maxLen, "Chunk exceeded maxLength: length=${chunk.length}")
        }
        assertEquals(text, chunks.joinToString(""))
    }

    // ── computeTtsStepTargetChunk ────────────────────────────────────────────

    private fun step(
        delta: Int,
        currentChunk: Int,
        chunks: List<String>,
        paragraphIndexes: List<Int>,
        paused: Boolean = false,
        resumeChunk: Int = 0,
    ) = TtsTextUtils.computeTtsStepTargetChunk(
        delta = delta,
        ttsPaused = paused,
        ttsResumeChunkIndex = resumeChunk,
        ttsCurrentChunkIndex = currentChunk,
        ttsChunks = chunks,
        ttsChunkParagraphIndexes = paragraphIndexes,
    )

    // 3 paragraphs, 1 chunk each
    private val threeParaChunks = listOf("p0", "p1", "p2")
    private val threeParaIndexes = listOf(0, 1, 2)

    @Test
    fun `step +1 from first paragraph moves to second`() {
        assertEquals(1, step(1, 0, threeParaChunks, threeParaIndexes))
    }

    @Test
    fun `step +1 from last paragraph stays at last`() {
        assertEquals(2, step(1, 2, threeParaChunks, threeParaIndexes))
    }

    @Test
    fun `step -1 from second paragraph moves to first`() {
        assertEquals(0, step(-1, 1, threeParaChunks, threeParaIndexes))
    }

    @Test
    fun `step -1 from first paragraph stays at first`() {
        assertEquals(0, step(-1, 0, threeParaChunks, threeParaIndexes))
    }

    @Test
    fun `step +2 skips two paragraphs`() {
        assertEquals(2, step(2, 0, threeParaChunks, threeParaIndexes))
    }

    @Test
    fun `step uses resumeChunk when paused`() {
        // paused at chunk 2 (paragraph 2), step back should go to paragraph 1
        val result = step(
            delta = -1,
            currentChunk = 0,
            chunks = threeParaChunks,
            paragraphIndexes = threeParaIndexes,
            paused = true,
            resumeChunk = 2,
        )
        assertEquals(1, result)
    }

    @Test
    fun `step uses ttsCurrentChunkIndex when not paused`() {
        // currentChunk=1 (paragraph 1), step forward should go to paragraph 2
        val result = step(
            delta = 1,
            currentChunk = 1,
            chunks = threeParaChunks,
            paragraphIndexes = threeParaIndexes,
            paused = false,
            resumeChunk = 0,
        )
        assertEquals(2, result)
    }

    @Test
    fun `step with multiple chunks per paragraph lands on first chunk of target paragraph`() {
        // paragraph 0 → chunks 0,1,2; paragraph 1 → chunks 3,4
        val chunks = listOf("p0c0", "p0c1", "p0c2", "p1c0", "p1c1")
        val indexes = listOf(0, 0, 0, 1, 1)
        // From chunk 0 (para 0), step +1 → first chunk of para 1 = chunk 3
        assertEquals(3, step(1, 0, chunks, indexes))
    }

    @Test
    fun `step back from middle of multi-chunk paragraph goes to para 0 start`() {
        val chunks = listOf("p0c0", "p0c1", "p1c0")
        val indexes = listOf(0, 0, 1)
        // At chunk 1 (still para 0), step -1 should clamp at para 0 → chunk 0
        assertEquals(0, step(-1, 1, chunks, indexes))
    }

    @Test
    fun `step with empty chunks returns 0`() {
        assertEquals(0, step(1, 0, emptyList(), emptyList()))
    }

    @Test
    fun `step 0 delta stays in same paragraph`() {
        val result = step(0, 1, threeParaChunks, threeParaIndexes)
        val resultParagraph = threeParaIndexes[result]
        assertEquals(threeParaIndexes[1], resultParagraph)
    }

    // ── getChunkIndexFromOffset ──────────────────────────────────────────────

    @Test
    fun `getChunkIndexFromOffset returns 0 for empty chunk list`() {
        assertEquals(0, TtsTextUtils.getChunkIndexFromOffset(5, emptyList()))
    }

    @Test
    fun `getChunkIndexFromOffset returns 0 for offset in first chunk`() {
        val chunks = listOf("hello", "world", "!")
        assertEquals(0, TtsTextUtils.getChunkIndexFromOffset(0, chunks))
        assertEquals(0, TtsTextUtils.getChunkIndexFromOffset(4, chunks))
    }

    @Test
    fun `getChunkIndexFromOffset returns correct index at chunk boundary`() {
        val chunks = listOf("hello", "world", "!")
        // "hello" = 5 chars, offset 5 = start of "world"
        assertEquals(1, TtsTextUtils.getChunkIndexFromOffset(5, chunks))
        // "helloworld" = 10 chars, offset 10 = start of "!"
        assertEquals(2, TtsTextUtils.getChunkIndexFromOffset(10, chunks))
    }

    @Test
    fun `getChunkIndexFromOffset returns 0 when offset past end`() {
        val chunks = listOf("abc")
        assertEquals(0, TtsTextUtils.getChunkIndexFromOffset(999, chunks))
    }

    @Test
    fun `newlineParagraphBounds skips blank lines and keeps offsets into the original text`() {
        val text = "One\n\n  \nTwo words\nThree"
        val bounds = TtsTextUtils.newlineParagraphBounds(text)
        assertEquals(listOf("One", "Two words", "Three"), bounds.map { (s, e) -> text.substring(s, e) })
    }

    @Test
    fun `newlineParagraphBounds is empty for blank text`() {
        assertTrue(TtsTextUtils.newlineParagraphBounds(" \n\n").isEmpty())
    }

    // ── isSeparatorOnly ──────────────────────────────────────────────────────

    @Test
    fun `decorative divider lines are detected as separators`() {
        listOf(
            "=====", "---", "___", "***", "###", "~~~",
            "- - -", "* * *", "\u2014\u2014\u2014", "\u2022 \u2022 \u2022", "== = =",
        ).forEach { separator ->
            assertTrue(TtsTextUtils.isSeparatorOnly(separator), "Expected '$separator' to be a separator")
        }
    }

    @Test
    fun `real text is never detected as a separator`() {
        listOf(
            "Hello world",
            "Chapter 1",
            "--- oz",
            "2 + 2",
            "*emphasis*",
            "...",
            "a-b-c",
        ).forEach { text ->
            assertFalse(TtsTextUtils.isSeparatorOnly(text), "Expected '$text' to be spoken")
        }
    }

    @Test
    fun `separator-only paragraphs produce no chunks but keep their paragraph index`() {
        // Mirrors TtsController.speak: separators keep their newline-bounds index so the
        // viewers' paragraph lists stay aligned, but no chunk is built for them.
        val text = "First\n=====\nSecond"
        val bounds = TtsTextUtils.newlineParagraphBounds(text)
        val chunks = mutableListOf<String>()
        val chunkParagraphIndexes = mutableListOf<Int>()
        bounds.forEachIndexed { paragraphIndex, (start, end) ->
            val paragraph = text.substring(start, end)
            if (TtsTextUtils.isSeparatorOnly(paragraph)) return@forEachIndexed
            chunks.add(paragraph)
            chunkParagraphIndexes.add(paragraphIndex)
        }
        assertEquals(listOf("First", "Second"), chunks)
        assertEquals(listOf(0, 2), chunkParagraphIndexes)
    }

    @Test
    fun `paragraph stepping skips over separator paragraphs`() {
        // Paragraph 1 is a separator with no chunks; step +1 from paragraph 0 lands on paragraph 2.
        val target = TtsTextUtils.computeTtsStepTargetChunk(
            delta = 1,
            ttsPaused = false,
            ttsResumeChunkIndex = 0,
            ttsCurrentChunkIndex = 0,
            ttsChunks = listOf("First", "Second"),
            ttsChunkParagraphIndexes = listOf(0, 2),
        )
        assertEquals(1, target)
    }

    @Test
    fun `midpointChunkIndex uses all chunks when no paragraph range is given`() {
        assertEquals(2, TtsTextUtils.midpointChunkIndex(listOf(0, 1, 2, 3, 4), null))
        assertEquals(null, TtsTextUtils.midpointChunkIndex(emptyList(), null))
    }

    @Test
    fun `midpointChunkIndex measures only the chunks of the paragraph range`() {
        // Paragraphs 0..1 belong to the playback chapter, 2..5 to a chapter appended after it.
        val chunkParagraphIndexes = listOf(0, 0, 1, 1, 2, 3, 4, 5, 5, 5)
        assertEquals(2, TtsTextUtils.midpointChunkIndex(chunkParagraphIndexes, 0..1))
        assertEquals(7, TtsTextUtils.midpointChunkIndex(chunkParagraphIndexes, 2..5))
    }

    @Test
    fun `midpointChunkIndex returns null when no chunk is in the paragraph range`() {
        assertEquals(null, TtsTextUtils.midpointChunkIndex(listOf(0, 1), 5..6))
    }
}
