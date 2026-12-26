package io.github.glandais.engine

import io.github.glandais.engine.path.Path

/**
 * A cycling course : a [Path] simulated with a given [Cyclist] on a given [Bike].
 *
 * [CoursePhysics] adds the physics providers (rho, aero, wind, cyclist power).
 */
data class Course(
    val path: Path,
    val cyclist: Cyclist = Cyclist.DEFAULT,
    val bike: Bike = Bike.DEFAULT,
)
