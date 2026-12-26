package io.github.glandais.cli.command

import io.github.glandais.cli.ExitCodes
import io.github.glandais.cli.RootCommand
import io.github.glandais.engine.gpx.GpxParser
import io.github.glandais.engine.gpx.tracksAsPaths
import io.github.glandais.map.ElevationSampler
import io.github.glandais.map.SrtmMapProducer
import picocli.CommandLine
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `export` argument handling and the outputs that need no network.
 *
 * `--map` and `--elevation-map` both download (tiles and DEM respectively), so only their
 * argument validation — and `--map`'s behaviour when every tile fails, against a refused loopback
 * port — is covered here; actually rendering them is exercised by `:map`'s own tests and by the
 * gated integration tests there.
 */
class ExportCommandTest {
    private val work: File =
        File.createTempFile("vcyclist-cli-export", "").let {
            it.delete()
            it.mkdirs()
            it
        }

    @AfterTest
    fun cleanup() {
        work.deleteRecursively()
    }

    private fun gpxFixture(name: String = "sample.gpx"): File {
        val file = File(work, name)
        file.writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
  <trk><trkseg>
    <trkpt lat="46.5000" lon="10.4000"><ele>1000</ele></trkpt>
    <trkpt lat="46.5090" lon="10.4000"><ele>1050</ele></trkpt>
    <trkpt lat="46.5180" lon="10.4000"><ele>1100</ele></trkpt>
  </trkseg></trk>
</gpx>
""",
        )
        return file
    }

    private class Run(
        val code: Int,
        val out: String,
        val err: String,
    )

    private fun run(vararg args: String): Run {
        val out = StringWriter()
        val err = StringWriter()
        val code =
            CommandLine(RootCommand())
                .setOut(PrintWriter(out, true))
                .setErr(PrintWriter(err, true))
                .execute(*args)
        return Run(code, out.toString(), err.toString())
    }

    @Test
    fun `case 11 — map without tile-url is refused, and the message explains why`() {
        val result = run("export", gpxFixture().path, "--map", File(work, "m.png").path)
        assertEquals(ExitCodes.USAGE, result.code)
        assertContains(result.err, "--tile-url")
        // Not just "missing argument" — the user should learn there is deliberately no default.
        assertContains(result.err, "usage policy")
    }

    @Test
    fun `case 12 — csv and json export without touching the network`() {
        val csv = File(work, "out.csv")
        val json = File(work, "out.json")
        val result = run("export", gpxFixture().path, "--csv", csv.path, "--json", json.path)

        assertEquals(0, result.code, result.err)
        assertTrue(csv.isFile && csv.length() > 0, "no CSV written")
        assertTrue(json.isFile && json.length() > 0, "no JSON written")
        assertEquals(4, csv.readLines().filter { it.isNotBlank() }.size, "header plus three points")
    }

    @Test
    fun `case 13 — fit export requires a start time and is written when given one`() {
        val fit = File(work, "out.fit")
        assertEquals(ExitCodes.USAGE, run("export", gpxFixture().path, "--fit", fit.path).code)

        val ok = run("export", gpxFixture().path, "--fit", fit.path, "--start-time", "2026-08-01T08:00:00Z")
        assertEquals(0, ok.code, ok.err)
        assertEquals(".FIT", fit.readBytes().copyOfRange(8, 12).decodeToString())
    }

    @Test
    fun `case 14 — asking for nothing is a usage error, not a silent success`() {
        val result = run("export", gpxFixture().path)
        assertEquals(ExitCodes.USAGE, result.code)
        assertContains(result.err, "Nothing to export")
    }

    @Test
    fun `case 15 — a missing input exits with NO_INPUT`() {
        val result = run("export", File(work, "absent.gpx").path, "--csv", File(work, "o.csv").path)
        assertEquals(ExitCodes.NO_INPUT, result.code)
    }

    @Test
    fun `case 16 — batch mode names outputs after their inputs and survives a bad file`() {
        gpxFixture("a.gpx")
        gpxFixture("b.gpx")
        File(work, "broken.gpx").writeText("definitely not xml")
        val outDir = File(work, "csvs")

        val result =
            run(
                "export",
                File(work, "a.gpx").path,
                File(work, "b.gpx").path,
                File(work, "broken.gpx").path,
                "--csv",
                outDir.path,
            )
        assertEquals(ExitCodes.RUNTIME, result.code)
        assertTrue(File(outDir, "a.csv").isFile, "a.csv missing")
        assertTrue(File(outDir, "b.csv").isFile, "b.csv missing")
        assertContains(result.err, "1 of 3 file(s) failed")
    }

    @Test
    fun `case 17 — quiet suppresses output on success`() {
        val result = run("export", gpxFixture().path, "--csv", File(work, "q.csv").path, "--quiet")
        assertEquals(0, result.code)
        assertEquals("", result.out.trim())
    }

    @Test
    fun `case 21 — missing map tiles are reported on stderr, even under quiet`() {
        // Port 1 on loopback refuses the connection at once: every tile fails, with no network.
        val png = File(work, "m.png")
        val result =
            run(
                "export",
                gpxFixture().path,
                "--map",
                png.path,
                "--tile-url",
                "http://127.0.0.1:1/{z}/{x}/{y}.png",
                "--cache",
                File(work, "cache").path,
                "--max-size",
                "256",
                "--quiet",
            )
        // Best effort: the map is still written and the export still succeeds...
        assertEquals(0, result.code, result.err)
        assertTrue(png.isFile && png.length() > 0, "no PNG written")
        // ...but not silently.
        assertContains(result.err, "warning:")
        assertContains(result.err, "could not be fetched")
        assertContains(result.err, png.path)
    }

    @Test
    fun `case 22 — a complete map produces no warning`() {
        assertEquals(null, missingTilesWarning(0, 4, File("m.png")))
        assertContains(missingTilesWarning(3, 4, File("m.png"))!!, "3 of 4 map tile(s)")
    }

    @Test
    fun `case 18 — the elevation map renders from an injected sampler, no network`() {
        // Exercises the same rendering path the CLI uses, minus the DEM download, so the wiring
        // is covered without a network dependency.
        val png = File(work, "relief.png")
        val paths = GpxParser.parse(gpxFixture().readText()).tracksAsPaths()
        SrtmMapProducer(
            ElevationSampler { points -> DoubleArray(points.size) { 1000.0 + points[it].latitude * 100 } },
        ).createSrtmMap(png, paths, maxSize = 128)

        assertTrue(png.isFile && png.length() > 0, "no PNG written")
        val image = ImageIO.read(png)
        assertTrue(maxOf(image.width, image.height) <= 128, "maxSize not respected: ${image.width}x${image.height}")
    }

    @Test
    fun `case 19 — export --no-extensions rewrites the GPX without extensions`() {
        val input = gpxFixture()
        val output = File(work, "bare.gpx")
        assertEquals(0, run("export", input.path, "--gpx", output.path, "--no-extensions").code)

        val xml = output.readText()
        assertTrue(!xml.contains("<extensions>"), xml)
        assertTrue(!xml.contains("gpxtpx"), xml)
        assertTrue(xml.contains("<trkpt"), xml)
    }

    @Test
    fun `case 20 — export writes one CSV per track too`() {
        val input = File(work, "two.gpx")
        input.writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
  <trk><name>one</name><trkseg>
    <trkpt lat="46.5000" lon="10.4000"><ele>1000</ele></trkpt>
    <trkpt lat="46.5090" lon="10.4000"><ele>1050</ele></trkpt>
  </trkseg></trk>
  <trk><name>two</name><trkseg>
    <trkpt lat="45.0000" lon="6.0000"><ele>500</ele></trkpt>
    <trkpt lat="45.0090" lon="6.0000"><ele>540</ele></trkpt>
  </trkseg></trk>
</gpx>
""",
        )

