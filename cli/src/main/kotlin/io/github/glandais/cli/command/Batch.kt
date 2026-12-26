package io.github.glandais.cli.command

import io.github.glandais.cli.mixin.FilesMixin
import java.io.File
import java.io.PrintWriter

/**
 * The inputs of one run: [files] to process, and the paths the user typed that do not exist.
 *
 * [missing] counts as inputs that failed, so a typo in a batch exits non-zero like any other file
 * that could not be processed, and does not turn a folder target into a file one.
 */
internal class BatchInputs(
    val files: List<File>,
    val missing: List<File>,
) {
    val count: Int get() = files.size + missing.size

    /** Failures known before any processing, in the format the commands list them. */
    fun failures(): MutableList<String> = missing.mapTo(mutableListOf()) { "${it.path}: does not exist" }
}

/**
 * Expand the inputs, or explain on [err] why there is nothing to do and return `null`.
 *
 * A path the user *typed* and that is not a GPX file is a warning, even under `--quiet`; one met
 * while walking a folder is not worth a line, unless the folder held nothing else. A file reached
 * twice (`a.gpx .`) is processed once.
 */
internal fun FilesMixin.batchInputs(err: PrintWriter): BatchInputs? {
    val skipped = mutableListOf<Pair<File, String>>()
    val files = collectGpxFiles { file, why -> skipped.add(file to why) }.distinctBy { it.canonicalFile }
    if (files.isEmpty()) {
        err.println("No GPX file to process.")
        skipped.forEach { (file, why) -> err.println("  skipped: ${file.path} $why") }
        return null
    }
    val (missing, ignored) = skipped.filter { (file, _) -> file in input }.partition { (file, _) -> !file.exists() }
    ignored.forEach { (file, why) -> err.println("warning: skipped ${file.path}: it $why") }
    return BatchInputs(files, missing.map { it.first })
}

/** One requested output: the option that asked for it, its value, and the extension it writes. */
internal class OutputRequest(
    val option: String,
    val target: File?,
    val extension: String,
)

/**
 * The outputs that would overwrite one another, one line per contested file; empty when each has
 * its own. Checked before anything is processed, since the loser is gone by the time it shows.
 */
internal fun outputCollisions(
    inputs: BatchInputs,
    requests: List<OutputRequest>,
): List<String> =
    inputs.files
        .flatMap { input ->
            val naming = OutputNaming(input, inputs.count)
            requests.mapNotNull { r -> r.target?.let { naming.fileFor(it, r.extension) to "${input.path} (${r.option})" } }
        }.groupBy({ it.first.outputKey() }, { it })
        .values
        .filter { it.size > 1 }
        .map { claims -> "${claims.first().first.path}: ${claims.joinToString(", ") { it.second }}" }

/** Print [collisions] on [err]. */
internal fun reportCollisions(
    collisions: List<String>,
    err: PrintWriter,
) {
    err.println("Several outputs would overwrite each other, so nothing was written:")
    collisions.forEach { err.println("  $it") }
    err.println("Give each output option its own target, and process inputs of the same name in separate runs.")
}

/**
 * The files a run has written so far. [outputCollisions] cannot see the per-track names, which
 * depend on the contents of each file: a two-track `a.gpx` writes `a-1.csv`, and so does `a-1.gpx`.
 */
internal class OutputClaims {
    private val claimed = HashSet<String>()

    fun claim(file: File): File {
        check(claimed.add(file.outputKey())) { "${file.path} was already written by this run, not overwriting it" }
        return file
    }
}

private fun File.outputKey(): String = absoluteFile.normalize().path

/**
 * Decides where a given output goes.
 *
 * With one input the target is taken literally, so `--csv out.csv` writes `out.csv`. With
 * several, a single literal path would have each file overwrite the last, so the target is
 * treated as a **folder** and outputs are named after their input. Always working in folder mode
 * would be simpler; this keeps the single-file case ergonomic without losing batch support.
 */
internal class OutputNaming(
    private val input: File,
    private val inputCount: Int,
    private val claims: OutputClaims = OutputClaims(),
) {
    /** Where the output goes, without claiming it. */
    fun fileFor(
        target: File,
        extension: String,
    ): File =
        if (inputCount == 1) {
            target
        } else {
            File(target, "${input.nameWithoutExtension}.$extension")
        }

    /** The file to write; throws when this run already wrote it. */
    fun resolve(
        target: File,
        extension: String,
    ): File = claims.claim(fileFor(target, extension))

    /** One file to write per track, see [trackOutputFiles]; throws when this run already wrote one. */
    fun resolveTracks(
        target: File,
        extension: String,
        trackCount: Int,
    ): List<File> = trackOutputFiles(fileFor(target, extension), trackCount).onEach(claims::claim)
}
