package io.github.glandais.engine.wasi

import io.github.glandais.elevation.MathConstants
import io.github.glandais.engine.path.Path
import io.github.glandais.fit.toFitBytes
import io.github.glandais.fit.withCourseClock
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Instant

/** The body of `vcPathToFit` / `vcPathsToFit`, extracted for the purpose (the w03 idiom). */
class FitWasiTest {
    private val route =
        Path(3).also { p ->
            for (i in 0 until 3) {
                p.setLatitude(i, (45.0 + i * 0.01) * MathConstants.DEG_TO_RAD)
                p.setLongitude(i, 6.0 * MathConstants.DEG_TO_RAD)
            }
            p.computeDerivedData()
        }

    private fun options(json: String) = parseJsonObject(json).toFitOptions()

    @Test
    fun `a route without a clock is encoded with a course clock`() {
        val start = Instant.fromEpochMilliseconds(1_785_225_600_000L)
        assertContentEquals(
            route.withCourseClock().toFitBytes("r", start),
            encodeFit(listOf(route), options("""{"name":"r","startTimeEpochMs":1785225600000}""")),
        )
    }

    @Test
    fun `the gap between paths reaches the encoder`() {
        val two = listOf(route, route)
        val spaced = encodeFit(two, options("""{"startTimeEpochMs":1785225600000,"interPathGapMs":60000}"""))
        val contiguous = encodeFit(two, options("""{"startTimeEpochMs":1785225600000}"""))
        assertEquals(contiguous.size, spaced.size)
        assertEquals(false, contiguous.contentEquals(spaced))
    }
}
