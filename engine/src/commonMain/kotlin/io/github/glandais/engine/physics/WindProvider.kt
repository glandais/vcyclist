package io.github.glandais.engine.physics

import io.github.glandais.engine.Course
import io.github.glandais.engine.path.Path

/**
 * Wind conditions at a point.
 *
 * @param speedMS wind speed in m/s
 * @param directionRad compass azimuth the wind blows **toward**, in radians (0 = North, π/2 = East,
 *   π = South, 3π/2 = West) — the opposite of the meteorological "from". Any finite angle
 * @throws IllegalArgumentException if the speed is negative, or either value is not finite
 */
data class Wind(
    val speedMS: Double,
    val directionRad: Double,
) {
    init {
        require(speedMS >= 0.0 && speedMS.isFinite()) { "wind speed must be >= 0 m/s, got $speedMS" }
        require(directionRad.isFinite()) { "wind direction must be a finite angle, got $directionRad" }
    }

    companion object {
        /** Zero-allocation sentinel for "no wind". Equal to `Wind(0.0, 0.0)`. */
        val NONE = Wind(0.0, 0.0)
    }
}

/** Returns wind conditions [Wind] at a given point on the course. */
fun interface WindProvider {
    fun wind(
        course: Course,
        path: Path,
        pointIndex: Int,
    ): Wind
}

/** No wind anywhere ; equivalent to perfectly calm conditions. */
object WindProviderNone : WindProvider {
    override fun wind(
        course: Course,
        path: Path,
        pointIndex: Int,
    ): Wind = Wind.NONE
}

/** Same [Wind] returned for every point. The wind instance is stored as-is (no defensive copy). */
class WindProviderConstant(
    private val wind: Wind,
) : WindProvider {
    override fun wind(
        course: Course,
        path: Path,
        pointIndex: Int,
    ): Wind = wind
}
