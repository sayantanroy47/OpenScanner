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
    /**
     * True when the text reads like a page in another alphabet put through a Latin recogniser (A3-010): most lines unsure and many
     * words mixing letters with digits, which is what Persian and Arabic letters and digits become in Latin letters. A retake would
     * read it no better, so none is suggested; adding the page's language would.
     */
    val otherScript: Boolean = false,
) {
    /**
     * True when the page is worth taking again: the grade is C or D and the page is not in another alphabet. A suggestion, never a
     * block (FR-CAP-008).
     */
    val retakeSuggested: Boolean get() = !otherScript && (grade == QualityGrade.C || grade == QualityGrade.D)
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
        // A page the recogniser found to be in a script it does not read keeps no words (round 4, O2). A retake would read it no
        // better; adding its language would, which is what [PageQualityReport.otherScript] makes the review offer.
        if (result.unreadScript != null) {
            return PageQualityReport(
                grade = QualityGrade.D,
                score = 0f,
                confidence = 0f,
                uncertainShare = 1f,
                sharpness = result.sharpness,
                words = 0,
                otherScript = true,
            )
        }
        val words = result.words.filter { it.text.isNotBlank() }
        if (words.isEmpty()) return null
        // A page whose letters are mostly in a script the pack does not read was not read by the pack at all: its grade says
        // nothing about the photograph, so no grade is given (S5-005).
        if (!readableByPack(words, result.languageTag)) return null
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
        return PageQualityReport(
            grade = grade,
            score = score,
            confidence = confidence,
            uncertainShare = share,
            sharpness = sharpness,
            words = words.size,
            otherScript = scriptsOf(result.languageTag) == LATIN && readsLikeAnotherAlphabet(words),
        )
    }

    /**
     * True when a Latin recogniser's words look like another alphabet read in Latin letters (A3-010, round 3).
     *
     * The Latin model only writes Latin letters, so [readableByPack] cannot see a Persian page it read: the letters are all Latin.
     * What it writes for one is measured: Persian and Arabic letters and digits come out as words that mix letters with digits
     * ("AV1Y", "bo16", "YFAAIS.Y9PAVAP"), on lines it was unsure of. Both together: at least [OTHER_SCRIPT_LOW_LINES] of the lines
     * read below [OTHER_SCRIPT_LINE_CONFIDENCE], and at least [OTHER_SCRIPT_MIXED_WORDS] of the words with a letter and a digit
     * other than 0 or 1 (a blurred Latin page mixes those in by itself: "Inv0ice", "1ine"), on a page of at least
     * [OTHER_SCRIPT_MIN_WORDS] words.
     *
     * Measured with the app's models (audit3 IMPL-B13a): no hit on 164 Latin pages with text (CORD receipts, the fixture pages and
     * PageQualityEvalTest's damaged reads of them, blurred and photographed rendered pages, 39 Latin photographs), the nearest
     * Latin page at 0.04 mixed words and 0.38 unsure lines. It finds 10 of the 36 Persian photographs graded C or D; the others
     * read too little (one or two words) or read the English on the page. Not tried on packs of other scripts, so only a Latin
     * pack's words are judged.
     */
    internal fun readsLikeAnotherAlphabet(words: List<OcrWord>): Boolean {
        if (words.size < OTHER_SCRIPT_MIN_WORDS) return false
        val mixed = words.count { word ->
            word.text.any { it.isLetter() } && word.text.any { it.isDigit() && it != '0' && it != '1' }
        }
        if (mixed < OTHER_SCRIPT_MIXED_WORDS * words.size) return false
        // Each line's confidence is its words' own, weighed by their length, as the recogniser gave it for the line.
        val lines = words.groupBy { it.lineIndex }.values
        val unsure = lines.count { line ->
            val characters = line.sumOf { it.text.length }
            characters > 0 && line.sumOf { it.confidence.toDouble() * it.text.length } / characters < OTHER_SCRIPT_LINE_CONFIDENCE
        }
        return unsure >= OTHER_SCRIPT_LOW_LINES * lines.size
    }

    /**
     * True when most of the letters the pack read are in a script that pack reads. A language this table does not name is
     * taken as readable, so an unknown pack keeps the grade it always had.
     */
    internal fun readableByPack(words: List<OcrWord>, languageTag: String): Boolean {
        val scripts = scriptsOf(languageTag) ?: return true
        var letters = 0
        var inPack = 0
        for (word in words) {
            word.text.codePoints().forEach { codePoint ->
                if (Character.isLetter(codePoint)) {
                    letters++
                    if (Character.UnicodeScript.of(codePoint) in scripts) inPack++
                }
            }
        }
        return letters == 0 || inPack * 2 >= letters
    }

    private fun scriptsOf(languageTag: String): Set<Character.UnicodeScript>? {
        val language = languageTag.substringBefore('-').substringBefore('_').lowercase()
        return SCRIPTS_BY_LANGUAGE[language]
    }

    private val LATIN = setOf(Character.UnicodeScript.LATIN)
    private val CYRILLIC = setOf(Character.UnicodeScript.CYRILLIC)
    private val ARABIC = setOf(Character.UnicodeScript.ARABIC)
    private val CJK = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)

    /** The scripts each language's recogniser reads, by the primary language subtag of its tag. */
    private val SCRIPTS_BY_LANGUAGE: Map<String, Set<Character.UnicodeScript>> = buildMap {
        listOf(
            "en", "fr", "de", "es", "it", "pt", "nl", "sv", "da", "no", "nb", "nn", "fi", "pl", "cs", "sk", "hu", "ro", "tr",
            "id", "ms", "vi", "sl", "hr", "lt", "lv", "et", "ca", "eu", "gl", "af", "sw", "is", "ga", "cy", "sq", "bs", "mt",
        ).forEach { put(it, LATIN) }
        listOf("ru", "uk", "bg", "be", "mk", "kk", "ky", "mn").forEach { put(it, CYRILLIC) }
        put("sr", LATIN + CYRILLIC)
        listOf("ar", "fa", "ur", "ps").forEach { put(it, ARABIC) }
        put("el", setOf(Character.UnicodeScript.GREEK))
        put("he", setOf(Character.UnicodeScript.HEBREW))
        listOf("hi", "mr", "ne").forEach { put(it, setOf(Character.UnicodeScript.DEVANAGARI)) }
        put("th", setOf(Character.UnicodeScript.THAI))
        put("ja", CJK)
        put("zh", setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.BOPOMOFO))
        put("ko", setOf(Character.UnicodeScript.HANGUL, Character.UnicodeScript.HAN))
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

    // The other-alphabet rule (A3-010), measured on real Persian and Latin pages; see [readsLikeAnotherAlphabet].
    private const val OTHER_SCRIPT_MIN_WORDS = 3
    private const val OTHER_SCRIPT_MIXED_WORDS = 0.12f
    private const val OTHER_SCRIPT_LINE_CONFIDENCE = 0.7
    private const val OTHER_SCRIPT_LOW_LINES = 0.5f
}
