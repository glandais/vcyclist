package io.github.glandais.fit

import com.garmin.fit.CourseMesg
import com.garmin.fit.CoursePointMesg
import com.garmin.fit.EventMesg
import com.garmin.fit.FileIdMesg
import com.garmin.fit.LapMesg
import com.garmin.fit.RecordMesg
import com.garmin.fit.encodeFit
import com.garmin.fit.types.CoursePoint
import com.garmin.fit.types.Event
import com.garmin.fit.types.EventType
import com.garmin.fit.types.File
import com.garmin.fit.types.Manufacturer
import com.garmin.fit.types.Sport
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * FIT encoder: a [FitCourse] goes in, a complete FIT file comes out, header and CRC included.
 *
 * ## Why this is `commonMain` and not `expect`/`actual` (task w12)
 *
 * Until w12 this was an `expect object` with three `actual`s: `com.garmin:fit` on the JVM,
 * `@garmin/fitsdk` on JS, and a stub that threw on wasmWasi — because neither official SDK runs
 * under WASI. The coarse `expect` existed only because the Java and JavaScript SDKs share no
 * abstraction (typed message classes on one side, plain objects keyed by profile field name on
 * the other), so nothing thinner than *"course in, bytes out"* could be factored out.
 *
 * `io.github.glandais:fit-kotlin-sdk` is generated from the same FIT profile revision
 * (21.205.0) and is stdlib-only `commonMain` Kotlin, so it compiles on every target this
 * project has. That collapses the three implementations into this one, deletes the two vendor
 * SDK dependencies — one Maven artefact and, more visibly, the `@garmin/fitsdk` npm package
 * that every install of `@glandais/vcyclist-engine` used to pull in — and makes `pathToFit`
 * work under WASI.
 *
 * ## Message order
 *
 * Not free in a Course file, and unchanged since g08: [FileIdMesg], then [CourseMesg], then one
 * [LapMesg] per segment, then per segment a `TIMER`/`START` event, its [RecordMesg] stream and
 * a `TIMER`/`STOP` — `STOP_ALL` on the last one, which is what tells a reader the file is over.
 * The [CoursePointMesg]s of [FitCourse.coursePoints], if any, sit **after the records of the last
 * segment and before its `STOP_ALL`** (the order of Garmin's Course-file cookbook), `message_index`
 * 0..n-1 in list order. An empty list adds no write call, so the bytes are those of a course
 * without course points.
 *
 * ## Local message numbers
 *
 * No longer assigned by hand. The SDK's encoder reuses the local number already bound to an
 * identical layout and takes the next free slot otherwise, so writing in the order above still
 * lands on `file_id`=0, `course`=1, `lap`=2, `event`=3, `record`=4 — the allocation the
 * previous implementations spelled out — and a run of records still costs one definition.
 * `course_point` takes slot 5. Its `name` field is sized to the name's UTF-8 byte count plus the
 * NUL, so **each distinct name length in bytes is a distinct layout and costs one more
 * definition** (slots 6 to 15). Past 11 distinct layouts the SDK evicts slots round-robin from 0,
 * so `STOP_ALL`'s `event` layout may be defined again: still valid, deterministic FIT, since
 * redefinition is part of the protocol. Padding names to a fixed width was rejected: it costs
 * bytes on every point and depends on how each decoder trims strings, for a cosmetic gain.
 *
 * ## Units
 *
 * The SDK's typed properties take **real-world units** and apply the profile's scale and offset
 * themselves (`altitude` in m, `distance` in m, `speed` in m/s, `power` in W), and timestamps
 * are `kotlin.time.Instant`, converted to the FIT epoch internally. Position is the exception —
 * the profile documents `position_lat` / `position_long` as semicircles, with no scale — so
 * [FitUnits.degreesToSemicircles] does that conversion.
 */
object FitEncoder {
    /**
     * Encode [course] and return the complete FIT file, header and CRC included.
     *
     * @throws IllegalArgumentException if FIT cannot date an instant of [course], see
     *   [FitUnits.isDateTime]. The uint32 used to wrap: a start in 1970 read back as 2106.
     */
    fun encode(course: FitCourse): ByteArray {
        requireDatable(course)
        return encodeFit {
            write(fileIdMesg(course))
            write(courseMesg(course))
            // All laps first, then the record runs — the order a Course file expects.
            for (segment in course.segments) {
                write(lapMesg(segment.lap))
            }

            for ((index, segment) in course.segments.withIndex()) {
                val isLast = index == course.segments.lastIndex
                write(timerEvent(segment.records.first().timestamp, EventType.START))
                for (record in segment.records) {
                    write(recordMesg(record))
                }
                // Course points after the last record run, before STOP_ALL (Garmin Course-file
                // cookbook order).
                if (isLast) {
                    for ((i, point) in course.coursePoints.withIndex()) {
                        write(coursePointMesg(i, point))
                    }
                }
                // STOP_ALL closes the file; a plain STOP closes one run with more to come.
                write(timerEvent(segment.records.last().timestamp, if (isLast) EventType.STOP_ALL else EventType.STOP))
            }
        }
    }

    private fun requireDatable(course: FitCourse) {
        fun check(
            what: String,
            instant: Instant,
        ) = require(FitUnits.isDateTime(instant)) {
            "FIT cannot date the $what, $instant: it holds ${FitUnits.DATE_TIME_RANGE}"
        }
        check("start of the course", course.startTime)
        for (segment in course.segments) {
            check("start of a lap", segment.lap.startTime)
            check("end of a lap", segment.lap.startTime + segment.lap.totalElapsedTimeS.secondsAsDuration())
            for (record in segment.records) check("record", record.timestamp)
        }
        for (point in course.coursePoints) check("course point", point.timestamp)
    }

    private fun fileIdMesg(course: FitCourse): FileIdMesg =
        FileIdMesg().apply {
            type = File.COURSE
            manufacturer = Manufacturer.DYNASTREAM
            product = PRODUCT_ID
            serialNumber = SERIAL_NUMBER
            // Deterministic per course rather than clock-stamped : two encodes of the same
            // course produce identical bytes, which is what makes round-trip tests meaningful.
            number = (course.name.hashCode() and 0xFFFF).toUShort()
            timeCreated = course.startTime
        }

    private fun courseMesg(course: FitCourse): CourseMesg =
        CourseMesg().apply {
            name = course.name.toWireName()
            sport = course.sport.toSdkSport()
        }

    private fun lapMesg(lap: FitLap): LapMesg =
        LapMesg().apply {
            startTime = lap.startTime
            // `timestamp` on a lap is its END, not its start — a classic FIT trap.
            timestamp = lap.startTime + lap.totalElapsedTimeS.secondsAsDuration()
            totalElapsedTime = lap.totalElapsedTimeS
            totalTimerTime = lap.totalTimerTimeS
            totalDistance = lap.totalDistanceM
            lap.totalAscentM.takeIf { it in UINT16_RANGE }?.let { totalAscent = it.toUShort() }
            lap.totalDescentM.takeIf { it in UINT16_RANGE }?.let { totalDescent = it.toUShort() }
            if (lap.totalTimerTimeS > 0.0) {
                avgSpeed = lap.totalDistanceM / lap.totalTimerTimeS
            }
            lap.maxSpeedMs?.let { maxSpeed = it }
            lap.minAltitudeM?.let { minAltitude = it }
            lap.maxAltitudeM?.let { maxAltitude = it }
            lap.startLatitudeDeg?.let { startPositionLat = FitUnits.degreesToSemicircles(it) }
            lap.startLongitudeDeg?.let { startPositionLong = FitUnits.degreesToSemicircles(it) }
            lap.endLatitudeDeg?.let { endPositionLat = FitUnits.degreesToSemicircles(it) }
            lap.endLongitudeDeg?.let { endPositionLong = FitUnits.degreesToSemicircles(it) }
        }

    private fun recordMesg(record: FitRecord): RecordMesg =
        RecordMesg().apply {
            timestamp = record.timestamp
            positionLat = FitUnits.degreesToSemicircles(record.latitudeDeg)
            positionLong = FitUnits.degreesToSemicircles(record.longitudeDeg)
            distance = record.distanceM
            record.altitudeM?.let { altitude = it }
            record.speedMs?.let { speed = it }
            // Out of range is absent, not wrapped: 300 bpm used to read back as 44. The top value of
            // each type is FIT's *invalid* sentinel, hence the bounds.
            record.powerW?.takeIf { it in UINT16_RANGE }?.let { power = it.toUShort() }
            record.heartRate?.takeIf { it in UINT8_RANGE }?.let { heartRate = it.toUByte() }
            record.cadence?.takeIf { it in UINT8_RANGE }?.let { cadence = it.toUByte() }
            record.temperatureC
                ?.takeUnless { it.isNaN() }
                ?.roundToInt()
                ?.takeIf { it in SINT8_RANGE }
                ?.let { temperature = it.toByte() }
        }

    private fun coursePointMesg(
        index: Int,
        point: FitCoursePoint,
    ): CoursePointMesg =
        CoursePointMesg().apply {
            // Setter order IS the definition's field order (Mesg.fieldMap is insertion-ordered):
            // keep it fixed.
            messageIndex = index.toUShort()
            timestamp = point.timestamp
            positionLat = FitUnits.degreesToSemicircles(point.latitudeDeg)
            positionLong = FitUnits.degreesToSemicircles(point.longitudeDeg)
            distance = point.distanceM
            type = CoursePoint.fromValue(point.type.value.toUByte())
            point.name?.takeIf { it.isNotEmpty() }?.let { name = it }
        }

    private fun timerEvent(
        at: Instant,
        type: EventType,
    ): EventMesg =
        EventMesg().apply {
            event = Event.TIMER
            eventType = type
            eventGroup = 0u
            timestamp = at
        }

    /**
     * The name as a FIT string field can carry it. The field holds 255 bytes, its closing NUL
     * included, and the SDK throws past that; a NUL inside the name would end it early. Cut on a
     * UTF-8 character boundary: a longer name is a display matter, not a reason to refuse the course.
     */
    private fun String.toWireName(): String {
        val clean = replace(Char(0).toString(), "")
        val bytes = clean.encodeToByteArray()
        if (bytes.size <= MAX_NAME_BYTES) return clean
        var end = MAX_NAME_BYTES
        while (bytes[end].toInt() and 0xC0 == 0x80) end--
        return bytes.decodeToString(0, end)
    }

    private fun FitSport.toSdkSport(): Sport =
        when (this) {
            FitSport.CYCLING -> Sport.CYCLING
            FitSport.RUNNING -> Sport.RUNNING
            FitSport.GENERIC -> Sport.GENERIC
        }

    /**
     * Rounded, not truncated: `totalElapsedTimeS` is `durationMs / 1000.0`, and the round trip
     * through seconds is inexact — `1001.0 / 1000.0 * 1000.0` is `1000.9999999999999`. Truncating
     * lost that millisecond, and with a sub-second start instant the lap END fell one whole second
     * before its last record (whose offset is the truncated `durationMs`) and its `STOP` event.
     * Rounding recovers `durationMs` exactly for whole milliseconds and never undershoots its
     * truncation otherwise, so the lap always ends at or after its last record.
     */
    private fun Double.secondsAsDuration(): Duration = (this * 1000.0).roundToLong().milliseconds

    private const val MAX_NAME_BYTES = 254

    private val UINT8_RANGE = 0..0xFE

    private val UINT16_RANGE = 0..0xFFFE

    private val SINT8_RANGE = -128..126

    /** Arbitrary but stable placeholder identifiers. */
    private const val PRODUCT_ID: UShort = 12345u

    private const val SERIAL_NUMBER: UInt = 12345u
}
