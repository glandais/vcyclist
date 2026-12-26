package io.github.glandais.engine.path

/**
 * A 1 Hz resample would produce more points than allowed, see [PointPerSecond]. Thrown before
 * anything is allocated.
 *
 * @property points how many points the clock asks for
 * @property maxPoints the bound it exceeds
 */
class TooManyPointsException(
    val points: Double,
    val maxPoints: Int,
) : IllegalArgumentException(
        "resampling to 1 Hz would produce about $points points, one per second of the path's clock; the limit is $maxPoints. " +
            "Check the timestamps, or turn the 1 Hz resampling off",
    )
