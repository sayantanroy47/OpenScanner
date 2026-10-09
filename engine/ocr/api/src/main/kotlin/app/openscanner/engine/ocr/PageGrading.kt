// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

/** How well a page was captured, A (clean) to D (hard to read) (M1 1.21-01). */
enum class QualityGrade { A, B, C, D }

/** A page's quality and what it was made from, so a screen can say why. */
data class PageQualityReport(
    val grade: QualityGrade,
    /** 0 (unreadable) to 1 (crisp): what [grade] is a band of. */
    val score: Float,
    /** The recogniser's confidence, averaged over the characters on the page. */
    val confidence: Float,
    /** The share of the page's characters that sit in words the recogniser was unsure of. */
    val uncertainShare: Float,
    /** How sharp the text was, or null when it was not measured. */
    val sharpness: Float?,
    val words: Int,
) {
    /** True when the page is worth taking again: the grade is C or D. A suggestion, never a block (FR-CAP-008). */
    val retakeSuggested: Boolean get() = grade == QualityGrade.C || grade == QualityGrade.D
}

/**
 * Grading a page from what the recogniser made of it (M1 1.21-01, FR-CAP-008).
 *
 * Two things say a page was captured badly, and both are measured on the page's own text: **the recogniser was not sure** (low
 * confidence on many characters - motion, shadow, a creased or too-small page) and **the strokes are soft** (the strips it read
 * were out of focus, which the engine measures as [OcrPageResult.sharpness]). They are combined into one score, banded into A to
 * D. The score is a *proxy* for how many mistakes the text has: `docs/eval.md` records how well it tracks the character error
 * rate on the rendered fixture pages, and says that is all it was measured on.
 *
 * A page with no recognised text has no grade: a photograph of a landscape is not a failed scan, and a blank page is not one
 * either. A person's own correction ([OcrPageResult.userEdited]) is not graded, because the words are no longer the recogniser's.
 */
object PageGrading {
    fun assess(result: OcrPageResult): PageQualityReport? {
        if (result.userEdited) return null
        val words = result.words.filter { it.text.isNotBlank() }
        if (words.isEmpty()) return null
        var characters = 0.0
        var weighted = 0.0
        var uncertain = 0.0
        for (word in words) {
            val length = word.text.length.toDouble()
            characters += length
            weighted += word.confidence * length
            if (word.confidence < UNSURE) uncertain += length
        }
        val confidence = (weighted / characters).toFloat()
        val share = (uncertain / characters).toFloat()
        val sharpness = result.sharpness

        val confidenceTerm = ramp(confidence, CONFIDENCE_LOW, CONFIDENCE_HIGH)
        val steadyTerm = 1f - ramp(share, 0f, UNSURE_SHARE_LIMIT)
        val score = if (sharpness != null) {
            WEIGHT_CONFIDENCE * confidenceTerm + WEIGHT_STEADY * steadyTerm +
                WEIGHT_SHARP * ramp(sharpness, SHARP_LOW, SHARP_HIGH)
        } else {
            (WEIGHT_CONFIDENCE * confidenceTerm + WEIGHT_STEADY * steadyTerm) / (WEIGHT_CONFIDENCE + WEIGHT_STEADY)
        }
        val grade = when {
            score >= BAND_A -> QualityGrade.A
            score >= BAND_B -> QualityGrade.B
            score >= BAND_C -> QualityGrade.C
            else -> QualityGrade.D
        }
        return PageQualityReport(grade, score, confidence, share, sharpness, words.size)
    }

    /** [value] as a position between [low] (0) and [high] (1), clamped. */
    private fun ramp(value: Float, low: Float, high: Float): Float = ((value - low) / (high - low)).coerceIn(0f, 1f)

    /** A word the recogniser gave less than this confidence is one it was unsure of. */
    const val UNSURE = 0.8f

    // Calibrated on the rendered fixture pages with known damage (`PageQualityEvalTest`): the recogniser's confidence is
    // very high for text it reads right (0.99 and more), so the range that carries information is narrow and near the top.
    private const val CONFIDENCE_LOW = 0.85f
    private const val CONFIDENCE_HIGH = 0.995f
    private const val UNSURE_SHARE_LIMIT = 0.3f
    private const val SHARP_LOW = 0.2f
    private const val SHARP_HIGH = 0.65f
    private const val WEIGHT_CONFIDENCE = 0.55f
    private const val WEIGHT_STEADY = 0.2f
    private const val WEIGHT_SHARP = 0.25f
    private const val BAND_A = 0.85f
    private const val BAND_B = 0.7f
    private const val BAND_C = 0.5f
}
