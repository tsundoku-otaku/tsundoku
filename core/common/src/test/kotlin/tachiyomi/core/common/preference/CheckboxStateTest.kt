package tachiyomi.core.common.preference

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CheckboxStateTest {

    private val categories = listOf(5L)

    @Test
    fun `shared category across every entry is checked`() {
        val perEntryIds = listOf(setOf(5L, 1L), setOf(5L, 2L))

        val result = categories.toCommonCheckboxState({ it }, perEntryIds)

        assertTrue(result.single() is CheckboxState.State.Checked<Long>)
    }

    @Test
    fun `an uncategorized entry represented by its sentinel id keeps the result mixed`() {
        val perEntryIds = listOf(setOf(5L), setOf(0L))

        val result = categories.toCommonCheckboxState({ it }, perEntryIds)

        assertTrue(result.single() is CheckboxState.TriState.None<Long>)
    }
}
