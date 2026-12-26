package io.github.glandais.cli.command

import io.github.glandais.cli.ExitCodes
import io.github.glandais.cli.diskCachedElevationProvider
import io.github.glandais.cli.mixin.BikeMixin
import io.github.glandais.cli.mixin.CyclistMixin
import io.github.glandais.cli.mixin.FilesMixin
import io.github.glandais.cli.mixin.WindMixin
import io.github.glandais.elevation.ElevationProvider
import io.github.glandais.elevation.ElevationSource
import io.github.glandais.elevation.TerrainOrigin
import io.github.glandais.engine.Course
import io.github.glandais.engine.CoursePhysics
import io.github.glandais.engine.ElevationCorrectionOptions
import io.github.glandais.engine.EngineConstants
import io.github.glandais.engine.EnhanceOptions
import io.github.glandais.engine.Enhancer
import io.github.glandais.engine.SimplifyPathOptions
import io.github.glandais.engine.TunnelScope
import io.github.glandais.engine.gpx.GpxParser
import io.github.glandais.engine.gpx.GpxPowerSource
import io.github.glandais.engine.gpx.GpxWriter
import io.github.glandais.engine.gpx.pathsToGpxDocument
import io.github.glandais.engine.gpx.tracksAsPaths
import io.github.glandais.engine.io.CsvWriter
import io.github.glandais.engine.io.JsonWriter
import io.github.glandais.engine.path.ElevationCorrectionStatus
import io.github.glandais.engine.path.ElevationGainOptions
import io.github.glandais.engine.path.ElevationGainPreset
import io.github.glandais.engine.path.ElevationStep
import io.github.glandais.engine.path.Path
import io.github.glandais.engine.path.TerrainProvenance
import io.github.glandais.engine.physics.AeroProviderConstant
import io.github.glandais.engine.physics.PowerProviderFromData
import io.github.glandais.engine.physics.RhoProviderEstimate
import io.github.glandais.engine.trajectory.CorridorMode
import io.github.glandais.engine.trajectory.CurvatureOptions
import io.github.glandais.engine.trajectory.RacingLine
import io.github.glandais.engine.trajectory.RacingLineOptions
import io.github.glandais.fit.FitUnits
import io.github.glandais.fit.toFitBytes
import kotlinx.coroutines.runBlocking
import picocli.CommandLine
import java.io.File
import java.util.concurrent.Callable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Instant

/**
 * Runs the enhancement pipeline over one or more GPX files.
 *
 * ## Why this is one command
 *
 * vcyclist has a single `Enhancer` pipeline, so splitting the work across several subcommands
 * would invent a distinction the code does not make. There is one `enhance` command, with the
 * pipeline stages exposed as flags.
 *
 * Every pipeline flag corresponds to a field of [EnhanceOptions] — no option here exists that
 * the engine cannot express.
 */
@CommandLine.Command(
    name = "enhance",
    description = ["Run the physics pipeline over GPX files and write the results."],
    mixinStandardHelpOptions = true,
    exitCodeOnInvalidInput = ExitCodes.USAGE,
    exitCodeOnExecutionException = ExitCodes.RUNTIME,
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = [
        "0:success",
        "${ExitCodes.USAGE}:bad arguments",
        "${ExitCodes.NO_INPUT}:no readable input file",
        "${ExitCodes.RUNTIME}:one or more files failed to process",
    ],
)
class EnhanceCommand : Callable<Int> {
    @field:CommandLine.Mixin
    var files: FilesMixin = FilesMixin()

    @field:CommandLine.Mixin
    var cyclist: CyclistMixin = CyclistMixin()

    @field:CommandLine.Mixin
    var bike: BikeMixin = BikeMixin()

    @field:CommandLine.Mixin
    var wind: WindMixin = WindMixin()

    @field:CommandLine.Option(
        names = ["--gpx"],
        description = ["Write the enhanced GPX. With several inputs this is a folder."],
    )
    var gpxOut: File? = null

    @field:CommandLine.Option(names = ["--csv"], description = ["Write a CSV export."])
    var csvOut: File? = null

