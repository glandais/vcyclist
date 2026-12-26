package io.github.glandais.codegen.ts

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The JavaScript snippets of the README and the guides import what the npm packages export.
 *
 * The root README is copied into both packages, so it *is* their npm page. It kept telling readers
 * that named imports do not work, and to unwrap `io.github.glandais.engine` by hand, long after the
 * generated `index.mjs` / `index.cjs` had made the opposite true: its quick start died on a
 * `TypeError` at the second line (audit AB13).
 *
 * This checks names, not behaviour — it does not run the snippets. `TsFacadeTest` ties the committed
 * `index.*` read here to the Kotlin façades.
 */
class JsSnippetTest {
    private val root =
        generateSequence(File(".").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: fail("no repository root above ${File(".").absolutePath}")

    private data class Snippet(
        val document: String,
        val code: String,
    )

    private data class NamedImport(
        val document: String,
        val module: String,
        val name: String,
        val isType: Boolean,
    )

    private val snippets: List<Snippet> =
        (listOf(File(root, "README.md")) + File(root, "docs/guides").listFiles { f -> f.extension == "md" }!!.sorted())
            .flatMap { file ->
                Regex("""^```(?:js|ts)\n(.*?)^```""", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL))
                    .findAll(file.readText())
                    .map { Snippet(file.name, it.groupValues[1]) }
            }

    private val namedImports: List<NamedImport> =
        snippets.flatMap { snippet ->
            listOf(
                Regex("""import\s*\{([^}]*)\}\s*from\s*'@glandais/vcyclist-(\w+)'"""),
                Regex("""const\s*\{([^}]*)\}\s*=\s*require\('@glandais/vcyclist-(\w+)'\)"""),
            ).flatMap { regex -> regex.findAll(snippet.code) }
                .flatMap { match ->
                    match.groupValues[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { spec ->
                        NamedImport(
                            document = snippet.document,
                            module = match.groupValues[2],
                            name = spec.removePrefix("type ").substringBefore(" as ").trim(),
                            isType = spec.startsWith("type "),
                        )
                    }
                }
        }

    private fun exportsOf(module: String): Set<String> =
        Regex("""^export const (\w+)""", RegexOption.MULTILINE)
            .findAll(File(root, "$module/src/jsMain/typescript/index.mjs").readText())
            .map { it.groupValues[1] }
            .toSet()

    private fun typesOf(module: String): Set<String> =
        Regex("""^export (?:interface|type) (\w+)""", RegexOption.MULTILINE)
            .findAll(File(root, "$module/src/jsMain/typescript/index.d.ts").readText())
            .map { it.groupValues[1] }
            .toSet()

    /** Without it, a broken regex makes the two assertions below trivially true. */
    @Test
    fun `the extractors find the snippets and the exports`() {
        assertTrue(snippets.size >= 14, "only ${snippets.size} js/ts snippets found")
        assertTrue(namedImports.size >= 20, "only ${namedImports.size} named imports found")
        assertTrue(namedImports.any { it.document == "README.md" }, "the README quick start has no named import")
        assertTrue(exportsOf("engine").size >= 30, "only ${exportsOf("engine").size} engine exports found")
        assertTrue(exportsOf("elevation").size >= 3, "only ${exportsOf("elevation").size} elevation exports found")
        assertTrue(typesOf("engine").size >= 10, "only ${typesOf("engine").size} engine types found")
    }

    @Test
    fun `every name a snippet imports is exported`() {
        val unknown = namedImports.filter { it.name !in if (it.isType) typesOf(it.module) else exportsOf(it.module) }
        assertEquals(emptyList(), unknown, "these documented imports are undefined in the published package")
    }

    @Test
    fun `no snippet unwraps the Kotlin namespace the package already unwraps`() {
        val unwrapping = snippets.filter { "io.github.glandais" in it.code }
        assertEquals(emptyList(), unwrapping, "`index.mjs` and `index.cjs` export flat names, there is no `io`")
    }
}
