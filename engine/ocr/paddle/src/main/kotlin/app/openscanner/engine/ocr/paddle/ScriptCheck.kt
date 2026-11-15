// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.engine.ocr.UnreadScript

/**
 * Whether a page is in a script the recogniser in use cannot read (round 4, O2), from what the pipeline already has: every line the
 * detector found, what the recogniser made of each, how sure it was, and how long each line is.
 *
 * ## What the Latin model makes of other scripts
 *
 * Measured on the bundled Latin model (PP-OCRv5 latin, 836 classes) over rendered and photographed pages in Japanese, Chinese,
 * Korean, Russian, Arabic, Hindi and Greek, and the DT3 magazine page (`R4/reports/O2.json`):
 *
 * - Arabic, Devanagari, Hangul and most Han come out as **spaces and full stops**, often read with 0.6 to 0.99 confidence. The
 *   pipeline already drops such lines (no letter or digit), so a page of them used to say "no text" and nothing more.
 * - Cyrillic comes out the same way, with the highest confidence of all (0.95 and more on a clean page).
 * - Japanese kana and some Han come out as short runs of Latin letters, digits and symbols ("ThTTEITthTUt.", "1<3<π") read at 0.4 to
 *   0.6 confidence; part of them passes the 0.5 line cut and the letter-or-digit test, which is the junk DT3 found.
 * - Greek comes out in Greek letters (the dictionary holds the lower case for formulas), with the accented vowels missing.
 *
 * So the measure that separates the pages is **how much of the page's line length was read as text, and how surely** ([readShare]):
 * each line kept as text counts its length times its confidence, over the length of *all* the lines, the dropped ones included. A
 * Latin page, even a blurred photograph, a faint form or a table of figures, scores 0.63 and more (the lowest are CORD receipt
 * photos whose background the detector took for lines); a page in another script scores 0.48 and less, because little of it is read
 * and what is read is figures and junk read unsure. A line much lower than the page's lines that read as nothing is a speck, not a
 * line of another script, and does not count. A page whose letters are mostly Greek is Greek.
 *
 * ## The script
 *
 * Only what is reliable is named: Greek, from its letters, and Cyrillic, whose blank lines the model is surest of (see
 * [looksCyrillic]). Arabic, Devanagari, Hangul and Han all become blank lines read with middling confidence and cannot be told apart
 * cheaply, so they are not named, and the person is told the page needs another language.
 */
internal object ScriptCheck {
    /** One detected line as read. */
    class Line(val text: String, val confidence: Float, val length: Float, val height: Float = 0f)

    /**
     * The page's script when the recogniser cannot read it, or null when it can (or there is too little to say). The script is
     * [UnreadScript.UNKNOWN] unless it could be told.
     */
    fun unreadScript(lines: List<Line>): String? {
        if (lines.size < MIN_LINES) return null
        if (isGreek(lines)) return UnreadScript.GREEK
        if (readShare(lines) >= MIN_READ_SHARE) return null
        if (readsAsLowerCaseLatin(lines)) return null
        return if (looksCyrillic(lines)) UnreadScript.CYRILLIC else UnreadScript.UNKNOWN
    }

    /**
     * True when at least [LATIN_LOWER_SHARE] of what was read (of [LATIN_LOWER_MIN] characters or more) is lower-case Latin letters:
     * a Latin page too small or too blurred to read well ("g aafowoe", "equm"), not another script, which comes out as spaces, full
     * stops, capitals, figures and symbols (0.41 at most on the pages measured). Such a page keeps what the recogniser made of it, as
     * before, rather than being said to need a language.
     */
    private fun readsAsLowerCaseLatin(lines: List<Line>): Boolean {
        var characters = 0
        var lower = 0
        for (line in lines) {
            for (c in line.text) {
                if (c.isWhitespace()) continue
                characters++
                if (c.isLowerCase() && Character.UnicodeScript.of(c.code) == Character.UnicodeScript.LATIN) lower++
            }
        }
        return characters >= LATIN_LOWER_MIN && lower >= LATIN_LOWER_SHARE * characters
    }

    /**
     * True when the page's blank lines (spaces and full stops, read with at least [MIN_LINE_CONFIDENCE]) make up at least
     * [CYRILLIC_BLANK_SHARE] of its line length and were read at [CYRILLIC_BLANK_CONFIDENCE] or more on average. The Latin model is
     * surest of nothing on Cyrillic, whose letters are so like its own: 0.94 and more on 35 of 36 rendered Cyrillic pages, where
     * Arabic, Devanagari, Hangul and Han stay at 0.89 and below.
     */
    private fun looksCyrillic(lines: List<Line>): Boolean {
        val total = lines.sumOf { it.length.coerceAtLeast(1f).toDouble() }
        val blank = lines.filter { line -> line.confidence >= MIN_LINE_CONFIDENCE && line.text.none { it.isLetterOrDigit() } }
        val length = blank.sumOf { it.length.coerceAtLeast(1f).toDouble() }
        if (length <= 0.0 || length < CYRILLIC_BLANK_SHARE * total) return false
        return blank.sumOf { it.confidence.toDouble() * it.length.coerceAtLeast(1f) } >= CYRILLIC_BLANK_CONFIDENCE * length
    }

