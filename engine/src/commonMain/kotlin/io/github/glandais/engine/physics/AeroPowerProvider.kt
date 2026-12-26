package io.github.glandais.engine.physics

import io.github.glandais.engine.CoursePhysics
import io.github.glandais.engine.path.Path
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Aerodynamic drag power. Two regimes :
 *
 * - **No wind** (`wind.speedMS == 0.0`) : `P = -aeroCoef × v³`.
 * - **With wind** : Isvan's lightweight-vehicle power model — accounts for cyclist bearing,
 *   wind direction, the combined velocity vector, and a turbulence factor `μ = 1.2`.
 *
 * Reference : Isvan, O. (2011) "Power Optimization for the Propulsion of Lightweight Vehicles."
 * https://www.sheldonbrown.com/isvan/Power%20Management%20for%20Lightweight%20Vehicles.pdf
 *
 * Side-effects on [Path] at `pointIndex` :
 * - Always : `aeroCoef`, `pAero`.
 * - With wind : also `windSpeed`, `windDirection`, `windBearing`, `windAlpha`.
 *
 * Convention : [Wind.directionRad] is the compass azimuth the wind blows **toward** (0 = North,
 * π/2 = East, clockwise). `Path.computeBearing` returns `atan2(-dy, dx)`, which is that same compass
 * azimuth minus `π/2` : east `0`, south `π/2`, north `-π/2`, clockwise too. `windBearing` is where
 * the wind comes *from* in the bearing frame, `directionRad + π − π/2`, so `windAlpha` is `0` in a
 * pure headwind.
 *
 * Both angles must turn the same way. Until 6.16.0 the conversion was `π/2 − directionRad`, which
 * turns the other way : right for a rider heading north or south, a mirrored compass on any other
 * heading (audit AB01). `PathWindAzimuthTest` simulates eight headings because of it.
 */
object AeroPowerProvider : PowerProvider {
    private const val MU = 1.2

    override fun powerAt(
        course: CoursePhysics,
        path: Path,
        pointIndex: Int,
    ): Double {
        val aeroCoef = course.aeroProvider.aeroCoef(course, path, pointIndex)
        path.setAeroCoef(pointIndex, aeroCoef)

        val wind = course.windProvider.wind(course.course, path, pointIndex)
        val pAir =
            if (wind.speedMS == 0.0) {
                val v = path.speed(pointIndex)
                -aeroCoef * v * v * v
            } else {
                computeWithWind(path, pointIndex, aeroCoef, wind)
            }
        path.setPAero(pointIndex, pAir)
        return pAir
    }

    private fun computeWithWind(
        path: Path,
        i: Int,
        aeroCoef: Double,
        wind: Wind,
    ): Double {
        val speed = path.speed(i)
        val bearing = path.bearing(i)

        // Store wind data for debugging/analysis.
        path.setWindSpeed(i, wind.speedMS)
        path.setWindDirection(i, wind.directionRad)

        // Azimuth the wind blows toward (N=0, E=π/2) → where it comes from, as a bearing (E=0, S=π/2).
        val windDirectionAsBearing = wind.directionRad + PI / 2.0
        path.setWindBearing(i, windDirectionAsBearing)

        // Angle between wind and cyclist direction.
        val alpha = windDirectionAsBearing - bearing
        path.setWindAlpha(i, alpha)

        val v = wind.speedMS

        // Isvan's power model for aerodynamic drag with wind.
        // Component of combined velocity in direction of travel.
        val l1 = speed + v * cos(alpha)
        // Square of velocity component.
        val l2 = l1 * l1
        // Magnitude squared of the combined velocity vector.
        val l3 = speed * speed + v * v + 2.0 * speed * v * cos(alpha)
        // A tailwind at exactly the rider's speed: no relative air, no drag — and the ratio below is 0/0.
        if (l3 <= 0.0) return 0.0
        // Ratio of directional component to total magnitude squared.
        val l4 = l2 / l3
        // Lambda factor: weighted combination of ideal flow and turbulent flow.
        val lambda = l4 + MU * (1.0 - l4)

        return -aeroCoef * lambda * sqrt(l3) * l1 * speed
    }
}
