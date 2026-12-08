package eu.kanade.presentation.reader.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelScrollbarModeTest {

    @Test
    fun `slider off is none regardless of other flags`() {
        assertEquals(NovelScrollbarMode.NONE, NovelScrollbarMode.from(false, true, "left"))
    }

    @Test
    fun `vertical with position maps to side`() {
        assertEquals(NovelScrollbarMode.VERTICAL_LEFT, NovelScrollbarMode.from(true, true, "left"))
        assertEquals(NovelScrollbarMode.VERTICAL_RIGHT, NovelScrollbarMode.from(true, true, "right"))
    }

    @Test
    fun `non vertical or unknown position is horizontal`() {
        assertEquals(NovelScrollbarMode.HORIZONTAL, NovelScrollbarMode.from(true, false, "left"))
        assertEquals(NovelScrollbarMode.HORIZONTAL, NovelScrollbarMode.from(true, true, "other"))
    }

    @Test
    fun `isVertical only for vertical modes`() {
        assertTrue(NovelScrollbarMode.VERTICAL_LEFT.isVertical)
        assertTrue(NovelScrollbarMode.VERTICAL_RIGHT.isVertical)
        assertFalse(NovelScrollbarMode.HORIZONTAL.isVertical)
        assertFalse(NovelScrollbarMode.NONE.isVertical)
    }
}
