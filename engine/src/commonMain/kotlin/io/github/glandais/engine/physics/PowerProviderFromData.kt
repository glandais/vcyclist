package io.github.glandais.engine.physics

import io.github.glandais.engine.CoursePhysics
import io.github.glandais.engine.path.Path

/**
 * Cyclist power provider that replays the recorded power, `path.pInputPower(i)`. Bypasses the
 * harmonics / optimal pipeline: a reading is returned verbatim, `0` and negative values included.
 *
 * ## Missing readings
 *
 * A reading is missing when its slot is not finite — `GpxToPath` writes `NaN` for a point without
 * `<power>`.
 *
 * - **A gap holds the last reading** before it, however long it lasts; a trace that starts with a gap
 *   takes its first reading instead. Holding rather than coasting at 0 W, because a sensor that
 *   dropped out says nothing about the rider, and 0 W on a climb stops the ride.
 * - **A trace without any reading is refused** with an [IllegalArgumentException]. There is nothing
 *   to replay, and picking a power on the caller's behalf would look like a recorded ride.
 *
 * `pInputPower` keeps its gaps: what was held is written to `pCyclistProvidedOptimalPower`, at gap
 * points only. That slot is also how the held value is carried from one point to the next, which
 * keeps this object stateless and a long gap linear — so inside a gap, points must be asked for in
 * increasing order, as `VirtualizeService` does.
 */
object PowerProviderFromData : CyclistPowerProvider {
    override fun powerAt(
        course: CoursePhysics,
        path: Path,
        pointIndex: Int,
    ): Double {
        val recorded = path.pInputPower(pointIndex)
        if (recorded.isFinite()) return recorded
        val held = heldPower(course.path, path, pointIndex)
        path.setPCyclistProvidedOptimalPower(pointIndex, held)
        return held
    }

    private fun heldPower(
        input: Path,
        path: Path,
        pointIndex: Int,
    ): Double {
        var i = pointIndex
        while (i > 0) {
            // The simulation skips the start of a zero-length segment, so nothing was held there.
            val skipped = input.distance(i) <= input.distance(i - 1)
            i--
            val recorded = input.pInputPower(i)
            if (recorded.isFinite()) return recorded
            if (!skipped) return path.pCyclistProvidedOptimalPower(i)
        }
        val first = input.indices.firstOrNull { input.pInputPower(it).isFinite() }
        requireNotNull(first) {
            "No recorded power to replay: the \"${PowerModel.FROM_DATA.id}\" power model needs a trace with <power> data"
        }
        return input.pInputPower(first)
    }
}
