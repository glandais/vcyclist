package io.github.glandais.api.service

import io.github.glandais.elevation.ElevationProvider
import io.github.glandais.elevation.ElevationProviderConfig
import io.github.glandais.elevation.ElevationSource
import io.github.glandais.elevation.RawTile
import io.github.glandais.elevation.defaultTileFetcher
import io.github.glandais.elevation.provider

/**
 * The server's DEM access: one [ElevationProvider] per `(source, zoomLevel)`, built on first use
 * and kept, so its tile cache serves every request.
 *
 * **How many are kept is bounded**, because the client picks the zoom and each provider holds up to
 * [cacheSize] decoded tiles per tier (1 MiB each for Mapterhorn, 256 KiB for IGN): the provider of
 * each source at its default zoom stays for the life of the server, and of the other zooms only the
 * [MAX_OTHER_ZOOMS] last used do. A released one still serves the requests holding it; the next
 * request at its zoom starts with an empty cache. The Mapterhorn provider every IGN zoom falls back
 * to is one and the same, the one requests for Mapterhorn itself read.
 *
 * **Requests share a provider concurrently**, with no lock: every piece of state on its read path
 * guards itself — the tile cache (`LruCache`, one `Mutex`, one download per tile however many
 * requests ask for it), the unreadable-tile memory and the per-host request pacer — and a `Tile`
 * is immutable once decoded. A cold ride therefore no longer holds the next request on the same
 * source for as long as it fetches; the compute gate still bounds how many run at once, and the
 * pacer how fast the tile server is asked. `ElevationGatewayConcurrencyTest` pins it.
 *
 * @param cacheSize decoded tiles each tier of a provider keeps, the library's own default when `null`
 * @param fetcherFor the tile transport of each tier — tests inject a flat Terrarium tile here;
 *   production uses the engine's [defaultTileFetcher]
 */
class ElevationGateway(
    private val cacheSize: Int? = null,
    private val fetcherFor: (ElevationProviderConfig) -> suspend (String) -> RawTile = ::defaultTileFetcher,
) {
    private val defaults = HashMap<ElevationSource, ElevationProvider>()

    /** The non-default zooms, least recently used first. */
    private val others = LinkedHashMap<Pair<ElevationSource, Int>, ElevationProvider>(16, 0.75f, true)

    /** The provider of [source] at [zoom] (`null`: the source's default zoom). */
    fun provider(
        source: ElevationSource,
        zoom: Int?,
    ): ElevationProvider {
        val zoomLevel = zoom ?: source.defaultZoomLevel
        // Building a provider fetches nothing, so the lock is held for a few allocations.
        return synchronized(this) {
            if (zoomLevel == source.defaultZoomLevel) {
                defaults[source] ?: build(source, zoomLevel).also { defaults[source] = it }
            } else {
                val key = source to zoomLevel
                others[key] ?: build(source, zoomLevel).also {
                    others[key] = it
                    if (others.size > MAX_OTHER_ZOOMS) others.remove(others.keys.first())
                }
            }
        }
    }

    /** [source]'s provider, its own fallback replaced by the shared one. */
    private fun build(
        source: ElevationSource,
        zoomLevel: Int,
    ): ElevationProvider {
        val own = source.provider(zoomLevel, cacheSize, fetcherFor)
        return source.fallback?.let { own.withFallback(provider(it, null)) } ?: own
    }

    private companion object {
        /** Providers kept at a zoom that is not their source's default, all sources together. */
        const val MAX_OTHER_ZOOMS = 2
    }
}
