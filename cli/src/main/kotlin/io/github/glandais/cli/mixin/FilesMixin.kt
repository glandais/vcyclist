package io.github.glandais.cli.mixin

import picocli.CommandLine
import java.io.File

/**
 * Input files and tile cache, shared by every subcommand.
 *
 * [collectGpxFiles] walks directories recursively and keeps only `.gpx` files. It **returns**
 * the list and reports problems to the caller rather than logging and calling `System.exit` from
 * inside a mixin — a parameter holder that can terminate the process is untestable and
 * surprising.
 */
class FilesMixin {
    /**
     * Exists only to explain itself, like `enhance --xlsx`. It was advertised as the output folder
     * and nothing ever read it: a script that passed it believed files were written there. There is
     * nothing to wire it to either, since every format already names its own file or folder.
     */
    @field:CommandLine.Option(
        names = ["-o", "--output"],
        hidden = true,
        description = ["Not supported; use --gpx, --csv, --json or --fit."],
    )
    var output: File? = null

    /** Why `-o` is refused, or `null` when it was not given. */
    fun outputRefusal(): String? =
        output?.let {
            "-o/--output is not supported: it never wrote anything. Name each output instead, for example " +
                "--gpx <file>; with several inputs each one is a folder. See cli/README.md."
        }

    @field:CommandLine.Option(
        names = ["--cache"],
        description = ["Folder for downloaded tiles and elevation data (default: \${DEFAULT-VALUE})"],
    )
    var cache: File = File(System.getProperty("user.home"), ".vcyclist/cache")

    @field:CommandLine.Parameters(
        paramLabel = "FILE",
        description = ["GPX files or folders to process"],
    )
    var input: MutableList<File> = mutableListOf()

    /**
     * Every `.gpx` under [input], recursing into folders, in a stable order.
     *
     * Non-existent paths and non-GPX files are skipped and reported through [onSkipped] so the
     * caller decides how loudly to complain.
     */
    fun collectGpxFiles(onSkipped: (File, String) -> Unit = { _, _ -> }): List<File> {
        val found = mutableListOf<File>()
        for (entry in input) {
            collect(entry, found, onSkipped)
        }
        return found
    }

    private fun collect(
        file: File,
        found: MutableList<File>,
        onSkipped: (File, String) -> Unit,
    ) {
        when {
            !file.exists() -> onSkipped(file, "does not exist")
            file.isFile ->
                if (file.name.lowercase().endsWith(".gpx")) {
                    found.add(file)
                } else {
                    onSkipped(file, "is not a GPX file")
                }
            file.isDirectory ->
                // Sorted so a directory of files processes in a predictable order, which the
                // reference does not guarantee — `listFiles` order is filesystem-dependent.
                file.listFiles()?.sortedBy { it.name }?.forEach { collect(it, found, onSkipped) }
        }
    }
}
