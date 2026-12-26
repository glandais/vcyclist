package io.github.glandais.engine.climb

import io.github.glandais.elevation.DouglasPeucker
import io.github.glandais.elevation.Vector3D
import io.github.glandais.engine.path.Path
import kotlin.math.pow

/**
 * Detects climbs on a [Path].
 *
 * ## Algorithm
 *
 * 1. **Threshold.** A climb has to gain at least
 *    `max(minMinClimbElevationM, min(maxMinClimbElevationM, totalAscent / minClimbElevationRatio))`
 *    meters. Sizing it from the path's own total ascent is what lets the same parameters work on
 *    a flat 100 km ride and on an alpine stage: on the former the floor applies, on the latter
 *    the ceiling does.
 *
 * 2. **Best candidate per starting point.** For every index `i`, scan every `j > i` and keep the
 *    candidate maximising `score = length * grade^booster`, subject to four conditions: the span
 *    is longer than 10 m, its average grade reaches [ClimbOptions.minGradePercent], its net gain
 *    reaches the threshold, and `climbingGrade / grade` stays within
 *    [ClimbOptions.maxDiffRealGradeRatio]. That last one is the interesting one — it is what
 *    stops two real climbs either side of a descent from being reported as one long mediocre
 *    climb.
 *
 * 3. **Greedy de-overlap.** Keep the best-scoring candidate, search again what it leaves free, and
 *    repeat until nothing qualifies. A starting point *before* the kept climb whose best span ran
 *    into it gets the best span that ends before it instead: dropping it with its span used to lose
 *    every climb ridden ahead of a stronger one. The threshold of step 1 does not move between
 *    rounds. So a climb is never contained in, nor straddles, another.
 *
 * 4. **Order.** Results are returned in path order, not score order.
 *
 * The `>=` in the score comparison is deliberate: on a tie the *later* `j` wins, which extends a
 * climb to its true summit rather than stopping at the first point that reaches the same score.
 *
 * ## Part splitting
 *
 * Each climb is broken into homogeneous-grade [ClimbPart]s by running Douglas-Peucker over its
 * `(distance, elevation)` profile, with a tolerance of `clamp(elevationGain / 50, 10, 50)`
 * meters.
 *
 * The simplification calls [DouglasPeucker.simplifyIndices] from `:elevation`, which was
 * generalised in task g11 for the purpose rather than growing a second implementation here. What
 * it cannot use is
 * [DouglasPeucker.simplify], the geographic entry point: it projects through ECEF and expects
 * latitude and longitude, so it cannot be fed a `(distance, elevation)` profile. Hence the
 * generalisation rather than a second implementation.
 */
object ClimbDetector {
    /** Below this span a candidate is not considered at all (meters). */
    private const val MIN_CANDIDATE_LENGTH_M = 10.0

    /** Bounds for the Douglas-Peucker tolerance used to split a climb into parts (meters). */
    private const val MIN_PART_TOLERANCE_M = 10.0
    private const val MAX_PART_TOLERANCE_M = 50.0
    private const val PART_TOLERANCE_DIVISOR = 50.0

    fun detect(
        path: Path,
        options: ClimbOptions = ClimbOptions.DEFAULT,
    ): List<Climb> {
        if (path.size < 2) return emptyList()

        // `elevationGain`, not `reportedElevationGain`, and deliberately so: this is a *sizing*
        // input, not a figure anyone reads. It only has to scale with how much climbing a route
        // holds, and it must do so identically whether or not the `elevationGain` stage ran —
        // otherwise the same route would detect different climbs depending on an unrelated option.
        // The raw sum is stable in exactly that way; the filtered figure is not. See R27.
        val minClimbElevation =
            maxOf(
                options.minMinClimbElevationM,
                minOf(options.maxMinClimbElevationM, path.elevationGain / options.minClimbElevationRatio),
            )

        // Pull the profile into flat arrays once. Two reasons: the candidate search reads every
        // point O(n) times, and on Kotlin/JS each accessor call is far from free; and it is where
        // the `maxAnalysisPoints` decimation is applied, so the search below never has to know
        // about it. `sourceIndex` maps back to the caller's path.
        val profile = Profile.of(path, options.maxAnalysisPoints)

        return keepBestSpans(profile, minClimbElevation, options)
            .sortedBy { it.startIndex }
            .map { it.toClimb(path, profile) }
    }

    /**
     * The (distance, elevation) profile the search runs on, possibly decimated.
     *
     * Decimation is uniform by index and always keeps the first and last point, so the profile
     * still spans the whole path. When `path.size <= maxPoints` every point is kept and
     * [sourceIndex] is the identity — the case the Java cross-validation covers.
     */
    private class Profile(
        val distance: DoubleArray,
        val elevation: DoubleArray,
        val sourceIndex: IntArray,
    ) {
        val size: Int get() = distance.size

        companion object {
            fun of(
                path: Path,
                maxPoints: Int,
            ): Profile {
                val indices =
                    if (path.size <= maxPoints) {
                        IntArray(path.size) { it }
                    } else {
                        // Stride so that at most `maxPoints` are kept, last point always included.
                        // The last point needs a slot of its own: striding over `n` with
                        // `ceil(n / maxPoints)` keeps `maxPoints` points *before* appending
                        // `n - 1`, one over the bound. Striding the `n - 1` gaps over
                        // `maxPoints - 1` slots keeps at most `maxPoints - 1` stride points
                        // whenever the last one has to be appended (`maxPoints >= 2` is required).
                        val stride = (path.size - 1 + maxPoints - 2) / (maxPoints - 1)
                        val kept = ArrayList<Int>(maxPoints)
                        var i = 0
                        while (i < path.size) {
                            kept.add(i)
                            i += stride
                        }
                        if (kept.last() != path.size - 1) kept.add(path.size - 1)
                        kept.toIntArray()
                    }
                return Profile(
                    distance = DoubleArray(indices.size) { path.distance(indices[it]) },
                    elevation = DoubleArray(indices.size) { path.elevation(indices[it]) },
                    sourceIndex = indices,
                )
            }
        }
    }

