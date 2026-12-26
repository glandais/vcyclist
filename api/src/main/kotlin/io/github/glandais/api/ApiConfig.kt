package io.github.glandais.api

import io.github.glandais.elevation.ElevationProviderConfig
import io.github.glandais.engine.climb.ClimbOptions
import io.github.glandais.engine.path.ElevationStep
import java.io.File
import java.net.URI
import java.net.URISyntaxException

/**
 * Settings of the **server**, not defaults of the engine: they are written here as literals, and
 * nowhere else. Engine defaults are read from the engine (see `docs/archive/tasks/api.md`).
 *
 * @property host interface to bind
 * @property port TCP port; `0` picks a free one
 * @property maxBodyBytes request bodies above this are rejected with 413 `payload-too-large`
 * @property maxTrackPoints total points across all parsed tracks, above which 413 `too-many-points`
 * @property maxSimulatedPoints points `/enhance` may simulate, across the selected paths, estimated
 *   before simulating from each path's **length** (`Enhancer.densifiedPointBound`): the pipeline
 *   densifies to a point every 2 m first, so two input points 1 000 km apart are half a million
 *   points of 44 doubles each. Above it, 413 `too-many-points`. The 1 Hz resample, whose size
 *   follows the ride's **duration**, is held to the same number
 * @property maxElevationPoints points in one elevation request, above which 413 `too-many-points`
 * @property requestTimeoutMs bound on the *response* time of CPU work (see `ComputeGate`)
 * @property computeConcurrency number of CPU-bound requests computed at once
 * @property corsOrigins allowed CORS origins (`*` allowed); empty disables CORS entirely
 * @property maxMapPixels largest width or height of a rendered map, in pixels: a framing that asks
 *   for more is 400 `invalid-option`. The map is rendered in memory (4 bytes a pixel), so this
 *   bounds a render's heap at `4 · maxMapPixels²` bytes
 * @property maxMapDemTiles DEM tiles a terrain map may read, estimated from its frame before
 *   rendering: a frame wider than that at the requested DEM zoom is 400 `invalid-option`
 * @property maxClimbAnalysisPoints largest `maxAnalysisPoints` of `/analysis/climbs`, above which 400
 *   `invalid-option`: the climb search is quadratic in it. At least the engine's own default
 * @property maxElevationSmoothWindowM largest `elevationSmoothWindowM` of `/enhance`, in metres, above
 *   which 400 `invalid-option`: the smoother reads every point of the window for every point. At
 *   least the engine's own default
 * @property demCacheTiles decoded DEM tiles kept in memory by each tier of a DEM provider (see
 *   `ElevationGateway`): 1 MiB a tile for Mapterhorn, 256 KiB for IGN. Not a limit on requests
 * @property mapTileUrlTemplate tile server for tiled maps; `null` disables them (503). An http(s) URL
 *   with `{z}`, `{x}`, `{y}` and optionally `{s}`; any other placeholder is refused here, without
 *   quoting the URL, which can carry a key
 * @property cacheDir scratch directory of the server
 */
