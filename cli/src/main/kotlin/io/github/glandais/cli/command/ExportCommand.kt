package io.github.glandais.cli.command

import io.github.glandais.cli.ExitCodes
import io.github.glandais.cli.diskCachedElevationProvider
import io.github.glandais.cli.mixin.FilesMixin
import io.github.glandais.engine.gpx.GpxParser
import io.github.glandais.engine.gpx.GpxWriter
import io.github.glandais.engine.gpx.tracksAsPaths
import io.github.glandais.engine.io.CsvWriter
import io.github.glandais.engine.io.JsonWriter
import io.github.glandais.fit.FitUnits
import io.github.glandais.fit.toFitBytes
import io.github.glandais.map.HttpTileFetcher
import io.github.glandais.map.SrtmMapProducer
import io.github.glandais.map.TileMapProducer
import picocli.CommandLine
import java.io.File
import java.util.concurrent.Callable
import kotlin.time.Instant

/**
 * Derived outputs for a GPX file that is already as you want it: maps, FIT, CSV, JSON. No
 * physics — use `enhance` for that.
 *
 * ## `--tile-url` has no default, on purpose
 *
 * Following the decision recorded in task g14: every public tile server has a usage policy, and
 * shipping a default is what leads tools to hammer OpenStreetMap's servers without their users
 * realising. `--map` therefore requires `--tile-url`, and the error says why.
 */
