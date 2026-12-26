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