data class ApiConfig(
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    val maxBodyBytes: Long = 20L * 1024 * 1024,
    val maxTrackPoints: Int = 200_000,
    val maxSimulatedPoints: Int = 500_000,
    val maxElevationPoints: Int = 10_000,
    val requestTimeoutMs: Long = 120_000,
    val computeConcurrency: Int = Runtime.getRuntime().availableProcessors(),
    val corsOrigins: List<String> = emptyList(),
    val maxMapPixels: Int = 4096,
    val maxMapDemTiles: Int = 1024,
    val maxClimbAnalysisPoints: Int = 10_000,
    val maxElevationSmoothWindowM: Double = 1_000.0,
    val demCacheTiles: Int = ElevationProviderConfig().cacheSize,
    val mapTileUrlTemplate: String? = null,
    val cacheDir: File = File(System.getProperty("java.io.tmpdir"), "vcyclist-api"),
) {
    init {
        require(port in 0..65535) { "port must be in 0..65535, was $port" }
        require(maxBodyBytes > 0) { "maxBodyBytes must be positive, was $maxBodyBytes" }
        require(maxTrackPoints > 0) { "maxTrackPoints must be positive, was $maxTrackPoints" }
        require(maxSimulatedPoints > 0) { "maxSimulatedPoints must be positive, was $maxSimulatedPoints" }
        require(maxElevationPoints > 0) { "maxElevationPoints must be positive, was $maxElevationPoints" }
        require(requestTimeoutMs > 0) { "requestTimeoutMs must be positive, was $requestTimeoutMs" }
        require(computeConcurrency > 0) { "computeConcurrency must be positive, was $computeConcurrency" }
        require(maxMapPixels > 0) { "maxMapPixels must be positive, was $maxMapPixels" }
        require(maxMapDemTiles > 0) { "maxMapDemTiles must be positive, was $maxMapDemTiles" }
        // Below the engine's default, a request that names nothing would be refused.
        val climbDefault = ClimbOptions.DEFAULT.maxAnalysisPoints
        require(maxClimbAnalysisPoints >= climbDefault) {
            "maxClimbAnalysisPoints must be at least $climbDefault, the engine's default, was $maxClimbAnalysisPoints"
        }
        val windowDefault = ElevationStep.DEFAULT_SMOOTH_WINDOW_M
        require(maxElevationSmoothWindowM.isFinite() && maxElevationSmoothWindowM >= windowDefault) {
            "maxElevationSmoothWindowM must be finite and at least $windowDefault, the engine's default, " +
                "was $maxElevationSmoothWindowM"
        }
        require(demCacheTiles > 0) { "demCacheTiles must be positive, was $demCacheTiles" }
        mapTileUrlTemplate?.let(::requireTileUrlTemplate)
    }

    companion object {
        const val ENV_PREFIX: String = "VCYCLIST_API_"

        /**
         * Reads the configuration from environment variables (`VCYCLIST_API_*`), then from the
         * command line (`--host`, `--port`, as `--port 8081` or `--port=8081`), the command line
         * winning. Unknown arguments and malformed values fail with [IllegalArgumentException].
         */
        fun fromEnvironment(
            args: Array<String>,
            env: Map<String, String>,
        ): ApiConfig {
            fun envOf(name: String): String? = env[ENV_PREFIX + name]?.trim()?.takeIf { it.isNotEmpty() }

            fun <T> parse(
                name: String,
                value: String,
                parser: (String) -> T?,
            ): T = parser(value) ?: throw IllegalArgumentException("Invalid value for $name: '$value'")

            val defaults = ApiConfig()
            var host = envOf("HOST") ?: defaults.host
            var port = envOf("PORT")?.let { parse("${ENV_PREFIX}PORT", it, String::toIntOrNull) } ?: defaults.port

            var i = 0
            while (i < args.size) {
                val arg = args[i]
                val (key, inline) =
                    if (arg.startsWith("--") && arg.contains('=')) {
                        arg.substringBefore('=') to arg.substringAfter('=')
                    } else {
                        arg to null
                    }
                val value: () -> String = {
                    inline ?: args.getOrNull(++i) ?: throw IllegalArgumentException("Missing value for $key")
                }
                when (key) {
                    "--host" -> host = value()
                    "--port" -> port = parse(key, value(), String::toIntOrNull)
                    else -> throw IllegalArgumentException("Unknown argument '$arg': expected --host or --port")
                }
                i++
            }

            return ApiConfig(
                host = host,
                port = port,
                maxBodyBytes =
                    envOf("MAX_BODY_BYTES")?.let { parse("${ENV_PREFIX}MAX_BODY_BYTES", it, String::toLongOrNull) }
                        ?: defaults.maxBodyBytes,
                maxTrackPoints =
                    envOf("MAX_TRACK_POINTS")?.let { parse("${ENV_PREFIX}MAX_TRACK_POINTS", it, String::toIntOrNull) }
                        ?: defaults.maxTrackPoints,
                maxSimulatedPoints =
                    envOf("MAX_SIMULATED_POINTS")?.let {
                        parse("${ENV_PREFIX}MAX_SIMULATED_POINTS", it, String::toIntOrNull)
                    } ?: defaults.maxSimulatedPoints,
                maxElevationPoints =
                    envOf("MAX_ELEVATION_POINTS")?.let {
                        parse("${ENV_PREFIX}MAX_ELEVATION_POINTS", it, String::toIntOrNull)
                    } ?: defaults.maxElevationPoints,
                requestTimeoutMs =
                    envOf("REQUEST_TIMEOUT_MS")?.let {
                        parse("${ENV_PREFIX}REQUEST_TIMEOUT_MS", it, String::toLongOrNull)
                    } ?: defaults.requestTimeoutMs,
                computeConcurrency =
                    envOf("COMPUTE_CONCURRENCY")?.let {
                        parse("${ENV_PREFIX}COMPUTE_CONCURRENCY", it, String::toIntOrNull)
                    } ?: defaults.computeConcurrency,
                corsOrigins =
                    envOf("CORS_ORIGINS")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                        ?: defaults.corsOrigins,
                maxMapPixels =
                    envOf("MAX_MAP_PIXELS")?.let { parse("${ENV_PREFIX}MAX_MAP_PIXELS", it, String::toIntOrNull) }
                        ?: defaults.maxMapPixels,
                maxMapDemTiles =
                    envOf("MAX_MAP_DEM_TILES")?.let {
                        parse("${ENV_PREFIX}MAX_MAP_DEM_TILES", it, String::toIntOrNull)
                    } ?: defaults.maxMapDemTiles,
                maxClimbAnalysisPoints =
                    envOf("MAX_CLIMB_ANALYSIS_POINTS")?.let {
                        parse("${ENV_PREFIX}MAX_CLIMB_ANALYSIS_POINTS", it, String::toIntOrNull)
                    } ?: defaults.maxClimbAnalysisPoints,
                maxElevationSmoothWindowM =
                    envOf("MAX_ELEVATION_SMOOTH_WINDOW_M")?.let {
                        parse("${ENV_PREFIX}MAX_ELEVATION_SMOOTH_WINDOW_M", it, String::toDoubleOrNull)
                    } ?: defaults.maxElevationSmoothWindowM,
                demCacheTiles =
                    envOf("DEM_CACHE_TILES")?.let { parse("${ENV_PREFIX}DEM_CACHE_TILES", it, String::toIntOrNull) }
                        ?: defaults.demCacheTiles,
                mapTileUrlTemplate = envOf("MAP_TILE_URL") ?: defaults.mapTileUrlTemplate,
                cacheDir = envOf("CACHE_DIR")?.let(::File) ?: defaults.cacheDir,
            )
        }
    }
}

/** The placeholders every tile template must have. */
private val TILE_COORDINATES = listOf("{z}", "{x}", "{y}")

/**
 * Refuses a [template] that `:map` could not expand into an http(s) URL. Checked at startup, so a
 * typo is the operator's error and not a failure of every request; the message never quotes the
 * template, which can carry an API key.
 */
private fun requireTileUrlTemplate(template: String) {
    val missing = TILE_COORDINATES.filter { it !in template }
    require(missing.isEmpty()) { "mapTileUrlTemplate has no ${missing.joinToString(", ")}" }
    val sample = (TILE_COORDINATES + "{s}").fold(template) { url, placeholder -> url.replace(placeholder, "0") }
    val uri =
        try {
            URI(sample)
        } catch (e: URISyntaxException) {
            // Neither the message nor the cause: both quote the URL.
            throw IllegalArgumentException(
                "mapTileUrlTemplate is not a valid URL (${e.reason}); its only placeholders are {z}, {x}, {y} and {s}",
            )
        }
    require(uri.scheme?.lowercase() in setOf("http", "https") && uri.host != null) {
        "mapTileUrlTemplate must be an absolute http or https URL"
    }
}
