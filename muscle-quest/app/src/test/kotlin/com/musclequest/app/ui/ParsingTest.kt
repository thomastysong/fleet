package com.musclequest.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ParsingTest {

    @Test
    fun `decimal accepts plain numbers with either separator`() {
        val accepted = mapOf(
            "0" to 0.0,
            "185" to 185.0,
            "182.5" to 182.5,
            "171.4" to 171.4,
            "171,4" to 171.4,
            "171.45" to 171.45,
            "171,45" to 171.45,
            "007.5" to 7.5,
            ".5" to 0.5,
            ",5" to 0.5,
            ".25" to 0.25,
            "  171.4 " to 171.4,
            "\t182,5\n" to 182.5,
            "١٨٢" to 182.0,
            "١٨٢.٥" to 182.5,
            "۱۷۱,۴" to 171.4,
            "１８５" to 185.0,
        )
        accepted.forEach { (input, expected) ->
            val actual = input.toDecimalOrNull()
            assertNotNull("\"$input\"", actual)
            assertEquals("\"$input\"", expected, actual!!, 0.0)
        }
    }

    @Test
    fun `decimal rejects anything that is not a plain decimal`() {
        val rejected = listOf(
            "", " ", ".", ",", "5.", "5,",
            "1,000", "1.000", "1,250", "1.2.3", "1,2,3", "1.2,3", "171.456",
            "-5", "+5", "1e3", "1E3", "0x10", "NaN", "Infinity", "-Infinity",
            "12f", "12d", "12 5", "1 000", "12lb", "abc", "١,٠٠٠", "١٢٣.٤٥٦",
            "9".repeat(400),
        )
        rejected.forEach { input ->
            assertNull("\"$input\"", input.toDecimalOrNull())
        }
    }

    @Test
    fun `whole number accepts digits only`() {
        assertEquals(0, "0".toWholeNumberOrNull())
        assertEquals(8, "8".toWholeNumberOrNull())
        assertEquals(32, " 32 ".toWholeNumberOrNull())
        assertEquals(5, "005".toWholeNumberOrNull())
        assertEquals(999_999_999, "999999999".toWholeNumberOrNull())
    }

    @Test
    fun `whole number accepts digits from other scripts`() {
        // Arabic-Indic, Persian and fullwidth digits, as some numeric keyboards type them.
        assertEquals(12, "١٢".toWholeNumberOrNull())
        assertEquals(12, "۱۲".toWholeNumberOrNull())
        assertEquals(12, "１２".toWholeNumberOrNull())
        assertEquals(120, " ١٢٠ ".toWholeNumberOrNull())
        assertEquals(15, "1٥".toWholeNumberOrNull())
    }

    @Test
    fun `whole number rejects signs, separators, overflow and blanks`() {
        val rejected = listOf(
            "", " ", "-5", "+5", "12.5", "12,5", "1,000", "1e3", "0x10", "12f",
            "١٢.٥", "-١٢", "١٢٣٤٥٦٧٨٩٠", "1234567890", "2147483648", "99999999999999999999",
        )
        rejected.forEach { input ->
            assertNull("\"$input\"", input.toWholeNumberOrNull())
        }
    }
}
