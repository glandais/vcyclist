package io.github.glandais.fit

import io.github.glandais.elevation.MathConstants
import io.github.glandais.engine.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class CourseClockTest {
    /** Points 0.001° of latitude apart, about 111 m: five seconds at 25 km/h. */
    private fun path(
        n: Int = 5,
        time: (Int) -> Double = { 0.0 },
        dLat: Double = 0.001,
    ): Path {
        val p = Path(n)
        for (i in 0 until n) {
            p.setLatitude(i, (45.0 + i * dLat) * MathConstants.DEG_TO_RAD)
            p.setLongitude(i, 6.0 * MathConstants.DEG_TO_RAD)
            p.setElevation(i, 100.0 + i * 3)
            p.setTime(i, time(i))
        }
        p.computeDerivedData()
        return p
    }

    @Test
    fun `case 01 - a clockless route gets a strictly increasing clock from its distances`() {
        val p = path()
        val clocked = p.withCourseClock()

        assertEquals(0.0, clocked.time(0))
        for (i in 1 until clocked.size) {
            assertTrue(clocked.time(i) > clocked.time(i - 1), "time($i)")
            assertEquals(0.0, clocked.time(i) % 1000.0, "whole seconds at $i")
        }
        // 111.2 m per step at 6.94 m/s -> floor(16.0) s, so the clock follows the distance
        val expectedS = kotlin.math.floor(p.distance(4) / DEFAULT_COURSE_SPEED_MS)
        assertEquals(expectedS * 1000.0, clocked.time(4))
        assertTrue(clocked.hasUsableClock)
    }

    @Test
    fun `case 02 - two points closer than a second of riding still get distinct seconds`() {
        val clocked = path(dLat = 0.00001).withCourseClock() // about 1.1 m apart

        for (i in 1 until clocked.size) {
            assertEquals(i * 1000.0, clocked.time(i))
        }
    }

    @Test
    fun `case 03 - a path with a usable clock is returned as is`() {
        val p = path(time = { it * 10_000.0 })

        assertSame(p, p.withCourseClock())
    }

    @Test
    fun `case 04 - a clock that goes backwards is replaced`() {
        val p = path(time = { if (it == 3) 5_000.0 else it * 10_000.0 })

        assertFalse(p.hasUsableClock)
        val clocked = p.withCourseClock()
        assertTrue(clocked.hasUsableClock)
        assertNotSame(p, clocked)
        // and the writer, which refuses the original, accepts it
        assertFailsWith<IllegalArgumentException> { p.toFitCourse("c", Instant.parse("2026-01-01T00:00:00Z")) }
        clocked.toFitCourse("c", Instant.parse("2026-01-01T00:00:00Z"))
    }

    @Test
    fun `case 05 - the receiver is not modified and geometry is kept`() {
        val p = path()
        val before = (0 until p.size).map { p.time(it) }
        val clocked = p.withCourseClock()

        assertEquals(before, (0 until p.size).map { p.time(it) })
        for (i in 0 until p.size) {
            assertEquals(p.latitude(i), clocked.latitude(i))
            assertEquals(p.elevation(i), clocked.elevation(i))
            assertEquals(p.distance(i), clocked.distance(i), 1e-9)
        }
        assertEquals(p.elevationGain, clocked.elevationGain, 1e-9)
        assertEquals(clocked.time(clocked.size - 1), clocked.durationMs)
    }

    @Test
    fun `case 06 - the filtered climb survives the new clock`() {
        val p = path()
        p.reportElevation(42.0, -7.0)

        val clocked = p.withCourseClock()

        assertEquals(42.0, clocked.reportedElevationGain)
        assertEquals(-7.0, clocked.reportedElevationLoss)
    }

    @Test
    fun `case 07 - no filtered climb stays absent rather than becoming zero`() {
        val clocked = path().withCourseClock()

        assertTrue(clocked.elevationGainFiltered.isNaN())
        assertEquals(clocked.elevationGain, clocked.reportedElevationGain)
    }

    @Test
    fun `case 08 - a custom speed scales the clock`() {
        val p = path()
        val slow = p.withCourseClock(speedMs = 2.0)

        assertEquals(kotlin.math.floor(p.distance(4) / 2.0) * 1000.0, slow.time(4))
    }

    @Test
    fun `case 09 - the speed must be finite and positive`() {
        for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> { path().withCourseClock(bad) }
        }
    }

    @Test
    fun `case 10 - a single point has no clock to give and is left usable by the writer`() {
        val clocked = path(n = 1).withCourseClock()

        assertEquals(0.0, clocked.time(0))
        assertFalse(clocked.hasUsableClock)
    }

    @Test
    fun `case 11 - FIT records of a clocked route carry distinct timestamps`() {
        val start = Instant.fromEpochMilliseconds(FitUnits.MIN_DATE_TIME_MS)
        val stamps =
            path()
                .withCourseClock()
                .toFitCourse("c", start)
                .records
                .map { it.timestamp }

        assertEquals(stamps.size, stamps.toSet().size)
        assertEquals(start, stamps.first())
    }

    @Test
    fun `case 12 - MIN_DATE_TIME_MS is 1998-07-03T21-24-16Z`() {
        assertEquals(Instant.parse("1998-07-03T21:24:16Z"), Instant.fromEpochMilliseconds(FitUnits.MIN_DATE_TIME_MS))
        assertEquals(0x10000000L, FitUnits.toFitTimestamp(Instant.fromEpochMilliseconds(FitUnits.MIN_DATE_TIME_MS)))
    }

    @Test
    fun `only a path without a clock is given one`() {
        val route = path()
        assertTrue(route.isClockless)
        assertTrue(route.withCourseClockIfMissing().hasUsableClock)
        assertTrue(path(time = { 1.7e12 }).isClockless, "every point at the same date")

        val recorded = path(time = { it * 1000.0 })
        assertSame(recorded, recorded.withCourseClockIfMissing())
        // A clock that goes backwards is somebody's recording: left for toFitCourse to refuse.
        val backwards = path(time = { if (it == 3) 0.0 else it * 1000.0 })
        assertFalse(backwards.isClockless)
        assertSame(backwards, backwards.withCourseClockIfMissing())
        val single = path(n = 1)
        assertSame(single, single.withCourseClockIfMissing())
    }
}