        assertEquals(0, run("export", input.path, "--csv", File(work, "out.csv").path).code)

        assertTrue(File(work, "out-1.csv").isFile)
        assertTrue(File(work, "out-2.csv").isFile)
    }

    /** Record timestamps of a FIT file, read off the wire: the SDK is not on this classpath. */
    private fun fitTimestamps(file: File): List<Long> {
        val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var p = b.get(0).toInt() and 0xFF
        val end = p + b.getInt(4)
        val global = IntArray(16)
        val fields = Array(16) { emptyList<Pair<Int, Int>>() }
        val out = mutableListOf<Long>()
        while (p < end) {
            val header = b.get(p++).toInt()
            val local = header and 0x0F
            if (header and 0x40 != 0) {
                b.order(if (b.get(p + 1).toInt() == 0) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
                global[local] = b.getShort(p + 2).toInt()
                val count = b.get(p + 4).toInt() and 0xFF
                val first = p + 5
                fields[local] = List(count) { (b.get(first + 3 * it).toInt() and 0xFF) to (b.get(first + 3 * it + 1).toInt() and 0xFF) }
                p = first + 3 * count
            } else {
                for ((number, size) in fields[local]) {
                    if (global[local] == 20 && number == 253) out += b.getInt(p).toLong() and 0xFFFFFFFFL
                    p += size
                }
            }
        }
        return out
    }

    @Test
    fun `a route without a clock gets one in the FIT, and says so`() {
        val fit = File(work, "route.fit")
        val result = run("export", gpxFixture().path, "--fit", fit.path, "--start-time", "2026-08-01T08:00:00Z", "--quiet")
        assertEquals(0, result.code, result.err)
        val times = fitTimestamps(fit)
        assertEquals(3, times.size)
        assertTrue(times.zipWithNext().all { (a, b) -> b > a }, "every record at the same instant: $times")
        assertContains(result.err, "25 km/h")
    }

    @Test
    fun `a start time FIT cannot date is a usage error`() {
        val fit = File(work, "old.fit")
        val result = run("export", gpxFixture().path, "--fit", fit.path, "--start-time", "1970-01-01T00:00:00Z")
        assertEquals(ExitCodes.USAGE, result.code)
        assertContains(result.err, "1998")
        assertTrue(!fit.exists())
    }

    @Test
    fun `an ISO-8859-1 file keeps its accents`() {
        val input = File(work, "latin1.gpx")
        input.writeBytes(
            (
                "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
                    "<wpt lat=\"45\" lon=\"6\"><name>Col d'Èze été</name></wpt>" +
                    "<trk><trkseg><trkpt lat=\"45\" lon=\"6\"/><trkpt lat=\"45.001\" lon=\"6\"/></trkseg></trk></gpx>"
            ).toByteArray(Charsets.ISO_8859_1),
        )
        val output = File(work, "utf8.gpx")
        assertEquals(0, run("export", input.path, "--gpx", output.path).code)
        assertContains(output.readText(), "Col d'Èze été")
    }
}
