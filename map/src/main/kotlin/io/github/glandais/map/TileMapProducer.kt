package io.github.glandais.map

import io.github.glandais.elevation.MathConstants
import io.github.glandais.engine.path.Path
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ThreadLocalRandom
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Renders one or more [Path]s over a downloaded tile background and writes a PNG.
 *
 * Framing is delegated to [MapImage] (task g13); this class adds tile fetching, the disk cache,
 * and drawing.
 *
 * ## The URL pattern is mandatory
 *
 * There is deliberately **no default tile source**. Shipping one is what leads applications to
 * hammer OpenStreetMap's public servers without their authors realising it. Passing a URL is an
 * explicit act, and it carries the obligation to honour that source's usage policy — see
 * [HttpTileFetcher] and `map/README.md`.
 *
 * The pattern accepts `{z}`, `{x}`, `{y}` and, optionally, `{s}` for a subdomain, which is
 * replaced with one of `a`, `b`, `c` at random.
 *
 * ## Cache
 *
 * Tiles land in `{cacheFolder}/{source}/{z}/{x}/{y}.png` and **never expire**. Tiles are immutable
 * in practice, and a render that silently changes because the background was updated between two
 * runs makes regression testing impossible. Clearing the folder is the way to refresh.
 *
 * `{source}` identifies the tile source, not just its server. It is the host, `_{port}` when the
 * port is explicit, then every whole path segment of the pattern before the first `{z}`/`{x}`/`{y}`:
 *
 * - `https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png` → `_s_.tile.openstreetmap.org`
 * - `http://tileserver:8080/styles/colorful/256/{z}/{x}/{y}.png` →
 *   `tileserver_8080/styles/colorful/256`
 *
 * Two styles of one server, or two servers on one host, therefore never share tiles. `{s}` is
 * kept as `_s_` rather than expanded, so the `a`/`b`/`c` subdomains share one cache. Whatever the
 * readable part cannot faithfully carry — a query string, an extension other than `.png`, a
 * placeholder inside a segment, characters that had to be replaced — is folded into a trailing
 * `h_{12 hex digits}` segment, a hash of the whole pattern, so distinct patterns still get distinct
 * directories. The key stays readable in the common case on purpose: a hash alone would be opaque
 * when working out why a render looks wrong. Segments are restricted to `[A-Za-z0-9._-]` and a
 * dots-only segment is rewritten, so no pattern can write outside [cacheFolder]. Details in
 * [TileCacheKey].
 *
 * Until 5.1.0 the directory was the host alone, which mixed sources sharing a host (a light and a
 * dark style of one tileserver, say). Tiles cached under that layout are **not migrated** — they
 * cannot be, since the old cache does not record which source a tile came from — so each source
 * is downloaded once more into its new directory. The old `{host}` directories can be deleted.
 *
 * A *failed* fetch is deliberately **not** cached. Caching a zero-byte marker would make the
 * failure permanent — a single network blip would blank that tile forever. Here a failure just
 * means no tile this time, and the next render retries. Successful tiles are still cached
 * indefinitely, so reproducibility is unaffected.
 *
 * A tile is written to a temporary file in the same folder and moved into place, so a render
 * interrupted mid-write never leaves a truncated tile behind. And a cached tile that no longer
 * decodes is deleted and fetched again rather than skipped forever.
 *
 * Neither rule depends on the [MissingTilePolicy]: a strict render still self-heals a corrupt
 * entry before judging the tile missing, and never caches bytes that failed to decode.
 *
 * ## Missing tiles
 *
 * A tile that cannot be obtained — no bytes from the fetcher, or bytes that do not decode — is
 * handled by the [MissingTilePolicy]. [TileFetcher.fetch] reports unavailability with `null`
 * either way; whether that fails the render is this class's decision, not the fetcher's.
 *
 * - [MissingTilePolicy.SKIP], the default: the render goes on, since a partly-drawn map beats an
 *   exception. But it is not silent either: the square is painted [MISSING_TILE_COLOR] (a
 *   neutral grey, not black, which reads as a tile that *is* dark) and counted in the returned
 *   [MapImage.missingTileCount].
 * - [MissingTilePolicy.FAIL]: [createTileMap] throws an [IOException] naming the tile's URL and
 *   z/x/y, on the first such tile, and writes no output file.
 *
 * @param cacheFolder root of the on-disk tile cache.
 * @param fetcher how tiles are retrieved. Injected so tests never touch the network.
 */