@CommandLine.Command(
    name = "export",
    description = ["Produce maps and data exports from GPX files."],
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
class ExportCommand : Callable<Int> {
    @field:CommandLine.Mixin
    var files: FilesMixin = FilesMixin()

    @field:CommandLine.Option(
        names = ["--map"],
        description = ["Write a PNG of the track over map tiles. Requires --tile-url."],
    )
    var mapOut: File? = null

    @field:CommandLine.Option(
        names = ["--tile-url"],
        description = [
            "Tile URL pattern with {z}/{x}/{y} and optional {s}. No default: you choose the",
            "source and accept its usage policy. See map/README.md.",
        ],
    )
    var tileUrl: String? = null

    @field:CommandLine.Option(
        names = ["--elevation-map"],
        description = ["Write a PNG of the terrain coloured by altitude. Downloads DEM tiles."],
    )
    var elevationMapOut: File? = null

    @field:CommandLine.Option(
        names = ["--gpx"],
        description = ["Re-write the GPX, optionally re-stamped with --start-time."],
    )
    var gpxOut: File? = null

    @field:CommandLine.Option(
        names = ["--no-extensions"],
        description = [
            "Write a bare GPX: no <extensions>, so no power, heart rate, cadence or",
            "temperature. <ele> and <time> are standard GPX and are kept.",
        ],
    )
    var noExtensions: Boolean = false

    @field:CommandLine.Option(names = ["--csv"], description = ["Write a CSV export."])
    var csvOut: File? = null

    @field:CommandLine.Option(names = ["--json"], description = ["Write a JSON export."])
    var jsonOut: File? = null

    @field:CommandLine.Option(
        names = ["--fit"],
        description = ["Write a Garmin FIT course. Requires --start-time."],
    )
    var fitOut: File? = null

    @field:CommandLine.Option(
        names = ["--start-time"],
        description = ["Absolute instant of the first point, ISO-8601. Required by --fit."],
    )
    var startTime: String? = null

    @field:CommandLine.Option(names = ["--width"], description = ["Map width in pixels, with --height."])
    var width: Int? = null

    @field:CommandLine.Option(names = ["--height"], description = ["Map height in pixels, with --width."])
    var height: Int? = null

    @field:CommandLine.Option(
        names = ["--max-size"],
        description = ["Largest map dimension in pixels (default: \${DEFAULT-VALUE})"],
    )
    var maxSize: Int = 1024

    @field:CommandLine.Option(names = ["--zoom"], description = ["Explicit tile zoom level."])
    var zoom: Int? = null

    @field:CommandLine.Option(
        names = ["--margin"],
        description = ["Padding around the track, as a ratio (default: \${DEFAULT-VALUE})"],
    )
    var margin: Double = 0.1

    @field:CommandLine.Option(names = ["-q", "--quiet"], description = ["Print nothing on success."])
    var quiet: Boolean = false

    @field:CommandLine.Spec
    lateinit var spec: CommandLine.Model.CommandSpec

    override fun call(): Int {
        files.outputRefusal()?.let {
            spec.commandLine().err.println(it)
            return ExitCodes.USAGE
        }
        if (mapOut != null && tileUrl.isNullOrBlank()) {
            spec.commandLine().err.println(
                "--map requires --tile-url. vcyclist ships no default tile source on purpose: the " +
                    "choice of server carries that server's usage policy. See map/README.md.",
            )
            return ExitCodes.USAGE
        }
        if (fitOut != null && startTime == null) {
            spec.commandLine().err.println(
                "--fit requires --start-time: the FIT format has no relative clock.",
            )
            return ExitCodes.USAGE
        }
        if ((width == null) != (height == null)) {
            spec.commandLine().err.println(
                "--width and --height go together: they frame an exact size. For a single limit, use --max-size.",
            )
            return ExitCodes.USAGE
        }
        framingWarnings().forEach { spec.commandLine().err.println(it) }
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
        if (listOfNotNull(mapOut, elevationMapOut, gpxOut, csvOut, jsonOut, fitOut).isEmpty()) {
            spec.commandLine().err.println(
                "Nothing to export. Pass at least one of --map, --elevation-map, --gpx, --csv, --json, --fit.",
            )
            return ExitCodes.USAGE
        }

        val inputs = files.batchInputs(spec.commandLine().err) ?: return ExitCodes.NO_INPUT
        val collisions =
            outputCollisions(
                inputs,
                listOf(
                    OutputRequest("--map", mapOut, "png"),
                    OutputRequest("--elevation-map", elevationMapOut, "png"),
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
            runCatching { exportOne(OutputNaming(input, inputs.count, claims), input, start) }
                .onFailure { failures.add("${input.path}: ${it.message ?: it::class.simpleName}") }
        }
        if (failures.isNotEmpty()) {
            spec.commandLine().err.println("${failures.size} of ${inputs.count} file(s) failed:")
            failures.forEach { spec.commandLine().err.println("  $it") }
            return ExitCodes.RUNTIME
        }
        return 0
    }

    /** The framing options of `--map` that have no effect on this run. */
    private fun framingWarnings(): List<String> {
        if (mapOut == null) {
            val unused = listOf("--width" to width, "--height" to height, "--zoom" to zoom).filter { it.second != null }
            if (unused.isEmpty()) return emptyList()
            return listOf("warning: ${unused.joinToString { it.first }} only frame --map, which was not asked for.")
        }
        return if (zoom != null && width != null) listOf("warning: --zoom overrides --width and --height.") else emptyList()
    }

    private fun exportOne(
        naming: OutputNaming,
        input: File,
        start: Instant?,
    ) {
        val out = spec.commandLine().out
        if (!quiet) out.println("Reading ${input.path}")

        val document = GpxParser.parse(input.readBytes())
        val paths = document.tracksAsPaths()
        require(paths.isNotEmpty()) { "no track with any point" }

        gpxOut?.let { target ->
            write(
                naming.resolve(target, "gpx"),
                GpxWriter.write(
                    paths,
                    name = input.nameWithoutExtension,
                    waypoints = document.waypoints,
                    startTime = start,
                    writeExtensions = !noExtensions,
                ),
                out,
            )
        }

        mapOut?.let { target ->
            val file = naming.resolve(target, "png")
            file.absoluteFile.parentFile?.mkdirs()
            val map =
                TileMapProducer(files.cache, HttpTileFetcher()).createTileMap(
                    file = file,
                    paths = paths,
                    urlPattern = tileUrl!!,
                    margin = margin,
                    // Exactly one framing mode, in the same precedence the map module requires.
                    maxSize = if (zoom == null && width == null) maxSize else null,
                    width = if (zoom == null) width else null,
                    height = if (zoom == null) height else null,
                    zoom = zoom,
                )
            if (!quiet) out.println("  wrote ${file.path}")
            // A missing tile does not fail the export — the map is still useful — but it must not
            // pass unnoticed either, so this goes to stderr even under --quiet.
            missingTilesWarning(map.missingTileCount, map.tileCount, file)?.let {
                spec.commandLine().err.println(it)
            }
        }

        elevationMapOut?.let { target ->
            val file = naming.resolve(target, "png")
            file.absoluteFile.parentFile?.mkdirs()
            // Disk-cached under --cache like the map tiles above — until g34 this provider
            // ignored --cache and re-downloaded every DEM tile on every run.
            val provider = diskCachedElevationProvider(files.cache)
            SrtmMapProducer(provider).createSrtmMap(file, paths, maxSize = maxSize, margin = margin)
            if (!quiet) out.println("  wrote ${file.path}")
        }

        // One file per track, like `enhance` — see `trackOutputFiles` (task g28).
        csvOut?.let { target ->
            naming
                .resolveTracks(target, "csv", paths.size)
                .forEachIndexed { i, file -> write(file, CsvWriter.write(paths[i]), out) }
        }
        jsonOut?.let { target ->
            naming
                .resolveTracks(target, "json", paths.size)
                .forEachIndexed { i, file -> write(file, JsonWriter.write(paths[i]), out) }
        }
        fitOut?.let { target ->
            val file = naming.resolve(target, "fit")
            file.absoluteFile.parentFile?.mkdirs()
            // Every track goes into the one FIT file, as a lap each (task g25).
            file.writeBytes(paths.toFitBytes(input.nameWithoutExtension, start!!))
            if (!quiet) out.println("  wrote ${file.path}")
        }
    }

    private fun write(
        file: File,
        content: String,
        out: java.io.PrintWriter,
    ) {
        file.absoluteFile.parentFile?.mkdirs()
        file.writeText(content)
        if (!quiet) out.println("  wrote ${file.path}")
    }
}

/** The stderr line for a map drawn with [missing] of its [total] tiles absent, `null` if none. */
internal fun missingTilesWarning(
    missing: Int,
    total: Int,
    file: File,
): String? =
    if (missing == 0) {
        null
    } else {
        "  warning: $missing of $total map tile(s) could not be fetched for ${file.path}; " +
            "they are painted grey. Check --tile-url and the network, then re-run: failed tiles are not cached."
    }