    @field:CommandLine.Option(names = ["--json"], description = ["Write a JSON export."])
    var jsonOut: File? = null

    @field:CommandLine.Option(
        names = ["--fit"],
        description = ["Write a Garmin FIT course. Requires --start-time: FIT has no relative clock."],
    )
    var fitOut: File? = null

    @field:CommandLine.Option(
        names = ["--gpx-power-source"],
        description = [
            "Which power the written GPX carries: input (what the source file said, the",
            "default), computed (what the simulation produced), or computed-or-input.",
            "Unrelated to --gpx-power, which feeds the recorded power *into* the simulation.",
        ],
    )
    var gpxPowerSource: String = "input"

    @field:CommandLine.Option(
        names = ["--no-extensions"],
        description = [
            "Write a bare GPX: no <extensions>, so no power, heart rate, cadence or",
            "temperature. <ele> and <time> are standard GPX and are kept.",
        ],
    )
    var noExtensions: Boolean = false

    @field:CommandLine.Option(
        names = ["--start-time"],
        description = ["Absolute instant of the first point, ISO-8601 (e.g. 2026-08-01T08:00:00Z)."],
    )
    var startTime: String? = null

    // ---- Negatable pipeline flags --------------------------------------------
    //
    // These are `Boolean?`, not `Boolean`, and that is load-bearing. picocli's `negatable`
    // options applied to a NON-null boolean **toggle the field's initial value**: with an
    // initial `true`, `--no-virtualize` sets it to true and `--virtualize` sets it to false —
    // the exact opposite of what anyone would expect, and silent. With a nullable field the
    // behaviour is the intuitive one: absent leaves null, `--x` gives true, `--no-x` gives
    // false. The real default is then applied here, in [pipelineOptions].
    //
    // Caught by a test that ran the flag end to end rather than by reading the annotation.

    @field:CommandLine.Option(
        names = ["--fix-elevation"],
        negatable = true,
        description = [
            "Correct elevations from DEM tiles, kept on disk under --cache. Downloads what",
            "the cache does not hold yet. (default: false)",
        ],
    )
    var fixElevation: Boolean? = null

    @field:CommandLine.Option(
        names = ["--bridge-decks"],
        negatable = true,
        description = [
            "Ride bridge decks read from IGN's surface model; effective only with",
            "--fix-elevation and --dem-source ign-lidar-hd at its default zoom (15).",
            "--no-bridge-decks also skips the surface-model downloads. (default: on)",
        ],
    )
    var bridgeDecks: Boolean? = null

    @field:CommandLine.Option(
        names = ["--tunnels"],
        negatable = true,
        description = [
            "Flatten detected tunnels between their portals, on any DEM (needs",
            "--fix-elevation). Turn off on trails with steep real knolls, or outside",
            "IGN/Mapterhorn-LiDAR coverage where it is unmeasured. (default: on)",
        ],
    )
    var tunnels: Boolean? = null

    @field:CommandLine.Option(
        names = ["--tunnel-scope"],
        description = [
            "Where detected tunnels are flattened: measured-terrain (IGN LiDAR HD, and",
            "Mapterhorn in France, where the detector was measured) or everywhere",
            "(also on unmeasured terrain, GLO-30 abroad). (default: measured-terrain)",
        ],
    )
    var tunnelScope: String? = null

    /**
     * Builds the provider used when `--fix-elevation` is on. A settable seam so the offline test
     * can substitute a canned-tile provider — the wiring below it is exactly what task g34 found
     * missing (the option parsed, then `null` reached the Enhancer and the step was skipped), so
     * it must stay testable without the network.
     */
    internal var elevationProviderFactory: () -> ElevationProvider = {
        diskCachedElevationProvider(files.cache, demSource(), demZoom)
    }

    @field:CommandLine.Option(
        names = ["--dem-source"],
        description = [
            "DEM used by --fix-elevation: mapterhorn (worldwide, ~13.5 m per pixel at 45N) or",
            "ign-lidar-hd (IGN LiDAR HD terrain model, France only, ~3.4 m per pixel; falls",
            "back to mapterhorn wherever IGN has no data). At its default zoom (15),",
            "ign-lidar-hd also reads IGN's surface model and rides bridge decks instead of the",
            "valley under them, one more tile per terrain tile (default: \${DEFAULT-VALUE}).",
        ],
    )
    var demSource: String = ElevationSource.DEFAULT.id

