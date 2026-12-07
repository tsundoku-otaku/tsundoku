package tachiyomi.presentation.core.components

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StepperValueTest {

    @Test
    fun `decimals are the fewest that represent one step exactly`() {
        assertEquals(0, stepperDecimals(1))
        assertEquals(1, stepperDecimals(2))
        assertEquals(2, stepperDecimals(4))
        assertEquals(1, stepperDecimals(5))
        assertEquals(1, stepperDecimals(10))
        assertEquals(2, stepperDecimals(100))
        assertEquals(3, stepperDecimals(3))
    }

    @Test
    fun `scale 1 formats plain integers`() {
        assertEquals("7", formatStepperValue(7))
        assertEquals("-75", formatStepperValue(-75, 1))
        assertEquals("12px", formatStepperValue(12, 1, "px"))
    }

    @Test
    fun `scale 2 formats halves`() {
        assertEquals("3.5x", formatStepperValue(7, 2, "x"))
        assertEquals("3.0", formatStepperValue(6, 2))
        assertEquals("0.5", formatStepperValue(1, 2))
        assertEquals("-0.5", formatStepperValue(-1, 2))
    }

    @Test
    fun `scale 10 and 100 keep their fixed decimals`() {
        assertEquals("1.5", formatStepperValue(15, 10))
        assertEquals("1.0", formatStepperValue(10, 10))
        assertEquals("0.05", formatStepperValue(5, 100))
        assertEquals("-1.25", formatStepperValue(-125, 100))
    }

    @Test
    fun `parse scales and rounds`() {
        assertEquals(7, parseStepperValue("3.5", 2))
        assertEquals(15, parseStepperValue("1.5", 10))
        assertEquals(5, parseStepperValue("0.05", 100))
        assertEquals(-75, parseStepperValue("-75", 1))
        assertEquals(-3, parseStepperValue("-1.5", 2))
    }

    @Test
    fun `parse rejects garbage and clamps overflow`() {
        assertNull(parseStepperValue("", 1))
        assertNull(parseStepperValue("-", 1))
        assertNull(parseStepperValue(".", 10))
        assertEquals(Int.MAX_VALUE, parseStepperValue("99999999999", 10))
    }

    @Test
    fun `format then parse is identity`() {
        for (scale in listOf(1, 2, 3, 4, 10, 100)) {
            for (value in -250..250) {
                assertEquals(
                    value,
                    parseStepperValue(formatStepperValue(value, scale), scale),
                    "scale=$scale value=$value",
                )
            }
        }
    }

    @Test
    fun `input filter allows a leading minus only for negative ranges`() {
        assertEquals("-75", filterStepperInput("-75", allowDecimal = false, allowNegative = true))
        assertEquals("75", filterStepperInput("-75", allowDecimal = false, allowNegative = false))
        assertEquals("-75", filterStepperInput("-7-5", allowDecimal = false, allowNegative = true))
        assertEquals("75", filterStepperInput("7-5", allowDecimal = false, allowNegative = true))
    }

    @Test
    fun `input filter normalizes comma and keeps a single dot`() {
        assertEquals("1.5", filterStepperInput("1,5", allowDecimal = true, allowNegative = false))
        assertEquals("1.52", filterStepperInput("1.5.2", allowDecimal = true, allowNegative = false))
        assertEquals("15", filterStepperInput("1.5", allowDecimal = false, allowNegative = false))
        assertEquals("12", filterStepperInput("1a2", allowDecimal = true, allowNegative = true))
    }
}
