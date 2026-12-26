package io.github.glandais.engine.physics

import io.github.glandais.engine.Course
import io.github.glandais.engine.CoursePhysics
import io.github.glandais.engine.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PowerProviderFromDataTest {
    private fun buildCp(): Pair<CoursePhysics, Path> {
        val path = Path(1)
        val course = Course(path)
        val cp = CoursePhysics(course = course, cyclistPowerProvider = PowerProviderFromData)
        return cp to path
    }

    @Test
    fun reads_pInputPower_verbatim() {
        val (cp, path) = buildCp()
        path.setPInputPower(0, 150.0)
        val p = PowerProviderFromData.powerAt(cp, path, 0)
        assertEquals(150.0, p, 0.0)
    }

    @Test
    fun zero_input_returns_zero() {
        val (cp, path) = buildCp()
        path.setPInputPower(0, 0.0)
        val p = PowerProviderFromData.powerAt(cp, path, 0)
        assertEquals(0.0, p, 0.0)
    }

    @Test
    fun a_trace_without_any_power_is_refused() {
        // `GpxToPath` writes NaN when the GPX carried no <power>.
        val (cp, path) = buildCp()
        path.setPInputPower(0, Double.NaN)
        assertFailsWith<IllegalArgumentException> { PowerProviderFromData.powerAt(cp, path, 0) }
    }

    /** 2 km at 6 %, 10 m per point, ridden at the recorded [power]. */
    private fun ride(power: (Int) -> Double): Path {
        val path = Path(201)
        for (i in 0 until path.size) {
            path.setLatitude(i, i * 10.0 / 6_371_000.0)
            path.setElevation(i, i * 0.6)
            path.setPInputPower(i, power(i))
        }
        path.computeDerivedData()
        for (i in 0 until path.size) path.setSpeedMax(i, 100.0 / 3.6)
        return VirtualizeService.virtualizeTrack(
            CoursePhysics(course = Course(path), cyclistPowerProvider = PowerProviderFromData),
        )
    }

    @Test
    fun a_gap_holds_the_last_reading_and_a_leading_gap_takes_the_first() {
        val complete = ride { 250.0 }
        val gaps = ride { i -> if (i < 5 || i in 60..140 || i > 190) Double.NaN else 250.0 }
        assertEquals(complete.durationMs, gaps.durationMs, 1e-6)
        for (i in 0 until gaps.size - 1) assertEquals(250.0, gaps.pCyclistProvidedMuscular(i), 0.0, "point $i")
        // Nothing is invented in the recorded channel: a gap is still a gap in the output.
        assertTrue(gaps.pInputPower(100).isNaN())
    }

    @Test
    fun a_gap_is_held_at_the_reading_that_precedes_it() {
        val out =
            ride { i ->
                when {
                    i < 60 -> 200.0
                    i <= 140 -> Double.NaN
                    else -> 300.0
                }
            }
        assertEquals(200.0, out.pCyclistProvidedMuscular(140), 0.0)
        assertEquals(300.0, out.pCyclistProvidedMuscular(141), 0.0)
    }

    @Test
    fun a_repeated_fix_inside_a_gap_does_not_break_the_hold() {
        // A zero-length segment is skipped by the simulation, so the provider never sees its start.
        val path = Path(6)
        for ((i, m) in listOf(0.0, 10.0, 20.0, 20.0, 30.0, 40.0).withIndex()) {
            path.setLatitude(i, m / 6_371_000.0)
            path.setPInputPower(i, if (i == 0) 220.0 else Double.NaN)
        }
        path.computeDerivedData()
        for (i in 0 until path.size) path.setSpeedMax(i, 100.0 / 3.6)
        val out =
            VirtualizeService.virtualizeTrack(
                CoursePhysics(course = Course(path), cyclistPowerProvider = PowerProviderFromData),
            )
        assertEquals(220.0, out.pCyclistProvidedMuscular(4), 0.0)
    }

    @Test
    fun a_gap_does_not_contaminate_terrain_pacing() {
        fun paced(power: (Int) -> Double): Path {
            val path = ride(power)
            return VirtualizeService.virtualizeTrack(
                CoursePhysics(
                    course = Course(path),
                    cyclistPowerProvider = PowerProviderTerrainPacing(PowerProviderFromData),
                ),
            )
        }
        val gap = paced { i -> if (i == 50) Double.NaN else 250.0 }
        assertEquals(paced { 250.0 }.durationMs, gap.durationMs, 1e-6)
    }

    @Test
    fun does_not_write_optimal_or_harmonics_slots() {
        val (cp, path) = buildCp()
        path.setPInputPower(0, 175.0)
        PowerProviderFromData.powerAt(cp, path, 0)
        // The object bypasses the pipeline → optimal/harmonics slots untouched (init = 0.0).
        assertEquals(0.0, path.pCyclistProvidedOptimalPower(0), 0.0)
        assertEquals(0.0, path.pCyclistProvidedOptimalPowerWithHarmonics(0), 0.0)
    }

    @Test
    fun preserves_negative_values_unchanged() {
        // Negative power is rare but should pass through unchanged (no clamping).
        val (cp, path) = buildCp()
        path.setPInputPower(0, -42.0)
        val p = PowerProviderFromData.powerAt(cp, path, 0)
        assertEquals(-42.0, p, 0.0)
    }
}
