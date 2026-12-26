package io.github.glandais.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [ApiConfig]: what a server refuses to start with. */
class ApiConfigTest {
    private fun fromEnv(vararg env: Pair<String, String>): ApiConfig =
        ApiConfig.fromEnvironment(emptyArray(), env.associate { (k, v) -> ApiConfig.ENV_PREFIX + k to v })

    @Test
    fun `a malformed tile template fails at startup without quoting it`() {
        val malformed =
            listOf(
                "https://tiles.test/{z}/{x}/{y}{r}.png?apikey=SECRETKEY",
                "https://tiles.test/{z}/{x}.png?apikey=SECRETKEY",
                "tiles.test/{z}/{x}/{y}.png?apikey=SECRETKEY",
                "file:///tiles/{z}/{x}/{y}.png?apikey=SECRETKEY",
                "https://tiles.test/{z}/{x}/{y}.png?apikey=SECRET KEY",
            )
        for (template in malformed) {
            val failure = assertFailsWith<IllegalArgumentException>(template) { fromEnv("MAP_TILE_URL" to template) }
            assertTrue("SECRET" !in failure.message.orEmpty(), "the message carries the key: ${failure.message}")
        }
    }

    @Test
    fun `the bounds on quadratic options are read, and never below the engine's defaults`() {
        assertEquals(5_000, fromEnv("MAX_CLIMB_ANALYSIS_POINTS" to "5000").maxClimbAnalysisPoints)
        assertEquals(300.0, fromEnv("MAX_ELEVATION_SMOOTH_WINDOW_M" to "300").maxElevationSmoothWindowM)
        assertFailsWith<IllegalArgumentException> { fromEnv("MAX_CLIMB_ANALYSIS_POINTS" to "2999") }
        assertFailsWith<IllegalArgumentException> { fromEnv("MAX_ELEVATION_SMOOTH_WINDOW_M" to "149") }
        assertFailsWith<IllegalArgumentException> { fromEnv("MAX_ELEVATION_SMOOTH_WINDOW_M" to "NaN") }
    }

    @Test
    fun `the DEM cache size is read`() {
        assertEquals(20, fromEnv("DEM_CACHE_TILES" to "20").demCacheTiles)
        assertFailsWith<IllegalArgumentException> { fromEnv("DEM_CACHE_TILES" to "0") }
    }

    @Test
    fun `the usual tile templates are accepted`() {
        val templates =
            listOf(
                "https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png",
                "http://localhost:8080/styles/colorful/256/{z}/{x}/{y}.png",
                "https://tiles.example.com/dark/{z}/{x}/{y}@2x.png?key=abc",
                "https://tiles.example.com/wmts?layer=a&z={z}&x={x}&y={y}",
            )
        for (template in templates) assertEquals(template, fromEnv("MAP_TILE_URL" to template).mapTileUrlTemplate)
    }
}
