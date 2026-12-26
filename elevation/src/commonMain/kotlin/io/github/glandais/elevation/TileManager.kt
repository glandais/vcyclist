package io.github.glandais.elevation

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/**
 * Caches decoded [Tile]s keyed by [TileCoordinates], using [fetcher] to download missing tiles
 * via [urlTemplate].
 *
 * The [urlTemplate] follows the `https://host/{z}/{x}/{y}.webp` convention — the `{z}`, `{x}`
 * and `{y}` placeholders are substituted with the integer tile coordinates, and `{bbox}` with the
 * tile's WMS 1.3.0 EPSG:4326 footprint (see [ElevationProviderConfig]).
 *
 * @param fetcher pluggable for tests; defaults to the platform-specific [fetchAndDecodeTile].
 */
class TileManager(
    val urlTemplate: String,
    cacheSize: Int,
    private val fetcher: suspend (String) -> RawTile = ::fetchAndDecodeTile,
) {
    /**
     * When set, a tile whose fetch fails is a tile of **no data** instead of an exception: the
     * provider that owns this manager has a fallback, which then reads those points. Recorded in
     * the caller's [TileFailureLog], and remembered for [UnreadableTiles.retryAfterMs] so that every
     * point of a dead tile does not ask the server again.
     */
    internal var unreadable: UnreadableTiles? = null

    /**
     * The edge, in pixels, every tile must have, or `null` to take what comes. Set by the provider,
     * which addresses pixels with it: a tile of another size would be read at the wrong place.
     */
    internal var tileSize: Int? = null

    /**
     * Set for a server that publishes every tile **of land** down to this zoom: there, a 404 or a 410
     * is the open sea — a tile of no data, not an error. Deeper, a missing tile may just as well be
     * land the server has no finer data for, and stays an error. Needs [tileSize].
     */
    internal var landPublishedToZoom: Int? = null

    private val rootMutex = Mutex()
    private var rootServed = false

    private val cache: LruCache<TileCoordinates, Tile> =
        LruCache(
            maxSize = cacheSize,
            loader = { tc -> Tile(load(tc)) },
        )

    private suspend fun load(tc: TileCoordinates): RawTile {
        val url = buildUrl(tc)
        val size = tileSize ?: return fetcher(url)
        val raw =
            try {
                fetcher(url)
            } catch (e: TileFetchException) {
                val gone = e.status == 404 || e.status == 410
                if (gone && tc.z <= (landPublishedToZoom ?: -1) && servesItsRoot()) return noDataTile(size)
                throw e
            }
        check(raw.width == size && raw.height == size) {
            "Tile at $url is ${raw.width} × ${raw.height} px, but the provider is configured with tileSize = $size"
        }
        return raw
    }

    /**
     * Whether the server still answers for the pyramid's root tile, asked at most once successfully.
     * A server that moved answers 404 to everything, which must not read as a world of sea.
     */
    private suspend fun servesItsRoot(): Boolean =
        rootMutex.withLock {
            if (!rootServed) {
                rootServed =
                    try {
                        fetcher(buildUrl(TileCoordinates(x = 0, y = 0, z = 0)))
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (e is Error) throw e
                        false
                    }
            }
            rootServed
        }

    suspend fun getTile(tileCoords: TileCoordinates): Tile {
        val unreadable = unreadable ?: return cache.get(tileCoords)
        unreadable.cached(tileCoords)?.let { return it }
        return try {
            cache.get(tileCoords)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Not `Exception`: a JavaScript `fetch` that fails rejects with a native `TypeError`,
            // which Kotlin/JS sees as a bare Throwable.
            if (e is Error) throw e
            // A cancelled job can surface as something else (a fetcher wrapping it): ask the job.
            currentCoroutineContext().ensureActive()
            unreadable.remember(tileCoords, e)
        }
    }

    suspend fun clear() = cache.clear()

    private fun buildUrl(tc: TileCoordinates): String =
        urlTemplate
            .replace("{z}", tc.z.toString())
            .replace("{x}", tc.x.toString())
            .replace("{y}", tc.y.toString())
            .let { if ("{bbox}" in it) it.replace("{bbox}", wmsBbox4326(tc)) else it }

    internal suspend fun cachedKeys(): List<TileCoordinates> = cache.snapshotKeys()
}