    /** [demSource], resolved. Unknown ids fail here, before any tile is fetched. */
    internal fun demSource(): ElevationSource = ElevationSource.byId(demSource)

    @field:CommandLine.Option(
        names = ["--dem-zoom"],
        description = [
            "Web-Mercator zoom for the DEM lookup, 0-15 (default: the source's own, 12 for",
            "mapterhorn and 15 for ign-lidar-hd). At 12 Mapterhorn's tiles are ~19 m per pixel",
            "at the equator and ~13.5 m at 45N. Deeper zooms only carry real detail where the",
            "source has a high-resolution model; elsewhere they resample, which adds ripple a",
            "gain accumulator reads as ascent.",
        ],
    )
    var demZoom: Int? = null

    @field:CommandLine.Option(
        names = ["--elevation-smooth-window"],
        description = [
            "Triangular-kernel half-width in metres for the elevation smoother",
            "(default: \${DEFAULT-VALUE}). It decides the gradients the simulation rides,",
            "and so the duration (17.6%% on a switchback climb between 10 and 300 m, ~1%%",
            "elsewhere); the reported climbing is measured before smoothing and barely",
            "moves. See docs/guides/elevation.md.",
        ],
    )
    var elevationSmoothWindowM: Double = ElevationStep.DEFAULT_SMOOTH_WINDOW_M

    @field:CommandLine.Option(
        names = ["--elevation-gain-preset"],
        description = [
            "Scale the reported climbing is measured at: raw, barometric, dem, gps",
            "(default: \${DEFAULT-VALUE}). 'raw' is the unfiltered sum, which over-reports;",
            "'barometric' and 'gps' are Strava's documented 2 m and 10 m thresholds;",
            "'dem' is ours, sized for DEM rather than device noise.",
        ],
    )
    var elevationGainPreset: String = EngineConstants.DEFAULT_ELEVATION_GAIN_PRESET.id

    @field:CommandLine.Option(
        names = ["--elevation-gain-threshold"],
        description = [
            "Override the preset's hysteresis dead band, in metres. Climbing has to persist",
            "for this much before it counts. 0 disables the dead band.",
        ],
    )
    var elevationGainThresholdM: Double? = null

    @field:CommandLine.Option(
        names = ["--virtualize"],
        negatable = true,
        description = ["Simulate the ride physics (default: true)"],
    )
    var virtualize: Boolean? = null

    @field:CommandLine.Option(
        names = ["--simplify"],
        negatable = true,
        description = ["Simplify the output with Douglas-Peucker (default: true)"],
    )
    var simplify: Boolean? = null

    @field:CommandLine.Option(
        names = ["--simplify-tolerance"],
        description = ["Douglas-Peucker tolerance in metres (default: \${DEFAULT-VALUE})"],
    )
    var simplifyToleranceM: Double = SimplifyPathOptions().toleranceM

    @field:CommandLine.Option(
        names = ["--curvature"],
        negatable = true,
        description = [
            "Estimate turn radius by heading regression in a local planar frame instead of the",
            "older windowed bearing difference. Corrects tight bends, which the old estimate",
            "reported as up to twice too open. (default: true)",
        ],
    )
    var curvature: Boolean? = null

    @field:CommandLine.Option(
        names = ["--racing-line"],
        negatable = true,
        description = [
            "Ride the optimal trajectory through corners instead of the recorded line.",
            "REWRITES EVERY COORDINATE of the output; the originals are kept in the",
            "sourceLatitude/sourceLongitude fields. (default: false)",
        ],
    )
    var racingLine: Boolean? = null

    @field:CommandLine.Option(
        names = ["--corridor"],
        description = [
            "Which part of the road the racing line may use: lane, lane-left, full-road.",
            "'lane' keeps to your own side and never crosses the centreline.",
            "'full-road' uses the whole carriageway - CLOSED ROADS AND TIME TRIALS ONLY,",
            "it is illegal on any open road. (default: \${DEFAULT-VALUE})",
        ],
    )
    var corridor: String = RacingLineOptions.DEFAULT.corridor.id

