package io.github.glandais.engine.io

import io.github.glandais.engine.gpx.GpxDecimal
import kotlin.math.abs
import kotlin.math.round

/**
 * Multiplatform-stable `Double` → decimal-string formatting.
 *
 * `Double.toString()` renders **differently** on JVM and Kotlin/JS : `1.0` prints
 * as `"1.0"` on the JVM but `"1"` on JS, and both switch to exponential notation at
 * different magnitude thresholds. A CSV (or JSON, see task g07) read by a spreadsheet or
 * a human must never contain `1.234E-5` and must render the exact same string on every target —
 * so this object rolls its own formatter instead of delegating to the platform.
 *
 * `internal` (not `private` to `CsvWriter`) : g07's `JsonWriter` reuses it verbatim for the same
 * reason (see docs/archive/tasks/g07-export-json.md).
 */
internal object CsvNumberFormat {
    /** Largest number of fractional digits [format] will ever try when [decimals] is `null`. */
    private const val MAX_AUTO_DECIMALS = 12

    private val pow10Long =
        LongArray(MAX_AUTO_DECIMALS + 1).also { arr ->
            var p = 1L
            for (i in arr.indices) {
                arr[i] = p
                p *= 10L
            }
        }

    /**
     * Format [value] as a plain (never exponential) decimal string using `.` as the decimal
     * separator, regardless of the current platform/locale.
     *
     * - `NaN` → `""` (empty string : vcyclist uses `NaN` as its "field absent" marker, and an
     *   empty CSV cell is what a spreadsheet expects for a missing value, not the literal `NaN`).
     * - [decimals] `null` → the shortest fixed-point representation that round-trips back to
     *   [value] (tried from 0 up to [MAX_AUTO_DECIMALS] fractional digits) ; this is our
     *   platform-independent analogue of "shortest round-tripping `toString`", picked instead of
     *   a fixed decimal count so integers stay `"1"` rather than `"1.000000000000"`.
     * - [decimals] non-null → exactly that many fractional digits, rounded half-away-from-zero.
     */
    fun format(
        value: Double,
        decimals: Int? = null,
    ): String {
        if (value.isNaN()) return ""
        if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
        return if (decimals != null) {
            require(decimals in 0..MAX_AUTO_DECIMALS) {
                "decimals must be in 0..$MAX_AUTO_DECIMALS, was $decimals"
            }
            formatFixed(value, decimals)
        } else {
            formatShortestRoundTrip(value)
        }
    }

    private fun formatShortestRoundTrip(value: Double): String {
        for (d in 0..MAX_AUTO_DECIMALS) {
            val candidate = formatFixed(value, d)
            if (candidate.toDouble() == value) return candidate
        }
        return formatFixed(value, MAX_AUTO_DECIMALS)
    }

    /** 2^53: below it, the scaled value [formatFixed] rounds is an exact integer. */
    private const val MAX_EXACT_SCALED = 9_007_199_254_740_992.0

    /**
     * Fixed-point formatting with exactly [decimals] fractional digits, never exponential.
     *
     * From 2^53 scaled units on, the product below is no longer exact, and past 2^63 it does not
     * even fit the `Long`: `9223372.036854775807` came out in place of any time beyond 2 h 34 at
     * 12 decimals. [formatFixedFromDigits] takes over there.
     */
    private fun formatFixed(
        value: Double,
        decimals: Int,
    ): String {
        val negative = value < 0.0
        val absValue = abs(value)
        val scaled = absValue * pow10Long[decimals].toDouble()
        if (scaled >= MAX_EXACT_SCALED) return formatFixedFromDigits(value, decimals)
        val scaledLong = round(scaled).toLong()
        val whole = pow10Long[decimals]
        val intPart = scaledLong / whole
        val sign = if (negative && scaledLong != 0L) "-" else ""
        return if (decimals == 0) {
            "$sign$intPart"
        } else {
            val fracPart = (scaledLong % whole).toString().padStart(decimals, '0')
            "$sign$intPart.$fracPart"
        }
    }

    /**
     * [formatFixed] on the decimal digits of [value] rather than on its scaled product. [value]
     * is large here (at least 2^53 / 10^[decimals]) and a `Double` has 17 significant digits at
     * most, so when the fraction is cut the kept digits fit a `Long`.
     */
    private fun formatFixedFromDigits(
        value: Double,
        decimals: Int,
    ): String {
        val text = GpxDecimal.format(abs(value))
        val dot = text.indexOf('.')
        val whole = if (dot == -1) text else text.substring(0, dot)
        val fraction = if (dot == -1) "" else text.substring(dot + 1)
        val digits =
            if (fraction.length <= decimals) {
                whole + fraction.padEnd(decimals, '0')
            } else {
                val kept = (whole + fraction.substring(0, decimals)).toLong()
                (if (fraction[decimals] >= '5') kept + 1 else kept).toString()
            }
        val sign = if (value < 0.0) "-" else ""
        val split = digits.length - decimals
        return if (decimals == 0) "$sign$digits" else "$sign${digits.substring(0, split)}.${digits.substring(split)}"
    }
}
