package io.github.glandais.engine.gpx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** What real, slightly wrong GPX files must give: a usable document, or a refusal that says why. */
class GpxRealWorldFilesTest {
    private fun gpx(
        body: String,
        rootAttributes: String = "",
        prolog: String = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
    ) = "$prolog<gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\"$rootAttributes>$body</gpx>"

    private fun point(
        inner: String = "",
        lat: String = "45.0",
        lon: String = "6.0",
    ) = gpx("<trk><trkseg><trkpt lat=\"$lat\" lon=\"$lon\">$inner</trkpt></trkseg></trk>")

    private fun parsePoint(xml: String): GpxTrackPoint =
        GpxParser
            .parse(xml)
            .tracks
            .single()
            .points
            .single()

    // --- <time> -------------------------------------------------------------------------

    @Test
    fun timeWithoutZoneIsUtc() {
        val tenOClock = 1_714_557_600_000L
        for (text in listOf(
            "2024-05-01T10:00:00Z",
            "2024-05-01T10:00:00",
            "2024-05-01 10:00:00",
            "2024-05-01T10:00",
            "2024-05-01T10:00Z",
            "2024-05-01T12:00:00+0200",
            "2024-05-01T12:00:00+02:00",
            "2024-05-01T10:00:00.0000000000Z",
        )) {
            assertEquals(tenOClock, parsePoint(point("<time>$text</time>")).timeEpochMs, text)
        }
        assertEquals(tenOClock + 250, parsePoint(point("<time>2024-05-01T10:00:00.25</time>")).timeEpochMs)
    }

    @Test
    fun timeThatIsNotADateStaysAbsent() {
        for (text in listOf("yesterday", "2024-05-01", "2024-13-01T10:00:00", "10:00:00", "2024-05-01T10:00:00+2")) {
            assertNull(parsePoint(point("<time>$text</time>")).timeEpochMs, text)
        }
    }

    // --- DOCTYPE ------------------------------------------------------------------------

    @Test
    fun doctypeWithAnInternalSubsetIsRefused() {
        val prolog = "<?xml version=\"1.0\"?><!-- c --><!DOCTYPE gpx [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;\">]>"
        val xml = gpx("<metadata><name>&b;</name></metadata>", prolog = prolog)
        for (repair in listOf(true, false)) {
            val e = assertFailsWith<IllegalArgumentException> { GpxParser.parse(xml, repairOnFailure = repair) }
            assertTrue("DOCTYPE" in e.message.orEmpty(), "message: ${e.message}")
        }
    }

    @Test
    fun doctypeThatDeclaresNothingIsAccepted() {
        val prolog = "<?xml version=\"1.0\"?><!DOCTYPE gpx>"
        assertEquals("a", GpxParser.parse(gpx("<metadata><name>a</name></metadata>", prolog = prolog)).name)
    }

    @Test
    fun doctypeInsideTextIsText() {
        val xml = gpx("<metadata><name><![CDATA[<!DOCTYPE gpx [x]>]]></name></metadata>")
        assertEquals("<!DOCTYPE gpx [x]>", GpxParser.parse(xml).name)
    }

    // --- coordinates and sensors --------------------------------------------------------

    @Test
    fun impossibleCoordinatesAreRefused() {
        for ((lat, lon) in listOf("NaN" to "6", "45" to "NaN", "Infinity" to "6", "90.1" to "6", "-91" to "6", "45" to "999")) {
            assertFailsWith<IllegalArgumentException>("$lat $lon") { GpxParser.parse(point(lat = lat, lon = lon)) }
            assertFailsWith<IllegalArgumentException>("wpt $lat $lon") {
                GpxParser.parse(gpx("<wpt lat=\"$lat\" lon=\"$lon\"/>"))
            }
        }
        for ((lat, lon) in listOf("90" to "180", "-90" to "-180")) {
            assertEquals(lon.toDouble(), parsePoint(point(lat = lat, lon = lon)).longitudeDeg)
        }
    }

    /** Planners draw a route across the antimeridian with longitudes that run past 180. */
    @Test
    fun longitudePastTheAntimeridianIsFolded() {
        assertEquals(-179.0, parsePoint(point(lon = "181")).longitudeDeg, 1e-12)
        assertEquals(179.0, parsePoint(point(lon = "-181")).longitudeDeg, 1e-12)
    }

    @Test
    fun nonFiniteValuesAreAbsent() {
        val p =
            parsePoint(
                point(
                    "<ele>NaN</ele><extensions><power>Infinity</power><hr>NaN</hr><cad>NaN</cad>" +
                        "<atemp>NaN</atemp><roadwidth>NaN</roadwidth></extensions>",
                ),
            )
        assertNull(p.elevationM)
        assertNull(p.powerW)
        assertNull(p.heartRate)
        assertNull(p.cadence)
        assertNull(p.temperatureC)
        assertNull(p.roadWidthM)
    }