    @field:CommandLine.Option(
        names = ["--road-width"],
        description = [
            "Road width in metres, assumed where the GPX carries none. The racing line's",
            "gain is proportional to this, so a wrong value is proportionally wrong.",
            "(default: \${DEFAULT-VALUE})",
        ],
    )
    var roadWidthM: Double = RacingLineOptions.DEFAULT.defaultRoadWidthM

    @field:CommandLine.Option(
        names = ["--racing-line-report"],
        description = [
            "Print what the racing line decided, corner by corner, without needing to diff",
            "the output GPX. Works whether or not --racing-line is applied.",
        ],
    )
    var racingLineReport: Boolean = false

    @field:CommandLine.Option(
        names = ["--one-point-per-second"],
        negatable = true,
        description = ["Resample to 1 Hz before simplifying (default: true)"],
    )
    var onePointPerSecond: Boolean? = null

    @field:CommandLine.Option(
        names = ["--gpx-power"],
        description = [
            "Replay the power recorded in the GPX instead of the rider model: overrides",
            "--cyclist-model, --cyclist-power and the options that tune them.",
        ],
    )
    var useGpxPower: Boolean = false

    @field:CommandLine.Option(names = ["-q", "--quiet"], description = ["Print nothing on success."])
    var quiet: Boolean = false

    /**
     * `--xlsx` exists only to explain itself. XLSX output is deliberately not supported, and
     * answering "unknown option" would leave someone who expected it guessing whether they
     * mistyped it.
     */
    @field:CommandLine.Option(names = ["--xlsx"], hidden = true, description = ["Not supported; use --csv."])
    var xlsx: File? = null

    @field:CommandLine.Spec
    lateinit var spec: CommandLine.Model.CommandSpec

    override fun call(): Int {
        files.outputRefusal()?.let {
            spec.commandLine().err.println(it)
            return ExitCodes.USAGE
        }
        if (xlsx != null) {
            spec.commandLine().err.println(
                "XLSX export is not supported by vcyclist. Use --csv instead — see cli/README.md.",
            )
            return ExitCodes.USAGE
        }
        if (fitOut != null && startTime == null) {
            spec.commandLine().err.println(
                "--fit requires --start-time: the FIT format has no relative clock, so the absolute " +
                    "instant of the first point must be given explicitly.",
            )
            return ExitCodes.USAGE
        }
        val power =
            parsePowerSource(gpxPowerSource) ?: run {
                spec.commandLine().err.println(
                    "--gpx-power-source is not one of input, computed, computed-or-input: $gpxPowerSource",
                )
                return ExitCodes.USAGE
            }
        val start =
            startTime?.let {
                runCatching { Instant.parse(it) }.getOrElse { _ ->
                    spec.commandLine().err.println("--start-time is not a valid ISO-8601 instant: $it")
                    return ExitCodes.USAGE
                }
            }
        if (fitOut != null && start != null && !FitUnits.isDateTime(start)) {
            spec.commandLine().err.println("--start-time $start cannot be written in a FIT file, which holds ${FitUnits.DATE_TIME_RANGE}")
            return ExitCodes.USAGE
        }

        // Everything the engine can refuse in the options is built here, before any file is read: a
        // bad value is a usage error (64), not a failure of the first file that meets it (70).
        val options: EnhanceOptions
        val elevationProvider: ElevationProvider?
        try {
            // Resolved even without --fix-elevation: a misspelled source should not wait for the day
            // the flag is added.
            demSource()
            cyclist.toCyclist()
            cyclist.toPowerSpec()
            bike.toBike()
            wind.toWindProvider()
            options = pipelineOptions()
            // One provider for the whole batch, so its tile cache is shared across files — and none
            // at all otherwise: it is an HTTP client a run without --fix-elevation has no use for.
            elevationProvider = if (options.fixElevation) elevationProviderFactory() else null
        } catch (e: IllegalArgumentException) {
            spec.commandLine().err.println(e.message)
            return ExitCodes.USAGE
        }

        // A preset that silently beats an explicit flag is unconventional on a command line, so
        // say so rather than leaving the user to wonder why --cyclist-max-angle did nothing.
        cyclist.roadConditionWarning()?.let { spec.commandLine().err.println(it) }
        gpxPowerWarning()?.let { spec.commandLine().err.println(it) }

        val inputs = files.batchInputs(spec.commandLine().err) ?: return ExitCodes.NO_INPUT
        val collisions =
            outputCollisions(
                inputs,
                listOf(
                    OutputRequest("--gpx", gpxOut, "gpx"),
                    OutputRequest("--csv", csvOut, "csv"),
                    OutputRequest("--json", jsonOut, "json"),
                    OutputRequest("--fit", fitOut, "fit"),
                ),
            )
        if (collisions.isNotEmpty()) {
            reportCollisions(collisions, spec.commandLine().err)
            return ExitCodes.USAGE
        }

        val claims = OutputClaims()
        val failures = inputs.failures()
        for (input in inputs.files) {
            // One bad file must not abort the batch — the others are still worth processing, and
            // the caller learns about every failure at the end rather than the first one only.
            runCatching { processOne(OutputNaming(input, inputs.count, claims), input, options, start, power, elevationProvider) }
                .onFailure { failures.add("${input.path}: ${it.message ?: it::class.simpleName}") }
        }

        if (failures.isNotEmpty()) {
            spec.commandLine().err.println("${failures.size} of ${inputs.count} file(s) failed:")
            failures.forEach { spec.commandLine().err.println("  $it") }
            return ExitCodes.RUNTIME
        }
        return 0
    }