class TileMapProducer(
    private val cacheFolder: File,
    private val fetcher: TileFetcher = HttpTileFetcher(),
) {
    private var onMissingTile: MissingTilePolicy = MissingTilePolicy.SKIP

    /**
     * A secondary constructor rather than a third defaulted parameter on the primary one: that
     * would replace the `(File, TileFetcher)` constructor, and the synthetic one Kotlin callers
     * use for defaults, breaking every binary compiled against 5.0.
     *
     * @param onMissingTile what a tile that cannot be obtained does to the render — see
     *   [MissingTilePolicy].
     */
    constructor(
        cacheFolder: File,
        fetcher: TileFetcher,
        onMissingTile: MissingTilePolicy,
    ) : this(cacheFolder, fetcher) {
        this.onMissingTile = onMissingTile
    }

    /**
     * Render [paths] over tiles from [urlPattern] and write a PNG to [file].
     *
     * Exactly one framing mode must be chosen:
     *
     * - [maxSize] — deepest zoom at which neither dimension exceeds it;
     * - [width] and [height] — an image of exactly that size;
     * - [zoom] — an explicit zoom level, size follows from the track.
     *
     * @param colors one colour per path, cycled if there are more paths than colours.
     * @throws IOException under [MissingTilePolicy.FAIL], when a tile cannot be obtained or
     *   decoded. [file] is then left untouched: no partial image is written.
     */
    @JvmOverloads
    @Throws(IOException::class)
    fun createTileMap(
        file: File,
        paths: List<Path>,
        urlPattern: String,
        margin: Double = DEFAULT_MARGIN,
        maxSize: Int? = null,
        width: Int? = null,
        height: Int? = null,
        zoom: Int? = null,
        colors: List<Color> = listOf(DEFAULT_TRACK_COLOR),
    ): MapImage {
        require(urlPattern.isNotBlank()) { "A tile URL pattern is required — there is no default source" }
        require(colors.isNotEmpty()) { "At least one track colour is required" }

        val map = frame(paths, margin, maxSize, width, height, zoom)
        drawTiles(map, urlPattern)
        for ((i, path) in paths.withIndex()) {
            drawPath(map, path, colors[i % colors.size])
        }
        map.saveImage(file)
        return map
    }

    private fun frame(
        paths: List<Path>,
        margin: Double,
        maxSize: Int?,
        width: Int?,
        height: Int?,
        zoom: Int?,
    ): MapImage {
        val modes = listOfNotNull(maxSize?.let { "maxSize" }, width?.let { "width/height" }, zoom?.let { "zoom" })
        require(modes.size == 1) {
            "Choose exactly one framing mode (maxSize, width+height, or zoom); got ${modes.ifEmpty { listOf("none") }}"
        }
        return when {
            maxSize != null -> MapImage.ofMaxSize(paths, margin, maxSize)
            zoom != null -> MapImage.ofZoom(paths, margin, zoom)
            else -> {
                requireNotNull(width) { "width is required alongside height" }
                requireNotNull(height) { "height is required alongside width" }
                MapImage.ofSize(paths, margin, width, height)
            }
        }
    }

    /**
     * Draw every tile overlapping the frame over a [MISSING_TILE_COLOR] background. A tile that
     * cannot be obtained is, under [MissingTilePolicy.SKIP], skipped and counted in
     * [MapImage.missingTileCount], so the gap is grey and reported rather than black and silent;
     * under [MissingTilePolicy.FAIL] it throws, before the image is saved.
     */
    private fun drawTiles(
        map: MapImage,
        urlPattern: String,
    ) {
        val graphics = map.createGraphics()
        try {
            graphics.color = MISSING_TILE_COLOR
            graphics.fillRect(0, 0, map.image.width, map.image.height)
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)

            val tileSize = map.mapSpace.tileSize
            val iMin = floor(map.getTileI(map.minLon)).toInt()
            val iMax = ceil(map.getTileI(map.maxLon)).toInt()
            val jMin = floor(map.getTileJ(map.maxLat)).toInt()
            val jMax = ceil(map.getTileJ(map.minLat)).toInt()

            var total = 0
            var missing = 0
            for (i in iMin until iMax) {
                for (j in jMin until jMax) {
                    total++
                    val tile = tile(urlPattern, map.zoom, i, j)
                    if (tile == null) {
                        missing++
                        continue
                    }
                    val x = (i.toDouble() * tileSize - map.startX).toInt()
                    val y = (j.toDouble() * tileSize - map.startY).toInt()
                    // At its slot's size: an `@2x` source serves 512 px for the same square of ground.
                    graphics.drawImage(tile, x, y, tileSize, tileSize, null)
                }
            }
            map.tileCount = total
            map.missingTileCount = missing
        } finally {
            graphics.dispose()
        }
    }

    /**
     * Cached tile, fetching it if absent. `null` when it cannot be obtained or decoded — or, under
     * [MissingTilePolicy.FAIL], an [IOException] saying which tile and why.
     */
    private fun tile(
        urlPattern: String,
        zoom: Int,
        x: Int,
        y: Int,
    ): BufferedImage? {
        val cached = cacheFile(urlPattern, zoom, x, y)
        if (cached.isFile && cached.length() > 0) {
            runCatching { ImageIO.read(cached) }.getOrNull()?.let { return it }
            // Undecodable: a truncated write from an older version, or disk damage. Skipping it
            // would make that tile missing forever, since only a *present* file is looked at —
            // drop it and fetch again.
            cached.delete()
        }

        val url = expand(urlPattern, zoom, x, y)
        val bytes = fetcher.fetch(url) ?: return missing(url, zoom, x, y, "the fetcher returned no bytes")
        val image =
            runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()
                ?: return missing(url, zoom, x, y, "the ${bytes.size} bytes fetched do not decode as an image")

        // Only write once the bytes are known to decode, so the cache never holds an error page.
        // A cache write failure costs a re-download next time, never the tile we already have.
        runCatching { writeAtomically(cached, bytes) }
        return image
    }

    private fun missing(
        url: String,
        zoom: Int,
        x: Int,
        y: Int,
        reason: String,
    ): BufferedImage? =
        when (onMissingTile) {
            MissingTilePolicy.SKIP -> null
            MissingTilePolicy.FAIL -> throw IOException("Tile z=$zoom x=$x y=$y is unavailable from $url: $reason")
        }

    /**
     * Write [bytes] to a temporary file beside [target], then move it into place, so a reader
     * never sees a half-written tile. Atomic where the filesystem supports it; a plain replacing
     * move otherwise.
     */
    private fun writeAtomically(
        target: File,
        bytes: ByteArray,
    ) {
        val parent = target.absoluteFile.parentFile
        parent.mkdirs()
        val tmp = Files.createTempFile(parent.toPath(), target.name, ".tmp")
        try {
            Files.write(tmp, bytes)
            try {
                Files.move(tmp, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            Files.deleteIfExists(tmp)
            throw e
        }
    }

    /** `{cacheFolder}/{source}/{z}/{x}/{y}.png`, with `{source}` from [TileCacheKey]. */
    private fun cacheFile(
        urlPattern: String,
        zoom: Int,
        x: Int,
        y: Int,
    ): File = File(cacheFolder, "${TileCacheKey.of(urlPattern)}/$zoom/$x/$y.png")

    private fun expand(
        urlPattern: String,
        zoom: Int,
        x: Int,
        y: Int,
    ): String =
        urlPattern
            .replace("{z}", zoom.toString())
            .replace("{x}", x.toString())
            .replace("{y}", y.toString())
            // Spread requests over the source's subdomains. The cache key is derived from the
            // pattern, `{s}` unexpanded, so which subdomain served a tile does not affect cache hits.
            .replace("{s}", SUBDOMAINS[ThreadLocalRandom.current().nextInt(SUBDOMAINS.length)].toString())

    private fun drawPath(
        map: MapImage,
        path: Path,
        color: Color,
    ) {
        if (path.size == 0) return
        val graphics = map.createGraphics()
        try {
            graphics.stroke = BasicStroke(STROKE_WIDTH, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, TRACK_ALPHA)
            graphics.color = color

            val xs = IntArray(path.size)
            val ys = IntArray(path.size)
            for (i in 0 until path.size) {
                xs[i] = map.getX(path.longitude(i) * MathConstants.RAD_TO_DEG)
                ys[i] = map.getY(path.latitude(i) * MathConstants.RAD_TO_DEG)
            }
            graphics.drawPolyline(xs, ys, path.size)
        } finally {
            graphics.dispose()
        }
    }

    companion object {
        /** Subdomains substituted for `{s}`. */
        private const val SUBDOMAINS = "abc"

        private const val STROKE_WIDTH = 5.0f

        /** Semi-transparent so the map underneath stays legible. */
        private const val TRACK_ALPHA = 0.6f

        /** Default padding around the track, as a ratio of its extent. */
        const val DEFAULT_MARGIN: Double = 0.1

        val DEFAULT_TRACK_COLOR: Color = Color.RED

        /**
         * Painted where a tile could not be obtained: the same neutral grey
         * [SrtmMapProducer.NO_DATA_COLOR] uses for missing elevation, so missing data looks the
         * same on both kinds of map — and never black, which passes for a real (dark) tile.
         */
        val MISSING_TILE_COLOR: Color = SrtmMapProducer.NO_DATA_COLOR
    }
}