    @Test
    fun writerOmitsNonFiniteValues() {
        val p = GpxTrackPoint(45.0, 6.0, elevationM = Double.NaN, temperatureC = Double.NaN, powerW = Double.POSITIVE_INFINITY)
        val wpt = GpxWaypoint(45.0, 6.0, elevationM = Double.NaN)
        val xml = GpxWriter.write(GpxDocument(tracks = listOf(GpxTrack(points = listOf(p))), waypoints = listOf(wpt)))
        for (bad in listOf("NaN", "Infinity", "<ele", "<extensions")) assertTrue(bad !in xml, "$bad in $xml")
    }

    // --- names --------------------------------------------------------------------------

    @Test
    fun writerDropsCharactersXmlForbids() {
        val clef = "𝄞"
        for (bad in listOf(0x0, 0x1, 0x1F, 0xFFFE, 0xD834, 0xDD1E)) {
            val name = "a" + Char(bad) + "b" + clef
            val doc = GpxDocument(name = name, tracks = emptyList(), waypoints = listOf(GpxWaypoint(1.0, 2.0, name = name)))
            val read = GpxParser.parse(GpxWriter.write(doc), repairOnFailure = false)
            assertEquals("ab$clef", read.name, bad.toString(16))
            assertEquals("ab$clef", read.waypoints.single().name, bad.toString(16))
        }
    }

    // --- undeclared prefixes ------------------------------------------------------------

    @Test
    fun undeclaredPrefixIsRepaired() {
        val tpx = "<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>120</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>"
        assertEquals(120, parsePoint(point(tpx)).heartRate)
        assertEquals(120, parsePoint(point("<extensions><ns3:hr>120</ns3:hr></extensions>")).heartRate)
        // On an attribute of the root itself.
        val xsi = gpx("<metadata><name>a</name></metadata>", rootAttributes = " xsi:schemaLocation=\"a b\"")
        assertEquals("a", GpxParser.parse(xsi).name)
    }

    @Test
    fun prefixRepairOnlyAddsWhatIsMissing() {
        val local = gpx("<extensions><p:a xmlns:p=\"urn:p\" p:k='1 > 0'><p:b/></p:a><!-- <q:x> --></extensions>")
        assertEquals(local, GpxXmlRepair.repair(local), "a prefix declared where it is used is not missing")

        // Declared by the first <p:a> only: the second one is out of its scope.
        val broken = gpx("<extensions><p:a xmlns:p=\"urn:p\"/><p:a/><q:b/></extensions>")
        val result = GpxXmlRepair.repairVerbose(broken)
        assertEquals(1, result.repairs.size, result.repairs.toString())
        assertTrue("p, q" in result.repairs.single(), result.repairs.single())
        assertEquals(result.xml, GpxXmlRepair.repair(result.xml), "idempotent")
        GpxParser.parse(result.xml, repairOnFailure = false)
    }

    // --- hostile input ------------------------------------------------------------------
    //
    // Both scans run on what a stranger uploads. They were quadratic: minutes for a few megabytes.

    @Test
    fun prefixRepairIsLinearInTheNestingDepth() {
        val depth = 100_000
        val xml = "<gpx>" + "<p:a>".repeat(depth) + "</p:a>".repeat(depth) + "</gpx>"
        val start = TimeSource.Monotonic.markNow()
        assertEquals(1, GpxXmlRepair.repairVerbose(xml).repairs.size)
        assertTrue(start.elapsedNow() < HOSTILE_LIMIT, "took ${start.elapsedNow()}")
    }

    @Test
    fun prefixRepairIsLinearInTheNumberOfAttributes() {
        val xml = "<gpx" + " p:a=''".repeat(100_000) + "/>"
        val start = TimeSource.Monotonic.markNow()
        assertEquals(1, GpxXmlRepair.repairVerbose(xml).repairs.size)
        assertTrue(start.elapsedNow() < HOSTILE_LIMIT, "took ${start.elapsedNow()}")
    }

    @Test
    fun unterminatedDoctypesAreRefusedAtOnce() {
        val start = TimeSource.Monotonic.markNow()
        assertTrue(GpxXmlRepair.hasInternalDtdSubset("<!DOCTYPE gpx ".repeat(100_000)))
        assertTrue(start.elapsedNow() < HOSTILE_LIMIT, "took ${start.elapsedNow()}")
    }

    // --- highway ------------------------------------------------------------------------

    @Test
    fun highwaySurvivesAWriterRoundTrip() {
        val doc = GpxParser.parse(point("<extensions><highway>secondary</highway></extensions>"))
        val xml = GpxWriter.write(doc)
        val read = GpxParser.parse(xml)
        assertEquals("secondary", read.tracks[0].points[0].highway)
        assertEquals(6.0, read.firstTrackAsPath().roadWidth(0))
        assertTrue("highway" !in GpxWriter.write(doc, writeExtensions = false))
    }

    private companion object {
        val HOSTILE_LIMIT = 2.seconds
    }
}
