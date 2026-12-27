package io.github.glandais.engine.path

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Pins the field count **quoted in prose** against [PointField.COUNT].
 *
 * Three documents stated three different numbers (39, 38 and 36) while the enum held 43, because
 * nothing connected the sentence to the code. It has since caught two rephrasings that
 * silently removed the claim: `CLAUDE.md` in 529e782, and `README.md` when the module table moved
 * to `CONTRIBUTING.md`. Adding a field is a documented, four-step operation (see `CLAUDE.md`) and
 * this is the step no reviewer can be relied upon to perform.
 *
 * Everything it reads **is** a declared input of `jvmTest` (`gpx/build.gradle.kts`), so a
 * prose-only edit re-runs this task. That was not always true: the 529e782 breakage sat unnoticed
 * for two commits because the task went `UP-TO-DATE` on exactly the change it watches. Any
 * source-text test needs the same declaration, or it is worth nothing between clean builds.
 *
 * JVM-only by necessity : reading the repository from a test is not portable. The test locates the
 * repository root by walking up to `settings.gradle.kts`, and fails if it cannot.
 */
class DocumentedFieldCountTest {
    /** `(file, regex)` — every prose mention of the field count, one per document. */
    private val claims =
        listOf(
            "CLAUDE.md" to Regex("""stores (\d+) fields as flat `DoubleArray`s"""),
            // Moved out of README.md with the module table when the README became user-facing.
            "CONTRIBUTING.md" to Regex("""`?Path`? model \((\d+) fields × `DoubleArray`\)"""),
            "demo/README.md" to Regex("""zoom, crosshair, all (\d+) fields"""),
            "docs/guides/using-from-javascript.md" to Regex("""the (\d+)-field catalog"""),
        )

    @Test
    fun documented_field_counts_match_PointField_COUNT() {
        val root = repositoryRoot()

        for ((path, regex) in claims) {
            val file = File(root, path)
            assertTrue(file.exists(), "$path is missing — update this test if the file moved")
            val match =
                regex.find(file.readText())
                    ?: error("$path no longer states the field count in the form /${regex.pattern}/")
            assertEquals(
                PointField.COUNT,
                match.groupValues[1].toInt(),
                "$path says ${match.groupValues[1]} fields, PointField.COUNT is ${PointField.COUNT}",
            )
        }
    }

    /**
     * The guides and the KDoc, scanned whole rather than claim by claim: they said 36, 38 and 43 at
     * once while the enum held 44, and the JS façade's KDoc is published in `index.d.ts` (audit
     * AB68). The cheapest way to pass is to write "every field" and no number.
     */
    private val countPhrasings =
        listOf(
            Regex("""(\d+)-(?:field|entry) (?:default|catalog|list|\W{0,2}PointField)"""),
            Regex("""(\d+) \W{0,2}PointField"""),
            Regex("""\b(?:all|the|to) (\d+) field"""),
        )

    private fun quotedCounts(text: String): List<Int> =
        countPhrasings.flatMap { regex -> regex.findAll(text).map { it.groupValues[1].toInt() } }

    @Test
    fun the_phrasings_that_drifted_are_recognised() {
        val drifted =
            listOf(
                "the 43-entry list",
                "the 43-entry [PointField] catalog",
                "The 43-entry `PointField` catalog",
                "order (the 43-field default)",
                "(all 43 [PointField]s, one row per point)",
                "writes all 43 `PointField`s",
                "among the 43 fields",
                "repeating up to 43 field names",
            )
        for (phrase in drifted) {
            assertTrue(43 in quotedCounts(phrase), "not recognised: $phrase")
        }
    }

    @Test
    fun guides_and_kdoc_quote_no_stale_field_count() {
        val root = repositoryRoot()
        val guides = File(root, "docs/guides").walk().filter { it.extension == "md" }.toList()
        val sources =
            SCANNED_MODULES.flatMap { module ->
                File(root, "$module/src").walk().filter { it.extension == "kt" && "Main/" in it.invariantSeparatorsPath }.toList()
            }
        assertTrue(guides.size >= 8, "only ${guides.size} guides found")
        assertTrue(sources.size >= 100, "only ${sources.size} sources found")

        val stale =
            (guides + sources).flatMap { file ->
                quotedCounts(file.readText()).filter { it != PointField.COUNT }.map { "${file.relativeTo(root)}: $it" }
            }
        assertEquals(emptyList(), stale, "PointField.COUNT is ${PointField.COUNT}")
    }

    private fun repositoryRoot(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile
        }
        fail("no repository root above ${File(".").absolutePath}")
    }

    private companion object {
        val SCANNED_MODULES = listOf("gpx", "elevation", "engine", "fit")
    }
}
