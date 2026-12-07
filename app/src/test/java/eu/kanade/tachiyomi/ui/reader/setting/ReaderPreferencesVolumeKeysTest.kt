package eu.kanade.tachiyomi.ui.reader.setting

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ReaderPreferencesVolumeKeysTest {

    @Test
    fun `amount maps to tenths of the viewport`() {
        assertEquals(0.3f, volumeKeysScrollFraction(3))
        assertEquals(1.0f, volumeKeysScrollFraction(10))
    }

    @Test
    fun `zero keeps the viewer default and large amounts are clamped`() {
        assertNull(volumeKeysScrollFraction(0))
        assertEquals(1.0f, volumeKeysScrollFraction(99))
    }
}
