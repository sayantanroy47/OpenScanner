// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

/**
 * The bars recognised text must clear before the app shows it as a document's own words: the library's subtitle, the
 * `{firstline}` naming token, and a name taken from the first line (A3-004, A9b-001, A14; review round 3). One place, so the
 * three gates cannot drift apart.
 *
 * Measured on 24 photographed Mendeley pages (A3, round 3): the junk lines read from a Persian flyer reached a mean word
 * confidence of 0.876, while real Latin lines were mostly at 0.9 or more.
 */
object TextTrust {
    /** The mean recogniser confidence (0 to 1) of a line's judged words for the line to be shown as the document's first line. */
    const val LINE_MIN_MEAN_CONFIDENCE: Float = 0.9f

    /** The confidence every judged word of such a line needs on its own: the recogniser's "unsure" bar. */
    const val WORD_MIN_CONFIDENCE: Float = 0.8f

    /**
     * The mean confidence a whole page needs before its text gives the library's subtitle, when only the page's mean is stored
     * (the subtitle is read from the stored page text, which keeps no per-word confidence).
     */
    const val PAGE_MIN_CONFIDENCE: Float = 0.8f

    /** The fewest letters a word needs to be judged, and a line needs to be a line at all ("I", "|:" are fragments). */
    const val MIN_LETTERS: Int = 3

    /** Room for float rounding when a mean of values stored as floats is compared with a bar. */
    const val ROUNDING: Float = 1e-4f
}
