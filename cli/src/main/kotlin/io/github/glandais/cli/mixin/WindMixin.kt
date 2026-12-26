package io.github.glandais.cli.mixin

import io.github.glandais.engine.physics.Wind
import io.github.glandais.engine.physics.WindProvider
import io.github.glandais.engine.physics.WindProviderConstant
import io.github.glandais.engine.physics.WindProviderNone
import picocli.CommandLine
import kotlin.math.PI

/**
 * Constant wind, off by default.
 *
 * [directionDeg] follows the meteorological convention a weather report uses: 0 = wind coming
 * **from** the north, increasing clockwise. The engine wants the azimuth the wind blows **toward**,
 * in radians, so both conversions happen here, at the boundary.
 */
class WindMixin {
    @field:CommandLine.Option(
        names = ["--wind-speed"],
        description = ["Wind speed in m/s. Omit for no wind."],
    )
    var speedMS: Double? = null

    @field:CommandLine.Option(
        names = ["--wind-direction"],
        description = ["Wind direction in degrees, 0 = from the north, clockwise (default: \${DEFAULT-VALUE})"],
    )
    var directionDeg: Double = 0.0

    /**
     * [WindProviderNone] unless a speed was given — absent wind must mean *no* wind, not a zero
     * vector that still costs an aerodynamic computation.
     */
    fun toWindProvider(): WindProvider {
        val speed = speedMS ?: return WindProviderNone
        val towardDeg = (directionDeg + 180.0).mod(360.0)
        return WindProviderConstant(Wind(speedMS = speed, directionRad = towardDeg * PI / 180.0))
    }
}
