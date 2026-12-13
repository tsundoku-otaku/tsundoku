package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TtsImageAnnouncementTest {

    private val img = TtsImageAnnouncement.IMAGE_CHAR

    // ── placeholderFor ───────────────────────────────────────────────────────

    @Test
    fun `placeholderFor is null when off`() {
        assertNull(TtsImageAnnouncement.placeholderFor(TtsImageAnnouncement.MODE_OFF, "alt"))
    }

    @Test
    fun `placeholderFor image mode ignores alt text`() {
        assertEquals("Image.", TtsImageAnnouncement.placeholderFor(TtsImageAnnouncement.MODE_IMAGE, "A chart"))
    }

    @Test
    fun `placeholderFor alt mode leads with Image and falls back when blank`() {
        assertEquals(
            "Image. A sunset over the sea.",
            TtsImageAnnouncement.placeholderFor(TtsImageAnnouncement.MODE_ALT, "  A sunset over the sea.  "),
        )
        assertEquals("Image.", TtsImageAnnouncement.placeholderFor(TtsImageAnnouncement.MODE_ALT, "   "))
        assertEquals("Image.", TtsImageAnnouncement.placeholderFor(TtsImageAnnouncement.MODE_ALT, null))
    }

    @Test
    fun `placeholderFor collapses whitespace in alt text and keeps existing punctuation`() {
        assertEquals(
            "Image. Line one. Line two!",
            TtsImageAnnouncement.placeholderFor(TtsImageAnnouncement.MODE_ALT, "Line one.\n  Line two!"),
        )
        assertEquals("Image. Really?", TtsImageAnnouncement.placeholderFor(TtsImageAnnouncement.MODE_ALT, "Really?"))
    }

    // ── build ────────────────────────────────────────────────────────────────

    @Test
    fun `build returns null when off or when text has no images`() {
        assertNull(TtsImageAnnouncement.build("No images here", TtsImageAnnouncement.MODE_IMAGE) { null })
        assertNull(TtsImageAnnouncement.build("Text ${img}here", TtsImageAnnouncement.MODE_OFF) { null })
    }

    @Test
    fun `build replaces image with announcement`() {
        val text = "Before${img}After"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_IMAGE) { null }!!
        assertEquals("Before Image. After", spoken.text)
    }

    @Test
    fun `build uses alt text per image in order`() {
        val text = "${img}mid${img}"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_ALT) { i ->
            listOf("First picture", null)[i]
        }!!
        assertEquals("Image. First picture. mid Image.", spoken.text)
    }

    @Test
    fun `build adds no newlines so paragraph indexes stay aligned`() {
        val text = "Para one\n${img}\nPara two"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_IMAGE) { null }!!
        assertEquals(TtsTextUtils.newlineParagraphBounds(text).size, TtsTextUtils.newlineParagraphBounds(spoken.text).size)
    }

    @Test
    fun `offset maps round-trip through text offsets`() {
        val text = "Before${img}After"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_IMAGE) { null }!!

        // Every source char that is not an image maps to the spoken char for it and back.
        text.forEachIndexed { i, c ->
            if (c != img) {
                val spokenOffset = spoken.toSpokenOffset(i)
                assertEquals(c, spoken.text[spokenOffset])
                assertEquals(i, spoken.toSourceOffset(spokenOffset))
            }
        }
        // The image itself maps to the start of its announcement.
        val imageSpoken = spoken.toSpokenOffset(6)
        assertEquals('I', spoken.text[imageSpoken])
        assertEquals(6, spoken.toSourceOffset(imageSpoken))
        // End offsets survive.
        assertEquals(spoken.text.length, spoken.toSpokenOffset(text.length))
        assertEquals(text.length, spoken.toSourceOffset(spoken.text.length))
    }

    @Test
    fun `spoken range of a suffix chunk maps to the right source range`() {
        val text = "Hello${img}world"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_ALT) { "A diagram" }!!
        assertEquals("Hello Image. A diagram. world", spoken.text)

        // Chunk speaking "Image. A diagram. world" starting at the announcement.
        val chunkStart = spoken.toSpokenOffset(5) // at the first char of the announcement
        val chunk = spoken.text.substring(chunkStart)
        val sourceStart = spoken.toSourceOffset(chunkStart)
        val sourceEnd = spoken.toSourceOffset(chunkStart + chunk.length)
        assertEquals("Image. A diagram. world", spoken.text.substring(chunkStart))
        assertEquals(5, sourceStart)
        assertEquals(text.length, sourceEnd)
        assertTrue(text.substring(sourceStart, sourceEnd).endsWith("world"))
    }

    @Test
    fun `consecutive images each get an announcement`() {
        val text = "$img$img"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_IMAGE) { null }!!
        assertEquals("Image. Image.", spoken.text)
    }

    // ── toSourceEndOffset ────────────────────────────────────────────────────

    @Test
    fun `range end inside an announcement maps one past the image character`() {
        val text = "Before${img}After"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_IMAGE) { null }!!
        // Spoken: "Before Image. After" - announcement chars at 7..12, padding spaces at 6 and 13.

        // A chunk wholly within the announcement ("Image.") still highlights the image character.
        assertEquals(6, spoken.toSourceOffset(7))
        assertEquals(7, spoken.toSourceEndOffset(13))
        // End at the first char after the announcement is the plain point conversion.
        assertEquals(7, spoken.toSourceEndOffset(14))
        // A chunk ending before the announcement does not yet include the image character.
        assertEquals(6, spoken.toSourceEndOffset(6))
        // Source positions outside any announcement are unchanged.
        assertEquals(5, spoken.toSourceEndOffset(5))
    }

    @Test
    fun `range end at spoken text end maps to source text end`() {
        val text = "Hello${img}world"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_ALT) { "A diagram" }!!
        assertEquals(text.length, spoken.toSourceEndOffset(spoken.text.length))
    }

    @Test
    fun `range end conversion clamps out-of-range offsets`() {
        val text = "Before${img}After"
        val spoken = TtsImageAnnouncement.build(text, TtsImageAnnouncement.MODE_IMAGE) { null }!!
        assertEquals(0, spoken.toSourceEndOffset(-100))
        assertEquals(text.length, spoken.toSourceEndOffset(10_000))
    }
}
