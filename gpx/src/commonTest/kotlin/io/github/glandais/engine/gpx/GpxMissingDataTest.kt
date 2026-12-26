package io.github.glandais.engine.gpx

import io.github.glandais.engine.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A point without `<time>` or `<ele>` among points that have one: the gap is filled from its
 * neighbours. Read as `0`, a missing time was 1970 and a missing elevation was sea level.
 */
class GpxMissingDataTest {
    /** Points on a meridian, [latsDeg] apart so that distances are proportional to them. */
    private fun path(
        times: List<Long?>,
        elevations: List<Double?> = times.map { 100.0 },
        latsDeg: List<Double> = times.indices.map { it * 0.001 },
    ): Path =
        GpxSegment(
            points =
                times.indices.map { i ->
                    GpxTrackPoint(
                        latitudeDeg = 45.0 + latsDeg[i],
                        longitudeDeg = 6.0,
                        elevationM = elevations[i],
                        timeEpochMs = times[i],
                    )
                },
        ).toPath()

    private fun assertTimes(
        expected: List<Double>,
        path: Path,
    ) {
        for (i in expected.indices) assertEquals(expected[i], path.time(i), 1.0, "time($i)")
    }

    @Test
    fun `a missing time is interpolated by distance between its timed neighbours`() {
        // The untimed point lies at a quarter of the way.
        val p = path(listOf(T0, null, T0 + 40_000L), latsDeg = listOf(0.0, 0.001, 0.004))
        assertTimes(listOf(T0 + 0.0, T0 + 10_000.0, T0 + 40_000.0), p)
    }

    @Test
    fun `untimed ends are extrapolated at the mean pace of the timed part`() {
        val p = path(listOf(null, T0, T0 + 10_000L, T0 + 20_000L, null, null))
        assertTimes(listOf(-10_000.0, 0.0, 10_000.0, 20_000.0, 30_000.0, 40_000.0).map { T0 + it }, p)
        assertEquals(50_000.0, p.durationMs, 1.0)
    }

    @Test
    fun `a run of missing times stays monotonic`() {
        val p = path(listOf(T0, null, null, null, T0 + 8_000L, null))
        for (i in 1 until p.size) assertTrue(p.time(i) >= p.time(i - 1), "time goes backwards at $i")
        assertTimes(listOf(0.0, 2_000.0, 4_000.0, 6_000.0, 8_000.0, 10_000.0).map { T0 + it }, p)
    }

    @Test
    fun `coincident points share the gap evenly`() {
        val p = path(listOf(T0, null, T0 + 10_000L), latsDeg = listOf(0.0, 0.0, 0.0))
        assertTimes(listOf(T0 + 0.0, T0 + 5_000.0, T0 + 10_000.0), p)
    }

    @Test
    fun `no time at all stays zero everywhere`() {
        val p = path(listOf(null, null, null))
        for (i in 0 until p.size) assertEquals(0.0, p.time(i), "time($i)")
    }

    @Test
    fun `a single timed point is not a clock`() {
        val p = path(listOf(null, T0, null))
        for (i in 0 until p.size) assertEquals(0.0, p.time(i), "time($i)")
        // … but a one-point file keeps its instant: nothing is missing there.
        assertEquals(T0.toDouble(), path(listOf(T0)).time(0))
    }

    @Test
    fun `a relative clock written without its zero is read back from zero`() {
        // The writer drops `time == 0`, so an enhanced path written without a start time comes back
        // with point 0 untimed and the others counted from 1970.
        val p = path(listOf(null, 1_000L, 2_000L, 4_000L))
        assertTimes(listOf(0.0, 1_000.0, 2_000.0, 4_000.0), p)
    }

    @Test
    fun `an untimed first point exports at the start time and not decades later`() {
        val p = path(listOf(null, T0, T0 + 10_000L))
        val start = kotlin.time.Instant.fromEpochMilliseconds(T0)
        val times = p.toGpxTrack(startTime = start).points.map { it.timeEpochMs!! }
        assertEquals(T0, times.first())
        assertEquals(T0 + 20_000L, times.last(), "exported times: $times")
    }

    @Test
    fun `a missing elevation is interpolated and not sea level`() {
        val p =
            path(
                times = List(5) { null },
                elevations = listOf(null, 1000.0, null, 1040.0, null),
                latsDeg = listOf(0.0, 0.001, 0.002, 0.005, 0.006),
            )
        val expected = listOf(1000.0, 1000.0, 1010.0, 1040.0, 1040.0)
        for (i in expected.indices) assertEquals(expected[i], p.elevation(i), 1e-6, "elevation($i)")
        assertEquals(40.0, p.elevationGain, 1e-6)
        assertEquals(1000.0, p.minElevation, 1e-6)
    }

    @Test
    fun `no elevation at all stays zero`() {
        val p = path(times = List(3) { null }, elevations = List(3) { null })
        for (i in 0 until p.size) assertEquals(0.0, p.elevation(i), "elevation($i)")
    }

    private companion object {
        const val T0 = 1_714_550_400_000L
    }
}
