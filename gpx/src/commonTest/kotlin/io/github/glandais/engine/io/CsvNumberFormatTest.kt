package io.github.glandais.engine.io

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CsvNumberFormatTest {
    @Test
    fun nan_formats_as_empty_string() {
        assertEquals("", CsvNumberFormat.format(Double.NaN))
    }

    @Test
    fun integral_value_has_no_trailing_dot_zero() {
        assertEquals("1", CsvNumberFormat.format(1.0))
        assertEquals("0", CsvNumberFormat.format(0.0))
        assertEquals("-2", CsvNumberFormat.format(-2.0))
    }

    @Test
    fun fixed_decimals_pads_and_rounds() {
        assertEquals("1.50", CsvNumberFormat.format(1.5, decimals = 2))
        assertEquals("1.00", CsvNumberFormat.format(1.0, decimals = 2))
        assertEquals("0.10", CsvNumberFormat.format(0.1, decimals = 2))
    }

    @Test
    fun shortest_round_trip_recovers_common_fractions() {
        assertEquals(0.1, CsvNumberFormat.format(0.1).toDouble())
        assertEquals(3.14159, CsvNumberFormat.format(3.14159).toDouble())
    }

    @Test
    fun never_uses_exponential_notation() {
        val tiny = CsvNumberFormat.format(1e-9)
        val huge = CsvNumberFormat.format(1e12)
        assertFalse(tiny.contains("e", ignoreCase = true))
        assertFalse(huge.contains("e", ignoreCase = true))
        assertEquals(1e-9, tiny.toDouble())
        assertEquals(1e12, huge.toDouble())
    }

    @Test
    fun negative_zero_does_not_render_a_minus_sign() {
        assertEquals("0", CsvNumberFormat.format(-0.0))
    }

    /**
     * Past 2^53 scaled units the product is no longer exact. The writer used to climb to 12
     * decimals there, and saturate a Long: `9223372.036854775807` in place of a valid time.
     */
    @Test
    fun large_fractional_values_keep_their_value() {
        for (v in listOf(1.4463593515920639E7, 3.0684876844739914E7, 1.8859932678395073E12, -1.4463593515920639E7)) {
            assertEquals(v, CsvNumberFormat.format(v).toDouble(), 1e-3)
        }
        val random = Random(7)
        repeat(20_000) {
            val v = 9.0e6 + random.nextDouble() * 1.3e8
            assertEquals(v, CsvNumberFormat.format(v).toDouble(), 1e-7)
        }
    }

    @Test
    fun fixed_decimals_do_not_saturate() {
        assertEquals("1714550400000.0000000", CsvNumberFormat.format(1_714_550_400_000.0, decimals = 7))
        assertEquals("12345678.900000000000", CsvNumberFormat.format(12_345_678.9, decimals = 12))
        assertEquals("-12345678.900000000000", CsvNumberFormat.format(-12_345_678.9, decimals = 12))
        assertEquals("10000000000000000000", CsvNumberFormat.format(1e19))
        // One digit too many for the requested decimals: rounded, carry included.
        assertEquals("99999999.99999999", CsvNumberFormat.format(99_999_999.99999999, decimals = 8))
        assertEquals("10000000000.000000", CsvNumberFormat.format(9_999_999_999.999999, decimals = 5) + "0")
    }
}
