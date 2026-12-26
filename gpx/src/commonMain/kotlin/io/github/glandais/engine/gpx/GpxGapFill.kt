package io.github.glandais.engine.gpx

import io.github.glandais.elevation.Distance
import io.github.glandais.elevation.LatLon
import kotlin.math.min
import kotlin.math.round

/**
 * Times and elevations of a list of points, with the values some points lack filled in from the
 * points that have them.
 *
 * [Path][io.github.glandais.engine.path.Path] has no "absent" for these two fields: every consumer
 * reads them as numbers. Written as `0`, one missing `<time>` among 2024 timestamps is 1970 (an
 * export dated decades off, a 1 Hz resample of 1.7 billion points) and one missing `<ele>` at
 * 1000 m is a 1000 m cliff. `0` is kept only when no point can say better.
 *
 * Gaps are filled in proportion to the distance along the points, or evenly when the points around
 * the gap coincide.
 */
internal object GpxGapFill {
    /** Below this, a timestamp counts from the start of a ride and not from 1970. */
    private const val RELATIVE_CLOCK_MS = 86_400_000.0

    /**
     * Slowest pace untimed ends are extrapolated at, in ms per metre (3.6 km/h). The mean pace of
     * the timed part is unbounded: a clock running on at a standstill, over a metre of GPS noise,
     * would otherwise put a missing first point years earlier.
     */
    private const val MAX_PACE_MS_PER_M = 1000.0

    /**
     * Epoch milliseconds per point. A point without a time gets one between its timed neighbours;
     * before the first and after the last of them, the mean pace of the timed part is continued.
     *
     * - Fewer than two timed points out of several make no clock: `0` everywhere.
     * - A file that counts from zero and whose point 0 has no time is one this library wrote (the
     *   writer omits `time == 0`): point 0 is at `0`.
     */
    fun times(points: List<GpxTrackPoint>): DoubleArray {
        val values = DoubleArray(points.size) { points[it].timeEpochMs?.toDouble() ?: Double.NaN }
        if (values.none { it.isNaN() }) return values
        val firstTimed = values.firstOrNull { !it.isNaN() }
        if (values[0].isNaN() && firstTimed != null && firstTimed in 0.0..RELATIVE_CLOCK_MS) values[0] = 0.0
        if (values.count { !it.isNaN() } < 2) return DoubleArray(points.size)

        val distanceM = cumulativeDistanceM(points)
        fillInside(values, distanceM)
        val first = values.indexOfFirst { !it.isNaN() }
        val last = values.indexOfLast { !it.isNaN() }
        val spanM = distanceM[last] - distanceM[first]
        val paceMsPerM =
            if (spanM > 0.0) ((values[last] - values[first]) / spanM).coerceIn(0.0, MAX_PACE_MS_PER_M) else 0.0
        for (i in 0 until first) values[i] = values[first] - paceMsPerM * (distanceM[first] - distanceM[i])
        for (i in last + 1 until values.size) values[i] = values[last] + paceMsPerM * (distanceM[i] - distanceM[last])
        // Whole milliseconds, like every parsed time.
        for (i in values.indices) values[i] = round(values[i])
        return values
    }

    /**
     * Metres per point. A point without an elevation gets one between its neighbours that have one;
     * before the first and after the last of them, theirs is held. `0` everywhere when none has.
     */
    fun elevations(points: List<GpxTrackPoint>): DoubleArray {
        val values = DoubleArray(points.size) { points[it].elevationM ?: Double.NaN }
        if (values.none { it.isNaN() }) return values
        val first = values.indexOfFirst { !it.isNaN() }
        if (first < 0) return DoubleArray(points.size)
        fillInside(values, cumulativeDistanceM(points))
        val last = values.indexOfLast { !it.isNaN() }
        for (i in 0 until first) values[i] = values[first]
        for (i in last + 1 until values.size) values[i] = values[last]
        return values
    }

    /** Fills each run of NaN that has a value on both sides. */
    private fun fillInside(
        values: DoubleArray,
        distanceM: DoubleArray,
    ) {
        var from = -1
        for (to in values.indices) {
            if (values[to].isNaN()) continue
            if (from >= 0) {
                val spanM = distanceM[to] - distanceM[from]
                for (i in from + 1 until to) {
                    val share =
                        if (spanM > 0.0) (distanceM[i] - distanceM[from]) / spanM else (i - from).toDouble() / (to - from)
                    values[i] = values[from] + (values[to] - values[from]) * min(share, 1.0)
                }
            }
            from = to
        }
    }

    private fun cumulativeDistanceM(points: List<GpxTrackPoint>): DoubleArray {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            out[i] = out[i - 1] +
                Distance.haversine(LatLon(a.latitudeDeg, a.longitudeDeg), LatLon(b.latitudeDeg, b.longitudeDeg))
        }
        return out
    }
}