    /** The rider options `--gpx-power` leaves without effect, when the user typed any of them. */
    private fun gpxPowerWarning(): String? {
        if (!useGpxPower) return null
        val parsed = spec.commandLine().parseResult ?: return null
        val overridden = RIDER_POWER_OPTIONS.filter { parsed.hasMatchedOption(it) }
        if (overridden.isEmpty()) return null
        return "warning: --gpx-power overrides ${overridden.joinToString()}; the recorded power is replayed as it is, " +
            "so the rider model never runs. Drop --gpx-power to use them."
    }

    /** Resolve the nullable flags against their real defaults — see the note on the fields. */
    internal fun pipelineOptions(): EnhanceOptions =
        EnhanceOptions(
            // Off by default: correcting elevations downloads DEM tiles, and a CLI should not
            // reach the network unless asked.
            fixElevation = fixElevation ?: false,
            computeMaxSpeeds = true,
            virtualizeTrack = virtualize ?: true,
            computeOnePointPerSecond = onePointPerSecond ?: true,
            simplifyPath = SimplifyPathOptions(enabled = simplify ?: true, toleranceM = simplifyToleranceM),
            curvature = CurvatureOptions(enabled = curvature ?: CurvatureOptions.DEFAULT.enabled),
            racingLine =
                RacingLineOptions(
                    enabled = racingLine ?: RacingLineOptions.DEFAULT.enabled,
                    corridor = CorridorMode.byId(corridor),
                    defaultRoadWidthM = roadWidthM,
                ),
            elevationGain = elevationGainOptions(),
            elevationSmoothWindowM = elevationSmoothWindowM,
            elevationCorrections =
                ElevationCorrectionOptions(
                    bridgeDecks = bridgeDecks ?: ElevationCorrectionOptions.DEFAULT.bridgeDecks,
                    tunnels = tunnels ?: ElevationCorrectionOptions.DEFAULT.tunnels,
                    tunnelScope = tunnelScope?.let { TunnelScope.byId(it) } ?: ElevationCorrectionOptions.DEFAULT.tunnelScope,
                ),
        )

    /** The preset, with `--elevation-gain-threshold` overriding its dead band when given. */
    private fun elevationGainOptions(): ElevationGainOptions {
        val preset = ElevationGainPreset.byId(elevationGainPreset)
        return ElevationGainOptions(
            preset = preset,
            thresholdM = elevationGainThresholdM ?: preset.thresholdM,
        )
    }

