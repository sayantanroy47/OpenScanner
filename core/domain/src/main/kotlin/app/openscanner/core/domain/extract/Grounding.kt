// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.engine.ocr.OcrPageResult
import java.util.Locale

/** A box on a page, as fractions of the page: left, top, right and bottom. */
data class PageBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    /** True when this box holds [other], allowing [tolerance] of the page at each edge for the rounding of a recognised box. */
    fun holds(other: PageBox, tolerance: Float = Grounding.TOLERANCE): Boolean =
        other.left >= left - tolerance && other.top >= top - tolerance &&
            other.right <= right + tolerance && other.bottom <= bottom + tolerance
}

/**
 * The grounding rule (NFR-AI-001): an AI-read value is used only when the text it came from is on the page, where it is said
 * to be, and the value can be made from that text.
 *
 * Nothing here guesses. A value that fails is dropped and counted, never corrected into something that passes.
 */
object Grounding {
    /** How far, as a fraction of the page, a word's box may stick out of the box a value cites. */
    const val TOLERANCE: Float = 0.01f

    /** The shortest value that may be derived from a longer text, so a one-letter initial cannot ground anything. */
    const val MIN_DERIVED_LENGTH: Int = 3

    /** Letters and digits only, in lower case: the form two texts are compared in, so spacing and punctuation do not matter. */
    fun key(text: String): String = buildString {
        text.lowercase(Locale.ROOT).forEach { if (it.isLetterOrDigit()) append(it) }
    }

    /**
     * True when [literal] is written on [page] inside [box]: the words whose boxes lie in [box], read in order, contain it.
     * A value cited to a box where the text is not is not grounded, however right the value is.
     */
    fun literalAt(page: OcrPageResult, box: PageBox, literal: String): Boolean {
        val wanted = key(literal)
        if (wanted.isEmpty()) return false
        val inside = page.words
            .filter { word -> word.hasUsableBox && box.holds(word.bounds.toPageBox()) }
            .joinToString("") { it.text }
        return key(inside).contains(wanted)
    }

    /**
     * True when [value] can be made from [literal]: it is the same text, or a part of it. A name read from `info@acme.com` is
     * grounded in that address, because `Acme` is in it; a name that is not in the address is not.
     */
    fun derivedFrom(value: String, literal: String): Boolean {
        val wanted = key(value)
        return wanted.length >= MIN_DERIVED_LENGTH && key(literal).contains(wanted)
    }

    private fun FloatArray.toPageBox(): PageBox = PageBox(this[0], this[1], this[2], this[3])
}
