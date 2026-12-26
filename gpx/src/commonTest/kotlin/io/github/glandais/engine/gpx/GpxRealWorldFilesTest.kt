package io.github.glandais.engine.gpx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
}