    /**
     * Stamp `--road-width` onto every point when the user actually typed it.
     *
     * Without this the flag is a no-op on any file a modern router produced. `GpxToPath` infers a
     * width from the OSM `highway` class, and file-derived data outranks an option default — so on
     * a route tagged `highway=secondary` the inferred 6.0 m would silently beat `--road-width 3`,
     * and the user would see no change at all.
     *
     * The precedence a typed flag deserves is above both inference *and* the file's own width: a
     * class-typical figure is a guess, a file's `<roadwidth>` is somebody else's measurement, and
     * an explicit argument is this user telling us about this road. Checked against
     * `hasMatchedOption` rather than against the default value, so passing the default explicitly
     * still counts as being told.
     */
    private fun applyRoadWidthOverride(path: Path) {
        val matched = spec.commandLine().parseResult?.hasMatchedOption("--road-width") ?: false
        if (!matched) return
        for (i in 0 until path.size) path.setRoadWidth(i, roadWidthM)
    }

    /**
     * Print what the racing line decided, corner by corner.
     *
     * Deliberately independent of whether `--racing-line` is applied: the analysis takes a `Path`
     * and returns numbers, so asking what the stage *would* do never moves a coordinate. A stage
     * that rewrites every position in a rider's file should be answerable without being run.
     *
     * Printed before the pipeline, on the densified-but-unsimulated path, which is the geometry the
     * stage itself would see.
     */
    private fun printRacingLineReport(
        path: Path,
        options: EnhanceOptions,
    ) {
        val out = spec.commandLine().out
        val report = RacingLine.analyze(path, options.racingLine)
        if (report == null) {
            out.println("  racing line: path too short or degenerate to analyse")
            return
        }
        out.println(
            "  racing line: ${report.corners.size} corner(s), corridor up to " +
                "%.2f m wide, %d iterations, converged=%s".format(
                    report.maxCorridorWidthM,
                    report.newtonIterations,
                    report.converged,
                ),
        )
        if (report.corners.isEmpty()) return
        out.println(
            "    %-6s %-8s %8s %8s %8s %8s %-7s".format(
                "at m",
                "kind",
                "turn deg",
                "R road",
                "R line",
                "apex n",
                "apex",
            ),
        )
        for (corner in report.corners) {
            var tightestLine = Double.MAX_VALUE
            for (i in corner.fromIndex until corner.untilIndex) {
                val k = report.trajectoryCurvature[i]
                val r = if (abs(k) < 1e-12) Double.POSITIVE_INFINITY else 1.0 / abs(k)
                if (r < tightestLine) tightestLine = r
            }
            // The offset *at the apex*, not the largest one over the span. An out-in-out line's
            // biggest excursion is at entry or exit, so reporting the extreme says nothing about
            // whether the apex was cut — which is the question anyone looking at this is asking.
            // Inside is left of travel on a left turn, so `n·direction > 0` means the apex was cut.
            val apexOffset = report.lateralOffsetM[corner.apexIndex]
            val cutsApex = apexOffset * corner.direction > 0.0
            out.println(
                "    %-6.0f %-8s %8.1f %8.1f %8.1f %8.2f %-7s".format(
                    path.distance(corner.fromIndex),
                    corner.kind.name,
                    corner.turnRad * 180.0 / PI,
                    corner.radiusQ20M,
                    tightestLine,
                    apexOffset,
                    if (cutsApex) "inside" else "OUTSIDE",
                ),
            )
        }
    }

