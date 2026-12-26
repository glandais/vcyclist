@file:JvmName("CourseClockJvm")

package io.github.glandais.fit

import io.github.glandais.engine.path.Path

/** Java-callable [withCourseClock]: `CourseClockJvm.withCourseClock(path)` at 25 km/h. */
@JvmOverloads
fun withCourseClock(
    path: Path,
    speedMs: Double = DEFAULT_COURSE_SPEED_MS,
): Path = path.withCourseClock(speedMs)

/** Java-callable [hasUsableClock]. */
fun hasUsableClock(path: Path): Boolean = path.hasUsableClock

/** Java-callable [isClockless]. */
fun isClockless(path: Path): Boolean = path.isClockless

/** Java-callable [withCourseClockIfMissing]: `CourseClockJvm.withCourseClockIfMissing(path)` at 25 km/h. */
@JvmOverloads
fun withCourseClockIfMissing(
    path: Path,
    speedMs: Double = DEFAULT_COURSE_SPEED_MS,
): Path = path.withCourseClockIfMissing(speedMs)
