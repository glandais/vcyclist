package io.github.glandais.elevation

import kotlinx.coroutines.await
import kotlinx.coroutines.test.runTest
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the elevation door does when `fetch` itself fails, which JavaScript reports with a native
 * `TypeError`: a Kotlin `Throwable` that is **not** an `Exception`. `globalThis.fetch` is replaced,
 * so nothing here touches the network, in Node or in a browser.
 */
class TileFetcherJsFailureTest {
    private val realFetch: dynamic = js("globalThis.fetch")
    private val asked = mutableListOf<String>()

    /** Every request is recorded and refused, as an offline machine or a CORS error does. */
    private fun goOffline() {
        val record = { url: String ->
            asked += url
            Unit
        }
        js("globalThis.fetch = function (url) { record(url); return Promise.reject(new TypeError('Failed to fetch')); }")
    }

    @AfterTest
    fun restoreFetch() {
        val real = realFetch
        js("globalThis.fetch = real")
    }

    private val small = ElevationProviderConfig(zoomLevel = 3, tileSize = 4, tileUrlTemplate = "https://dem.invalid/{z}/{x}/{y}")

    private fun flat(metres: Double): RawTile {
        val packed = encodeTerrarium(metres)
        return RawTile(
            4,
            4,
            ByteArray(4 * 4 * 4) { i ->
                when (i % 4) {
                    0 -> (packed shr 16).toByte()
                    1 -> (packed shr 8).toByte()
                    2 -> packed.toByte()
                    else -> 255.toByte()
                }
            },
        )
    }

    private val fallback = ElevationProvider(small) { flat(100.0) }

    /** Audit AB10. */
    @Test
    fun aRefusedConnectionIsReadFromTheFallback() =
        runTest {
            goOffline()
            for (encoding in TileEncoding.entries) {
                val provider = ElevationProvider(small.copy(encoding = encoding)).withFallback(fallback)
                assertEquals(100.0, provider.getElevation(45.0, 6.0), 0.01, "$encoding")
            }
            assertTrue(asked.isNotEmpty(), "the tiles must have been asked for")
        }

    @Test
    fun aCustomFetcherRejectingWithANativeErrorIsADeadTileToo() =
        runTest {
            val rejected: () -> Promise<RawTile> = { js("Promise.reject(new TypeError('x'))").unsafeCast<Promise<RawTile>>() }
            val provider = ElevationProvider(small) { rejected().await() }.withFallback(fallback)
            assertEquals(100.0, provider.getElevation(45.0, 6.0), 0.01)
        }

    /** Audit AB55. */
    @Test
    fun abroadAsksIgnForNothing() =
        runTest {
            goOffline()
            runCatching { newElevationProvider(null).getElevation(46.53, 10.45) }
            assertTrue(asked.isNotEmpty(), "Mapterhorn must have been asked for")
            assertEquals(emptyList(), asked.filter { "geopf" in it })
        }

    /** Audit AB33: a template alone means the Terrarium server it has always meant. */
    @Test
    fun aTemplateWithoutASourceIsATerrariumServer() {
        val dto = js("({ tileUrlTemplate: 'https://dem.invalid/{z}/{x}/{y}.webp' })").unsafeCast<ElevationProviderConfigDto>()
        val provider = newElevationProvider(dto)
        assertEquals(TileEncoding.TERRARIUM, provider.config.encoding)
        assertEquals(512, provider.config.tileSize)
        assertEquals(12, provider.config.zoomLevel)
        assertNull(provider.fallback, "no other source may answer for the caller's own server")
    }

    @Test
    fun aTemplateWithTheIgnSourceStaysBil() {
        val dto =
            js("({ source: 'ign-lidar-hd', tileUrlTemplate: 'https://mirror.invalid/{z}/{x}/{y}.bil' })")
                .unsafeCast<ElevationProviderConfigDto>()
        assertEquals(TileEncoding.BIL32, newElevationProvider(dto).config.encoding)
    }
}