    /**
     * Relay what the elevation corrections did. Each warning goes to stderr **even with
     * `--quiet`** — it says the output is knowingly wrong or depends on the network — and the exit
     * code stays 0: the ride was produced. The wording is the engine's; only the file and track are
     * prefixed. With `--fix-elevation` and not `--quiet`, one status line per track on stdout.
     */
    private fun reportElevationCorrections(
        input: File,
        enhanced: List<Path>,
        options: EnhanceOptions,
    ) {
        val err = spec.commandLine().err
        enhanced.forEachIndexed { i, path ->
            path.elevationCorrections?.warnings?.forEach { err.println("warning: ${input.path} track ${i + 1}: $it") }
        }
        if (quiet || !options.fixElevation) return
        val out = spec.commandLine().out
        enhanced.forEachIndexed { i, path ->
            val c = path.elevationCorrections ?: return@forEachIndexed
            val track = if (enhanced.size == 1) "" else " (track ${i + 1})"
            out.println(
                "  -> elevation corrections$track: bridge decks ${status(c.bridgeDecks, c.bridgeDecksApplied)}, " +
                    "tunnels ${status(c.tunnels, c.tunnelsApplied)}" +
                    if (c.tunnelsOutOfScope > 0) " (${c.tunnelsOutOfScope} out of scope)" else "",
            )
            c.terrain?.let { out.println("  -> terrain$track: ${terrainLine(it)}") }
        }
    }

    /** `ign-lidar-hd 98.2 km, mapterhorn-measured 1.3 km` — the origins read, by their wire id. */
    private fun terrainLine(t: TerrainProvenance): String =
        listOf(
            TerrainOrigin.IGN_LIDAR_HD to t.ignLidarHdKm,
            TerrainOrigin.MAPTERHORN_MEASURED to t.mapterhornMeasuredKm,
            TerrainOrigin.MAPTERHORN to t.mapterhornKm,
            TerrainOrigin.OTHER to t.otherKm,
            TerrainOrigin.NONE to t.noDataKm,
        ).filter { it.second >= 0.05 }
            .joinToString(", ") { (o, km) -> "${o.id} ${(km * 10).roundToLong() / 10.0} km" }
            .ifEmpty { "nothing read" }

    private fun status(
        s: ElevationCorrectionStatus,
        applied: Int,
    ): String = if (s == ElevationCorrectionStatus.APPLIED) "${s.id} ($applied)" else s.id

    private fun processOne(
        naming: OutputNaming,
        input: File,
        options: EnhanceOptions,
        start: Instant?,
        powerSource: GpxPowerSource,
        elevationProvider: ElevationProvider?,
    ) {
        val out = spec.commandLine().out
        if (!quiet) out.println("Reading ${input.path}")

        val document = GpxParser.parse(input.readBytes())
        val paths = document.tracksAsPaths()
        paths.forEach(::applyRoadWidthOverride)
        require(paths.isNotEmpty()) { "no track with any point" }
        if (racingLineReport) paths.forEach { printRacingLineReport(it, options) }

        if (!quiet) {
            out.println(
                "  -> ${paths.size} track(s), ${paths.sumOf { it.size }} points, " +
                    "%.1f m, gain %.1f m".format(
                        paths.sumOf { it.totalDistance },
                        paths.sumOf { it.elevationGain },
                    ),
            )
        }

        val enhanced = runBlocking { paths.map { enhanceOne(it, options, elevationProvider) } }

        if (!quiet) {
            out.println(
                "  -> ${enhanced.sumOf { it.size }} points, %.1f m, duration %.1f s, gain %.0f m / %.0f m (%s)".format(
                    enhanced.sumOf { it.totalDistance },
                    enhanced.sumOf { it.durationMs } / 1000.0,
                    enhanced.sumOf { it.reportedElevationGain },
                    -enhanced.sumOf { it.reportedElevationLoss },
                    options.elevationGain.preset.id,
                ),
            )
        }
        paths.forEachIndexed { i, path ->
            Enhancer.skippedOnePointPerSecond(path, options)?.let {
                spec.commandLine().err.println("warning: ${input.path} track ${i + 1}: $it")
            }
        }
        reportElevationCorrections(input, enhanced, options)

        gpxOut?.let { target ->
            val file = naming.resolve(target, "gpx")
            file.absoluteFile.parentFile?.mkdirs()
            file.writeText(
                GpxWriter.write(
                    pathsToGpxDocument(
                        enhanced,
                        name = input.nameWithoutExtension,
                        trackNames =
                            enhanced.indices.map { if (enhanced.size == 1) "virtualized" else "virtualized-${it + 1}" },
                        waypoints = document.waypoints,
                        startTime = start,
                        powerSource = powerSource,
                    ),
                    writeExtensions = !noExtensions,
                ),
            )
            if (!quiet) out.println("  wrote ${file.path}")
        }
        csvOut?.let { target ->
            naming
                .resolveTracks(target, "csv", enhanced.size)
                .forEachIndexed { i, file -> writeText(file, CsvWriter.write(enhanced[i]), out) }
        }
        jsonOut?.let { target ->
            naming
                .resolveTracks(target, "json", enhanced.size)
                .forEachIndexed { i, file -> writeText(file, JsonWriter.write(enhanced[i]), out) }
        }
        fitOut?.let { target ->
            val file = naming.resolve(target, "fit")
            file.absoluteFile.parentFile?.mkdirs()
            // Every track goes into the one FIT file, as a lap each (task g25).
            file.writeBytes(enhanced.toFitBytes(input.nameWithoutExtension, start!!))
            if (!quiet) out.println("  wrote ${file.path}")
        }
    }

