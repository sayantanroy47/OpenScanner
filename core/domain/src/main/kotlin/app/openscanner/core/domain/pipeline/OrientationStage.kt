// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.engine.imaging.Deskew
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.PageAnalysis
import app.openscanner.engine.imaging.PageOrientationClassifier
import app.openscanner.engine.imaging.turnedClockwise

/**
 * Decides the turn that makes a rendered page upright (FR-EDT-003, M1 1.6-09).
 *
 * The pipeline renders a page without any rotation, shows it to the classifier, and if the classifier is sure the page
 * is turned, writes the correcting turn into the recipe. Being unsure is a normal answer, not a failure: a page that is
 * mostly a photograph, or mostly blank, has no orientation to find, and a wrong turn is worse than none because the
 * user must then undo something they never asked for. So the bar for acting is high ([minConfidence]) and a page below
 * it is left exactly as it was.
 */
class OrientationStage(
    /** Shrinks a render to the luminance the classifier reads; `ImageOps.analyse` in the app. */
    private val analyse: suspend (ByteArray) -> PageAnalysis,
    private val classifier: PageOrientationClassifier,
    private val minConfidence: Float = MIN_CONFIDENCE,
) {
    val isAvailable: Boolean get() = classifier.isAvailable

    /** What to do to the page in [renderedJpeg]: the quarter turn that makes it upright, and a small deskew. */
    data class Decision(val quarterTurn: Int?, val straighten: Float?)

    suspend fun decide(renderedJpeg: ByteArray): Decision {
        val analysis = analyse(renderedJpeg)
        if (analysis.width <= 0 || analysis.height <= 0) return Decision(null, null)
        val page = LumaImage(analysis.width, analysis.height, analysis.luminance)
        val verdict = if (classifier.isAvailable) classifier.classify(page) else null
        val quarter = verdict?.correction?.takeIf { verdict.confidence >= minConfidence }
        // The lines can only be measured level once the page is the right way up.
        val upright = if (quarter == null || quarter == 0) page else page.turnedClockwise(quarter / QUARTER)
        return Decision(quarter, Deskew.estimate(upright))
    }

    companion object {
        private const val QUARTER = 90

        /** A guess at 55 % between four answers is a coin weighted slightly; 0.75 is a model that knows. */
        const val MIN_CONFIDENCE = 0.75f
    }
}
