// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.PageAnalysis
import app.openscanner.engine.imaging.PageOrientationClassifier

/**
 * Decides the turn that makes a rendered page upright (FR-EDT-003, M1 1.6-09).
 *
 * The pipeline renders a page without any rotation, shows it to the classifier, and if the classifier is sure the page
 * is turned, writes the correcting turn into the recipe. Being unsure is a normal answer, not a failure: a page that is
 * mostly a photograph, or mostly blank, has no orientation to find, and a wrong turn is worse than none because the
 * user must then undo something they never asked for. So the bar for acting is high ([minConfidence]) and a page below
 * it is left exactly as it was.
 *
 * It never levels the page by a small angle any more (A2-D01, S1). The text-line deskew that did so was measured end to end
 * on 1,763 labelled photographs and no variant of it beat leaving the page alone: the straightened page's tilt comes from
 * the corners, and the corners are now fitted to the page's own edges ([app.openscanner.engine.imaging.QuadRefiner]). A
 * small tilt the person still sees is theirs to level with the straighten slider.
 *
 * What the model is worth on photographed pages (`audit/S3.md`, 429 held-out pages whose true turn is known): told every page in all
 * four turns it is right 73 % of the time on Mendeley and 82 % on SmartDoc, against the 95 % of rendered pages in `docs/models.md`.
 * It finds the axis (a page's text across or up it) and loses the way up, so a half turn is the mistake that matters: it called 19 % of
 * upright Mendeley pages upside down, and it often says a true half turn below the bar. So a half turn has its own lower bar
 * ([HALF_TURN_CONFIDENCE]) and is made only if a closer look agrees ([PageOrientationClassifier.confirmsHalfTurn]). Against one bar of
 * 0.75 for every turn, on the pages as the chain leaves them: Mendeley upright after the stage 79.8 % -> 83.6 %, upright pages turned
 * 9.9 % -> 5.2 %, SmartDoc unchanged (no upright page turned); all four turns of every page, Mendeley 65.4 % -> 68.4 %, SmartDoc
 * 79.1 % -> 81.1 %. The closer look runs on about one page in nine. Of 34 SmartDoc pages lying on their side, half are turned the wrong
 * way, upside down: that is the model, and no bar or crop tried cures it.
 */
class OrientationStage(
    /** Shrinks a render to the luminance the classifier reads; `ImageOps.analyse` in the app. */
    private val analyse: suspend (ByteArray) -> PageAnalysis,
    private val classifier: PageOrientationClassifier,
    private val minConfidence: Float = MIN_CONFIDENCE,
) {
    val isAvailable: Boolean get() = classifier.isAvailable

    /**
     * What to do to the page in [renderedJpeg]: the quarter turn that makes it upright. [straighten] is always null: the
     * automatic deskew is off, and a straighten angle already in the recipe (the person's) is kept.
     */
    data class Decision(val quarterTurn: Int?, val straighten: Float? = null)

    suspend fun decide(renderedJpeg: ByteArray): Decision {
        if (!classifier.isAvailable) return Decision(null)
        val analysis = analyse(renderedJpeg)
        if (analysis.width <= 0 || analysis.height <= 0) return Decision(null)
        val page = LumaImage(analysis.width, analysis.height, analysis.luminance)
        val verdict = classifier.classify(page) ?: return Decision(null)
        if (verdict.turnedClockwise == HALF_TURN) {
            val sure = verdict.confidence >= HALF_TURN_CONFIDENCE && classifier.confirmsHalfTurn(page)
            return Decision(verdict.correction.takeIf { sure })
        }
        return Decision(verdict.correction.takeIf { verdict.confidence >= minConfidence })
    }

    companion object {
        /**
         * The bar for a quarter turn. A guess at 55 % between four answers is a coin weighted slightly. The model's answers stop at
         * about 0.94 and half of them pass 0.89, so its number is no probability. With the half turn's own rule, 0.9 here cuts
         * Mendeley's wrong turns from 6.6 % to 4.7 % of pages but leaves 14 % of them turned instead of 10 %; 0.75 keeps most upright.
         */
        const val MIN_CONFIDENCE = 0.75f

        /** The bar for a half turn, which also needs the closer look: true half turns are often said at about 0.5. */
        const val HALF_TURN_CONFIDENCE = 0.45f

        private const val HALF_TURN = 180
    }
}