    /**
     * `--gpx-power-source` → [GpxPowerSource], `null` when the value is not one of the three.
     * Parsed through [GpxPowerSource.fromWire], the one catalogue the JS and WASI doors also use,
     * so the three spellings cannot drift apart per surface.
     *
     * Validated in [call] alongside `--start-time`, before any file is read: a bad value is a
     * usage error (exit 64), not a runtime one, and it must not be discovered after half the
     * batch has been written.
     *
     * The option name deliberately differs from the pre-existing `--gpx-power`, which concerns
     * the simulation's *input* (replay the recorded power instead of the rider model). picocli
     * refuses the collision outright, which is how the clash was found.
     */
    private fun parsePowerSource(value: String): GpxPowerSource? = GpxPowerSource.fromWire(value.lowercase())

    private fun writeText(
        file: File,
        content: String,
        out: java.io.PrintWriter,
    ) {
        file.absoluteFile.parentFile?.mkdirs()
        file.writeText(content)
        if (!quiet) out.println("  wrote ${file.path}")
    }

    private suspend fun enhanceOne(
        path: Path,
        options: EnhanceOptions,
        elevationProvider: ElevationProvider?,
    ): Path {
        val physics =
            CoursePhysics(
                course = Course(path = path, cyclist = cyclist.toCyclist(), bike = bike.toBike()),
                rhoProvider = RhoProviderEstimate,
                aeroProvider = AeroProviderConstant,
                windProvider = wind.toWindProvider(),
                // --gpx-power replays what the file recorded; otherwise the rider model applies.
                cyclistPowerProvider = if (useGpxPower) PowerProviderFromData else cyclist.toPowerProvider(),
            )
        return Enhancer.enhanceCourse(physics, options, elevationProvider)
    }

    private companion object {
        /** Everything that configures the power model `--gpx-power` replaces. */
        val RIDER_POWER_OPTIONS =
            listOf(
                "--cyclist-model",
                "--cyclist-power",
                "--cyclist-cp",
                "--cyclist-wprime",
                "--cyclist-harmonics",
                "--cyclist-pacing",
                "--cyclist-slew",
            )
    }
}

/**
 * One output file per track (task g28).
 *
 * CSV and JSON describe a single [io.github.glandais.engine.path.Path], unlike GPX and FIT which
 * hold several. Until g28 the CLI wrote `paths.first()` and dropped the rest **silently**: the
 * point count printed a line earlier covered every track, the file covered one.
 *
 * A single track keeps [target] exactly as the user spelled it — that is the dominant case and its
 * file name must not change. Several tracks produce `name-1.csv`, `name-2.csv`, …, which is the
 * shape a spreadsheet can read one file at a time. Concatenating instead would have kept the
 * defect, merely disguised.
 */
internal fun trackOutputFiles(
    target: File,
    trackCount: Int,
): List<File> =
    if (trackCount <= 1) {
        listOf(target)
    } else {
        val base = target.nameWithoutExtension
        val extension = target.extension
        (1..trackCount).map { index ->
            val name = if (extension.isEmpty()) "$base-$index" else "$base-$index.$extension"
            File(target.absoluteFile.parentFile, name)
        }
    }