    /**
     * The share of the page's line length read as text, each kept line weighed by its confidence. Lines read as nothing (not text, and
     * below [MIN_LINE_CONFIDENCE]) that are lower than [SPECK_HEIGHT] of the middle height of the lines read as text are left out of the
     * whole: specks of a background, not lines of a script, whose lines come out as spaces and full stops read with confidence.
     */
    fun readShare(lines: List<Line>): Float {
        // The lines read as text say how tall the page's lines are; specks can outnumber them, so they are not asked.
        val heights = lines.filter { isText(it) }.ifEmpty { lines }.map { it.height }.sorted()
        val middle = heights[heights.size / 2]
        var total = 0.0
        var read = 0.0
        for (line in lines) {
            val text = isText(line)
            if (!text && line.height < SPECK_HEIGHT * middle && line.confidence < MIN_LINE_CONFIDENCE) continue
            val length = line.length.coerceAtLeast(1f).toDouble()
            total += length
            if (text) read += length * line.confidence
        }
        return if (total <= 0.0) 1f else (read / total).toFloat()
    }

    /** The mean count of letters and digits in the words of the lines kept as text: 4 and more for a Latin page, under 2 for junk. */
    fun meanWordLength(lines: List<Line>): Float {
        var words = 0
        var characters = 0
        for (line in lines) {
            if (!isText(line)) continue
            for (word in line.text.split(' ')) {
                val count = word.count { it.isLetterOrDigit() }
                if (count == 0) continue
                words++
                characters += count
            }
        }
        return if (words == 0) 0f else characters.toFloat() / words
    }

    /** True when [line] holds text: read with [MIN_LINE_CONFIDENCE] and with a letter or a digit (A3-002, round 3). */
    fun isText(line: Line, minConfidence: Float = MIN_LINE_CONFIDENCE): Boolean =
        line.confidence >= minConfidence && line.text.any { it.isLetterOrDigit() }

    /**
     * True when a line kept as text on a readable page is in fact a few characters of another script read as symbols ("+<",
     * "1<3<π"): read unsure, short, and mostly characters a Latin line rarely holds.
     */
    fun isJunk(line: Line): Boolean {
        if (line.confidence >= JUNK_CONFIDENCE) return false
        val characters = line.text.filter { !it.isWhitespace() }
        if (characters.isEmpty() || characters.length > JUNK_MAX_LENGTH) return false
        val odd = characters.count { isOdd(it) }
        return odd * 2 >= characters.length
    }

    private fun isOdd(c: Char): Boolean =
        !(c.isLetterOrDigit() && Character.UnicodeScript.of(c.code) in LATIN_OR_COMMON) && c !in COMMON_PUNCTUATION

    private fun isGreek(lines: List<Line>): Boolean {
        var letters = 0
        var greek = 0
        for (line in lines) {
            if (!isText(line)) continue
            for (c in line.text) {
                if (!c.isLetter()) continue
                letters++
                if (Character.UnicodeScript.of(c.code) == Character.UnicodeScript.GREEK) greek++
            }
        }
        return letters >= MIN_GREEK_LETTERS && greek >= GREEK_SHARE * letters
    }

    private val LATIN_OR_COMMON = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON)
    private const val COMMON_PUNCTUATION = ".,:;-'\"()/%&$#@!?+*=_[]"

    /** PaddleOCR's own `drop_score` (A3-008, round 3); see [PaddlePipeline]. */
    const val MIN_LINE_CONFIDENCE = 0.5f

    /** Fewer detected lines than this are too little to judge a page by: a word or two is kept as read. */
    const val MIN_LINES = 3

    /**
     * A page whose [readShare] is below this is in a script the recogniser does not read: measured, Latin pages 0.63 and more (393
     * pages of three lines or more), pages in other scripts 0.48 and less (109 pages), so the cut sits in the middle of the gap.
     */
    const val MIN_READ_SHARE = 0.55f

    /** A page read again turned round is kept turned only when it reads at least this well (see [PaddlePipeline]). */
    const val TURNED_MIN_READ_SHARE = 0.75f

    /** ... and only when its words are at least this long on average (turned FUNSD pages 4.3 and more, junk 1.45). */
    const val TURNED_MIN_WORD_LENGTH = 3f

    const val LATIN_LOWER_SHARE = 0.5f
    const val LATIN_LOWER_MIN = 20

    const val CYRILLIC_BLANK_SHARE = 0.4f
    const val CYRILLIC_BLANK_CONFIDENCE = 0.92f

    /** A line that is not text and lower than this share of the page's middle line height is a speck. */
    const val SPECK_HEIGHT = 0.5f

    /** A page whose letters are at least this share Greek, of at least [MIN_GREEK_LETTERS], is Greek. */
    const val GREEK_SHARE = 0.5f
    const val MIN_GREEK_LETTERS = 20

    /** A kept line is junk only when read below this confidence and no longer than [JUNK_MAX_LENGTH] characters. */
    const val JUNK_CONFIDENCE = 0.8f
    const val JUNK_MAX_LENGTH = 8
}
