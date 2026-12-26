package io.github.glandais.cli.command

import io.github.glandais.cli.ExitCodes
import io.github.glandais.cli.RootCommand
import picocli.CommandLine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a script relies on, for both subcommands: the documented exit codes, no output lost, and no
 * option or input dropped in silence (audit AB29 to AB32, AB66).
 */
class CliContractTest {
    private val work: File =
        File.createTempFile("vcyclist-cli-contract", "").let {
            it.delete()
            it.mkdirs()
            it
        }

    @AfterTest
    fun cleanup() {
        work.deleteRecursively()
    }

    private val track =
        """<trk><trkseg>
    <trkpt lat="46.5000" lon="10.4000"><ele>1000</ele></trkpt>
    <trkpt lat="46.5090" lon="10.4000"><ele>1050</ele></trkpt>
    <trkpt lat="46.5180" lon="10.4000"><ele>1100</ele></trkpt>
  </trkseg></trk>"""

    private fun gpx(
        name: String,
        tracks: Int = 1,
    ): File {
        val file = File(work, name)
        file.parentFile.mkdirs()
        file.writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">${track.repeat(tracks)}</gpx>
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

    // ---- AB29: outputs that would overwrite each other -----------------------

    @Test
    fun `two inputs of the same name are refused before anything is written`() {
        val a = gpx("a/ride.gpx")
        val b = gpx("b/ride.gpx")
        val target = File(work, "multi")

        for (command in listOf("enhance", "export")) {
            val result = run(command, a.path, b.path, "--gpx", target.path)

            assertEquals(ExitCodes.USAGE, result.code, "$command: ${result.err}")
            assertContains(result.err, a.path)
            assertContains(result.err, b.path)
            assertFalse(target.exists(), "$command wrote something")
        }
    }

    @Test
    fun `two formats aimed at the same file are refused`() {
        val same = File(work, "same.out")
        val result = run("export", gpx("ride.gpx").path, "--csv", same.path, "--json", same.path)

        assertEquals(ExitCodes.USAGE, result.code, result.err)
        assertContains(result.err, "--csv")
        assertContains(result.err, "--json")
        assertFalse(same.exists())
    }

    @Test
    fun `map and elevation map sharing a folder are refused`() {
        val maps = File(work, "maps")
        val result =
            run(
                "export",
                gpx("a.gpx").path,
                gpx("b.gpx").path,
                "--map",
                maps.path,
                "--elevation-map",
                maps.path,
                "--tile-url",
                "http://127.0.0.1:1/{z}/{x}/{y}.png",
                "--cache",
                File(work, "cache").path,
            )
        assertEquals(ExitCodes.USAGE, result.code, result.err)
        assertFalse(maps.exists())
    }

    @Test
    fun `a per-track file never overwrites another input's output`() {
        // a.gpx has two tracks, so it writes a-1.csv — the very name a-1.gpx is entitled to.
        val outDir = File(work, "csvs")
        val result = run("export", gpx("a.gpx", tracks = 2).path, gpx("a-1.gpx").path, "--csv", outDir.path)

        assertEquals(ExitCodes.RUNTIME, result.code, result.err)
        assertContains(result.err, "a-1.csv")
        assertContains(result.err, "1 of 2 file(s) failed")
    }

    @Test
    fun `the same file named twice is processed once`() {
        val input = gpx("ride.gpx")
        val target = File(work, "out.csv")
        val result = run("export", input.path, File(work, "./ride.gpx").path, "--csv", target.path)

        assertEquals(0, result.code, result.err)
        assertTrue(target.isFile)
    }

    // ---- AB30: inputs that are not processed ---------------------------------

    @Test
    fun `a missing input among valid ones fails the run but not the others`() {
        for (command in listOf("enhance", "export")) {
            val outDir = File(work, "out-$command")
            val result = run(command, gpx("good.gpx").path, File(work, "typo.gpx").path, "--csv", outDir.path, "--quiet")

            assertEquals(ExitCodes.RUNTIME, result.code, "$command: ${result.err}")
            assertContains(result.err, "typo.gpx: does not exist")
            assertContains(result.err, "1 of 2 file(s) failed")
            assertTrue(File(outDir, "good.csv").isFile, "$command did not process the valid input")
        }
    }

    @Test
    fun `a non-GPX input is reported, and one met inside a folder is not`() {
        val notes = File(work, "notes.txt").also { it.writeText("x") }
        gpx("folder/ride.gpx")
        File(work, "folder/photo.jpg").writeText("x")

        val result = run("export", File(work, "folder").path, notes.path, "--csv", File(work, "o.csv").path)

        assertEquals(0, result.code, result.err)
        assertContains(result.err, "notes.txt")
        assertFalse("photo.jpg" in result.err, result.err)
    }

    // ---- AB31: exit codes ----------------------------------------------------

    @Test
    fun `every bad argument exits 64 without a stack trace`() {
        val input = gpx("ride.gpx").path
        val bad =
            listOf(
                listOf("bogus"),
                listOf("--bogus"),
                listOf("enhance", input, "--bogus"),
                listOf("export", input, "--bogus"),
                listOf("export", input, "--csv", "x", "--max-size", "abc"),
                listOf("enhance", input, "--cyclist-weight", "abc"),
                listOf("enhance", input, "--cyclist-model", "from_data"),
                listOf("enhance", input, "--corridor", "nope"),
                listOf("enhance", input, "--elevation-gain-preset", "nope"),
                listOf("enhance", input, "--tunnel-scope", "nope"),
                listOf("enhance", input, "--elevation-smooth-window", "-1"),
                listOf("enhance", input, "--fix-elevation", "--dem-zoom", "99"),
            )
        val wrong =
            bad.mapNotNull { args ->
                val result = run(*args.toTypedArray())
                val traced = "\tat " in result.err
                if (result.code == ExitCodes.USAGE && !traced && result.err.isNotBlank()) {
                    null
                } else {
                    "${args.filter { it != input }} exited ${result.code}, stack trace: $traced"
                }
            }
        assertEquals(emptyList(), wrong)
    }

    // ---- AB32: options without effect ----------------------------------------

    @Test
    fun `the output folder option is refused, since nothing was ever written there`() {
        val input = gpx("ride.gpx").path
        for (args in listOf(arrayOf("enhance", input), arrayOf("export", input, "--csv", File(work, "x.csv").path))) {
            val result = run(*args, "-o", File(work, "out").path)

            assertEquals(ExitCodes.USAGE, result.code, result.err)
            assertContains(result.err, "--gpx")
            assertFalse("--output" in run(args[0], "--help").out)
        }
    }

    private fun map(vararg options: String): Run =
        run(
            "export",
            gpx("ride.gpx").path,
            "--map",
            File(work, "m.png").path,
            "--tile-url",
            "http://127.0.0.1:1/{z}/{x}/{y}.png",
            "--cache",
            File(work, "cache").path,
            *options,
        )

    @Test
    fun `width and height go together`() {
        for (option in listOf("--width", "--height")) {
            val result = map(option, "300")

            assertEquals(ExitCodes.USAGE, result.code, "$option: ${result.err}")
            assertContains(result.err, "--width and --height")
            assertFalse(File(work, "m.png").exists())
        }
        assertEquals(0, map("--width", "300", "--height", "200").code)
    }

    @Test
    fun `a framing option that loses is named`() {
        assertContains(map("--zoom", "10", "--width", "300", "--height", "200").err, "--zoom overrides --width and --height")

        val csvOnly = run("export", gpx("ride.gpx").path, "--csv", File(work, "x.csv").path, "--zoom", "10")
        assertEquals(0, csvOnly.code, csvOnly.err)
        assertContains(csvOnly.err, "--zoom")
    }

    @Test
    fun `replaying recorded power names the rider options it overrides`() {
        val input = gpx("ride.gpx").path
        val result = run("enhance", input, "--gpx-power", "--cyclist-power", "200", "--cyclist-pacing")
        assertContains(result.err, "--gpx-power overrides --cyclist-power, --cyclist-pacing")

        assertFalse("overrides" in run("enhance", input, "--gpx-power").err)
        assertFalse("overrides" in run("enhance", input, "--cyclist-power", "200").err)
    }

    // ---- AB66: help ----------------------------------------------------------

    @Test
    fun `help renders without a picocli warning`() {
        val original = System.err
        val captured = ByteArrayOutputStream()
        val helps =
            try {
                System.setErr(PrintStream(captured, true))
                listOf("enhance", "export").map { run(it, "--help") }
            } finally {
                System.setErr(original)
            }
        assertEquals("", captured.toString())
        assertContains(helps[0].out, "17.6% on a")
        for (help in helps) assertFalse("default: null" in help.out, help.out)
    }
}
