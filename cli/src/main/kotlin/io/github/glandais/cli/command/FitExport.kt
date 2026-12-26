package io.github.glandais.cli.command

import io.github.glandais.engine.path.Path
import io.github.glandais.fit.DEFAULT_COURSE_SPEED_MS
import io.github.glandais.fit.isClockless
import io.github.glandais.fit.toFitBytes
import io.github.glandais.fit.withCourseClockIfMissing
import java.io.File
import java.io.PrintWriter
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * Writes [paths] as one FIT course, a lap each (task g25), for `enhance` and `export`.
 *
 * A path without times gets a constant-speed clock: with every record at the same instant, a Garmin
 * Edge draws one straight line from start to finish. That invents a duration, so [err] says it,
 * under `--quiet` too.
 */
internal fun writeFit(
    file: File,
    paths: List<Path>,
    name: String,
    start: Instant,
    err: PrintWriter,
) {
    val clockless = paths.count { it.isClockless }
    val bytes = paths.map { it.withCourseClockIfMissing() }.toFitBytes(name, start)
    file.absoluteFile.parentFile?.mkdirs()
    file.writeBytes(bytes)
    if (clockless > 0) {
        err.println(
            "  warning: $clockless of ${paths.size} track(s) carry no time; ${file.path} rides them at " +
                "${(DEFAULT_COURSE_SPEED_MS * 3.6).roundToInt()} km/h.",
        )
    }
}
