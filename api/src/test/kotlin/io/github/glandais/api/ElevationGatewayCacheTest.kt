package io.github.glandais.api

import io.github.glandais.api.service.ElevationGateway
import io.github.glandais.elevation.ElevationFunctions
import io.github.glandais.elevation.ElevationSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/** How many tile caches [ElevationGateway] keeps: each is up to ~100 MiB, and a client picks the zoom. */
class ElevationGatewayCacheTest {
    private val gateway = ElevationGateway(fetcherFor = FlatTerrariumTiles.fetcherFor)

    @Test
    fun `every zoom of a source falls back to one shared provider`() {
        val shared = gateway.provider(ElevationSource.MAPTERHORN, null)
        for (zoom in listOf(null, 13, 14)) {
            assertSame(shared, gateway.provider(ElevationSource.IGN_LIDAR_HD, zoom).fallback, "zoom $zoom")
        }
    }

    @Test
    fun `a client walking the zooms does not pile up providers`() {
        val source = ElevationSource.MAPTERHORN
        val default = gateway.provider(source, null)
        val others = (ElevationFunctions.MIN_ZOOM_LEVEL..ElevationFunctions.MAX_ZOOM_LEVEL).filter { it != source.defaultZoomLevel }
        val first = gateway.provider(source, others.first())
        assertSame(first, gateway.provider(source, others.first()), "a zoom in use keeps its cache")
        others.forEach { gateway.provider(source, it) }
        assertNotSame(first, gateway.provider(source, others.first()), "the oldest zoom was released")
        assertSame(default, gateway.provider(source, null), "the default zoom is never released")
    }

    @Test
    fun `the configured cache size reaches every tier`() {
        val ign = ElevationGateway(cacheSize = 7, fetcherFor = FlatTerrariumTiles.fetcherFor).provider(ElevationSource.IGN_LIDAR_HD, null)
        assertEquals(listOf(7, 7, 7), listOf(ign, ign.fallback, ign.surfaceModel).map { it?.config?.cacheSize })
    }

    @Test
    fun `IGN keeps its surface model at its own zoom only`() {
        assertNotNull(gateway.provider(ElevationSource.IGN_LIDAR_HD, null).surfaceModel)
        assertNull(gateway.provider(ElevationSource.IGN_LIDAR_HD, 14).surfaceModel)
    }
}