    /**
     * Highest-scoring climb starting at [i] and ending at [lastIndex] or before, or `null` if no such
     * span qualifies.
     *
     * Walks forward accumulating positive and negative elevation — the running totals are what
     * make this O(n) per starting point rather than O(n²).
     */
    private fun bestCandidateFrom(
        profile: Profile,
        i: Int,
        lastIndex: Int,
        minClimbElevation: Double,
        options: ClimbOptions,
    ): Candidate? {
        val startDist = profile.distance[i]
        val startEle = profile.elevation[i]

        var positiveElevation = 0.0
        var negativeElevation = 0.0
        var distClimbing = 0.0

        var bestScore = 0.0
        var best: Candidate? = null

        for (j in (i + 1)..lastIndex) {
            val endDist = profile.distance[j]
            val endEle = profile.elevation[j]

            val dEle = endEle - profile.elevation[j - 1]
            if (dEle > 0) {
                positiveElevation += dEle
                distClimbing += endDist - profile.distance[j - 1]
            } else {
                negativeElevation += dEle
            }

            val length = endDist - startDist
            if (length <= MIN_CANDIDATE_LENGTH_M) continue

            val netElevation = endEle - startEle
            // Percentages here, so `score` and the option thresholds are directly comparable.
            val gradePercent = 100.0 * netElevation / length
            val climbingGradePercent = if (distClimbing > 0) 100.0 * positiveElevation / distClimbing else 0.0
            val score = length * gradePercent.pow(options.booster)

            val qualifies =
                gradePercent >= options.minGradePercent &&
                    netElevation >= minClimbElevation &&
                    // `>=`, not `>`: on a tie the later j wins, extending the climb to the summit.
                    score >= bestScore &&
                    climbingGradePercent / gradePercent <= options.maxDiffRealGradeRatio

            if (qualifies) {
                bestScore = score
                best =
                    Candidate(
                        startIndex = i,
                        endIndex = j,
                        score = score,
                        positiveElevationM = positiveElevation,
                        negativeElevationM = negativeElevation,
                        climbingDistanceM = distClimbing,
                    )
            }
        }
        return best
    }

    /**
     * Step 3 of the algorithm: keep the best-scoring candidate, then update the others around it.
     *
     * Only the starts *before* the kept climb whose span reaches it need a new search, bounded to end
     * ahead of it. Everywhere else the first answer still stands: a span that ends before the kept
     * climb was already the best over a wider range, and a start past it never looked backwards.
     */
    private fun keepBestSpans(
        profile: Profile,
        minClimbElevation: Double,
        options: ClimbOptions,
    ): List<Candidate> {
        val candidates =
            Array(profile.size) { i ->
                bestCandidateFrom(profile, i, profile.size - 1, minClimbElevation, options)
            }
        val kept = mutableListOf<Candidate>()
        while (true) {
            // On a tie the earliest start wins.
            val best = candidates.asSequence().filterNotNull().maxByOrNull { it.score } ?: return kept
            kept.add(best)
            for (i in 0..best.endIndex) {
                val candidate = candidates[i] ?: continue
                if (candidate.endIndex < best.startIndex) continue
                candidates[i] =
                    if (i < best.startIndex) {
                        bestCandidateFrom(profile, i, best.startIndex - 1, minClimbElevation, options)
                    } else {
                        null
                    }
            }
        }
    }

    private fun Candidate.toClimb(
        path: Path,
        profile: Profile,
    ): Climb =
        Climb(
            // Indices are reported against the caller's path, not the analysis profile.
            startIndex = profile.sourceIndex[startIndex],
            endIndex = profile.sourceIndex[endIndex],
            startDistanceM = profile.distance[startIndex],
            endDistanceM = profile.distance[endIndex],
            startElevationM = profile.elevation[startIndex],
            endElevationM = profile.elevation[endIndex],
            positiveElevationM = positiveElevationM,
            negativeElevationM = negativeElevationM,
            climbingDistanceM = climbingDistanceM,
            parts = splitIntoParts(profile, startIndex, endIndex),
        )

    private fun splitIntoParts(
        profile: Profile,
        startIndex: Int,
        endIndex: Int,
    ): List<ClimbPart> {
        val points =
            (startIndex..endIndex).map { i ->
                // The third coordinate is zero: this is a 2D (distance, elevation) profile, and
                // Douglas-Peucker only needs a metric.
                Vector3D(profile.distance[i], profile.elevation[i], 0.0)
            }
        if (points.size < 2) return emptyList()

        val elevationGain = profile.elevation[endIndex] - profile.elevation[startIndex]
        val tolerance =
            (elevationGain / PART_TOLERANCE_DIVISOR).coerceIn(MIN_PART_TOLERANCE_M, MAX_PART_TOLERANCE_M)

        val keptIndices = DouglasPeucker.simplifyIndices(points, tolerance)
        return keptIndices.zipWithNext { a, b ->
            ClimbPart(
                startDistanceM = points[a].x,
                startElevationM = points[a].y,
                endDistanceM = points[b].x,
                endElevationM = points[b].y,
            )
        }
    }

    /** Internal candidate, reduced to what the scoring and de-overlap passes actually use. */
    private data class Candidate(
        val startIndex: Int,
        val endIndex: Int,
        val score: Double,
        val positiveElevationM: Double,
        val negativeElevationM: Double,
        val climbingDistanceM: Double,
    )
}
