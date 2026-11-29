// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.text

import app.openscanner.core.model.findAllIn
import app.openscanner.engine.pdf.viewer.PdfPageText

/** What a page's own text layer is like, which decides whether OCR has to read the page (FR-OCR-008). */
enum class TextLayerState {
    /** No characters at all: a scan, or a page drawn without text. OCR is the only source of words. */
    ABSENT,

    /** Text that reads as language: copy and search can use it as it is. */
    USABLE,

    /** Text that is mostly placeholders, private-use codes or raw glyph ids: copy and search would return junk. */
    GARBLED,
}

/** Why a span of text looks garbled. A report can carry several. */
enum class GarbleSign {
    /** U+FFFD, the replacement character a reader writes for a code it cannot map. */
    REPLACEMENT,

    /** Private-use code points: a symbol font's codes that were never given text (a missing or broken ToUnicode map). */
    PRIVATE_USE,

    /** Control characters other than the whitespace a line uses. */
    CONTROL,

    /** Code points that are not assigned to any character. */
    UNASSIGNED,

    /** Literal `(cid:123)` placeholders: the text was extracted as the glyph ids a CID font drew with. */
    CID_CODES,
}

/**
 * The counts behind a verdict: how many non-blank characters there are, how many of them are suspicious, and what kinds of
 * suspicion they were.
 */
data class GarbleReport(val characters: Int, val suspicious: Int, val signs: Set<GarbleSign>) {
    /** The share of characters that are suspicious, 0 when there are none. */
    val suspiciousShare: Float get() = if (characters == 0) 0f else suspicious.toFloat() / characters
}

/**
 * Tells whether a page's own text can be trusted (M3 5.2, FR-OCR-008).
 *
 * A PDF's text layer is trusted until it is not: a font whose ToUnicode map is missing or broken extracts as replacement
 * characters, as private-use codes, or as `(cid:n)` placeholders, and copy and search then return that junk while the page
 * looks fine. The detector counts those signs and calls a page garbled when they make up [GARBLED_SHARE] or more of its
 * characters, or when the placeholders appear at all in quantity. A page with too few characters to judge is usable: a
 * single odd symbol is not a reason to re-read a page.
 *
 * What this does not catch: a broken map that yields plausible Latin letters. Those read as words, and nothing in the
 * characters alone says they are wrong. The verdict is a floor, not a proof of quality.
 */
object GarbledTextDetector {
    /** Pages with fewer non-blank characters than this are never called garbled. */
    const val MIN_CHARACTERS = 8

    /** The share of suspicious characters at which a page's text layer is garbled. */
    const val GARBLED_SHARE = 0.10f

    /** Literal CID placeholders at which a page is garbled regardless of its share (a few can be in a real document). */
    const val GARBLED_CID_PLACEHOLDERS = 2

    private val CID_PLACEHOLDER = Regex("""\(cid:\d+\)""")

    /** The report for [text]. */
    fun report(text: String): GarbleReport {
        var characters = 0
        var suspicious = 0
        val signs = HashSet<GarbleSign>()
        text.codePoints().forEach { cp ->
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) return@forEach
            if (Character.getType(cp) == Character.FORMAT.toInt()) return@forEach
            characters++
            val sign = when {
                cp == REPLACEMENT -> GarbleSign.REPLACEMENT
                Character.getType(cp) == Character.PRIVATE_USE.toInt() -> GarbleSign.PRIVATE_USE
                Character.getType(cp) == Character.CONTROL.toInt() -> GarbleSign.CONTROL
                Character.getType(cp) == Character.UNASSIGNED.toInt() -> GarbleSign.UNASSIGNED
                else -> null
            }
            if (sign != null) {
                suspicious++
                signs += sign
            }
        }
        var placeholders = 0
        // The placeholder's characters were counted above as ordinary text; here they are counted as the junk they are.
        CID_PLACEHOLDER.findAllIn(text).forEach { match ->
            placeholders++
            suspicious += match.value.length
        }
        if (placeholders > 0) signs += GarbleSign.CID_CODES
        return GarbleReport(characters, suspicious.coerceAtMost(characters), signs)
    }

    /** Whether [text] is garbled, given its report. */
    fun isGarbled(text: String): Boolean {
        val report = report(text)
        if (report.characters < MIN_CHARACTERS) return false
        return report.suspiciousShare >= GARBLED_SHARE ||
            (
                GarbleSign.CID_CODES in report.signs &&
                    CID_PLACEHOLDER.findAllIn(text).count() >= GARBLED_CID_PLACEHOLDERS
            )
    }

    /** The state of a page's text layer from its extracted text. */
    fun stateOf(text: String): TextLayerState = when {
        text.none { !it.isWhitespace() } -> TextLayerState.ABSENT
        isGarbled(text) -> TextLayerState.GARBLED
        else -> TextLayerState.USABLE
    }

    /** The state of a page's text layer from the characters the viewer extracted for it. */
    fun stateOf(page: PdfPageText): TextLayerState {
        if (page.size == 0) return TextLayerState.ABSENT
        val codePoints = page.codePoints
        return stateOf(String(codePoints, 0, codePoints.size))
    }

    private const val REPLACEMENT = 0xFFFD
}
