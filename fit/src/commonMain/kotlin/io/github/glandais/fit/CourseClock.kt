package io.github.glandais.fit

import io.github.glandais.engine.path.Path
import kotlin.math.floor
import kotlin.math.max

/** Default speed of a course without a clock, 25 km/h, see [withCourseClock]. */
const val DEFAULT_COURSE_SPEED_MS: Double = 25.0 / 3.6

/**
 * Whether this path carries a clock a FIT writer can use: `TIME` never goes backwards and the last
 * point is later than the first. A route (every point at the same instant, or all at `0`) and a
 * recording whose clock resynchronised mid-ride both answer `false`.
 */
val Path.hasUsableClock: Boolean
    get() {
        if (size == 0) return false
        for (i in 1 until size) {
            // `!(a >= b)` rather than `a < b`: a NaN time is not usable either
            if (!(time(i) >= time(i - 1))) return false
        }
        return time(size - 1) > time(0)
    }

/**
 * The same path when it [hasUsableClock], otherwise the same geometry ridden at [speedMs]: each
 * point at the second its distance falls in, and at least one second after the previous one — a
 * FIT timestamp is a whole number of seconds, so two points closer than `speedMs` metres would
 * share theirs. `time(0)` is `0`.
 *
 * ## Why
 *
 * A course whose records all carry the same instant is valid FIT, and a Garmin Edge draws it as one
 * straight line from the start to the finish: it orders and deduplicates records by time.
 * [toFitCourse] therefore does not give a clock to a path that has none (it would be inventing a
 * ride); this is the explicit step for a caller who encodes a *route* and wants a course. It is
 * what every course planner does. The result is a ride nobody made, and nothing of a recording
 * comes back through it.
 *
 * It also repairs a path whose clock goes backwards, which [toFitCourse] refuses: rather than
 * reject the file, export it as a course.
 *
 * ## What is kept
 *
 * Geometry, elevation, `distance` and every non-time field are those of the receiver. `speed`,
 * `dt`, `elapsed` and `durationMs` follow the new clock. The filtered ascent and descent
 * ([Path.reportedElevationGain]), which [Path.computeDerivedData] would otherwise forget, are put
 * back; the raw sums are those of the same geometry and therefore unchanged. The receiver is never
 * modified.
 *
 * The result starts at `time(0) = 0`: [toFitCourse] rebases on the first point anyway. A caller
 * who wants a start date that FIT reads as a date picks it from [FitUnits.MIN_DATE_TIME_MS].
 *
 * @param speedMs the course speed in m/s, finite and `> 0`.
 * @throws IllegalArgumentException if [speedMs] is not finite and positive.
 */
fun Path.withCourseClock(speedMs: Double = DEFAULT_COURSE_SPEED_MS): Path {
    require(speedMs.isFinite() && speedMs > 0.0) { "speedMs must be finite and > 0, was $speedMs" }
    if (size == 0 || hasUsableClock) return this

    val out = copy()
    var millis = 0.0
    out.setTime(0, millis)
    for (i in 1 until size) {
        millis = max(millis + 1000.0, floor(distance(i) / speedMs) * 1000.0)
        out.setTime(i, millis)
    }
    val gain = elevationGainFiltered
    val loss = elevationLossFiltered
    out.computeDerivedData()
    if (!gain.isNaN() && !loss.isNaN()) out.reportElevation(gain, loss)
    return out
}
