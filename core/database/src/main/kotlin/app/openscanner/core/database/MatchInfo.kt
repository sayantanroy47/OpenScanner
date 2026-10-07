// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import kotlin.math.ln

/**
 * FTS4's `matchinfo` blob, decoded into a score (ARD 11).
 *
 * FTS4 has no `bm25()` function, so a ranked search has to do the arithmetic itself. The blob's format
 * is fixed: a header of `pcx`, `pce` and `ncol` as four-byte little-endian integers, then three arrays
 * of `(pcx * ncol)` or `(pcx * pce)` entries - the per-column phrase counts, the per-row global hit
 * counts, and the per-column hit counts.
 *
 * Decoding it in Kotlin rather than in SQL is a deliberate split: the ranking formula is the part with
 * a judgement in it (how much a title hit is worth against a body hit, how much a rare term is worth
 * against a common one) and it can be tested exhaustively without a database. SQL gets the candidate
 * set; this decides the order.
 *
 * The score is **lower is better**, matching FTS5's `bm25()` so the two are interchangeable at the call
 * site if the tokenizer constraint ever lifts.
 */
object MatchInfo {
    /**
     * Where each column sits in the blob's per-column arrays.
     *
     * The order matches the entity's field order, which is the order Room writes the `CREATE VIRTUAL
     * TABLE` in: `pageId`, `documentId`, `text`, `title`. Getting this wrong would weight the page id
     * above the page's text, which is why it is named here rather than written as a bare index.
     */
    const val COLUMN_PAGE_ID = 0
    const val COLUMN_DOCUMENT_ID = 1
    const val COLUMN_TEXT = 2
    const val COLUMN_TITLE = 3

    /**
     * How much a hit in each column is worth.
     *
     * A title match means the document is *about* the query; a body match means it merely contains it.
     * The ratio is what makes searching "invoice" put the document called "Invoice" above the receipt
     * that happens to mention one.
     */
    private val COLUMN_WEIGHTS = doubleArrayOf(0.0, 0.0, 1.0, 4.0)

    /**
     * The blob's score for one row.
     *
     * A weighted, length-normalised sum, which is the classic `tf-idf` shape: a term that appears in
     * few rows is worth more than one that appears in many, and a long page is not rewarded for being
     * long. Returns [Double.MAX_VALUE] for a blob it cannot read, so an undecodable row sorts last
     * rather than first.
     */
    fun decode(blob: ByteArray): Double {
        val header = headerOf(blob) ?: return Double.MAX_VALUE
        val (phraseCount, columnCount) = header
        if (phraseCount <= 0 || columnCount <= 0) return Double.MAX_VALUE

        val offsetOfHits = HEADER_BYTES
        val offsetOfGlobalHits = offsetOfHits + phraseCount * columnCount * INT_BYTES
        val offsetOfRowLengths = offsetOfGlobalHits + phraseCount * INT_BYTES
        if (offsetOfRowLengths + columnCount * INT_BYTES > blob.size) return Double.MAX_VALUE

        val totalLength = (0 until columnCount).sumOf { column -> intAt(blob, offsetOfRowLengths + column * INT_BYTES) }
        if (totalLength <= 0) return Double.MAX_VALUE

        var score = 0.0
        for (phrase in 0 until phraseCount) {
            // A phrase appearing in many rows across the whole table is a common phrase, and a common
            // phrase tells a searcher less. This is the "idf" half of the measure.
            val globalHits = intAt(blob, offsetOfGlobalHits + phrase * INT_BYTES)
            val inverseDocumentFrequency = ln(1.0 + (ROW_COUNT_FOR_IDF / (globalHits + 1.0).toDouble()))

            for (column in 0 until columnCount) {
                val hits = intAt(blob, offsetOfHits + (phrase * columnCount + column) * INT_BYTES)
                if (hits <= 0) continue
                val weight = COLUMN_WEIGHTS.getOrElse(column) { 1.0 }
                if (weight == 0.0) continue
                val length = intAt(blob, offsetOfRowLengths + column * INT_BYTES).coerceAtLeast(1)
                // Term frequency, damped so a page that repeats a word twenty times does not win on
                // repetition alone, then normalised by the column's own length.
                val termFrequency = hits.toDouble() / (hits + LENGTH_DAMPING)
                score += weight * inverseDocumentFrequency * termFrequency / (1.0 + ln(1.0 + length.toDouble()))
            }
        }
        // Negated so that lower is better, which is what the caller's ORDER BY expects and what FTS5's
        // bm25() returns. The two therefore sort identically.
        return if (score == 0.0) 0.0 else -score
    }

    /** The blob's `(pcx, pce, ncol)`, or null when it is too short or malformed. */
    private fun headerOf(blob: ByteArray): Pair<Int, Int>? {
        if (blob.size < HEADER_BYTES) return null
        val phraseCount = intAt(blob, 0)
        val columnCount = intAt(blob, 2 * INT_BYTES)
        if (phraseCount < 0 || columnCount < 0) return null
        // A guard against a corrupt blob claiming a size that would make the offsets overflow.
        if (phraseCount > MAX_PHRASES || columnCount > MAX_COLUMNS) return null
        return phraseCount to columnCount
    }

    /** A four-byte little-endian integer, which is the byte order SQLite writes. */
    private fun intAt(blob: ByteArray, offset: Int): Int {
        if (offset + INT_BYTES > blob.size) return 0
        return (blob[offset].toInt() and 0xFF) or
            ((blob[offset + 1].toInt() and 0xFF) shl 8) or
            ((blob[offset + 2].toInt() and 0xFF) shl 16) or
            ((blob[offset + 3].toInt() and 0xFF) shl 24)
    }

    /**
     * Which column a hit came from, for the "matched in title" badge.
     *
     * Read from the same blob the score comes from, so the badge and the ranking can never disagree.
     */
    fun matchedColumns(blob: ByteArray): Set<Int> {
        val header = headerOf(blob) ?: return emptySet()
        val (phraseCount, columnCount) = header
        if (phraseCount <= 0 || columnCount <= 0) return emptySet()
        val offsetOfHits = HEADER_BYTES
        if (offsetOfHits + phraseCount * columnCount * INT_BYTES > blob.size) return emptySet()
        val columns = mutableSetOf<Int>()
        for (phrase in 0 until phraseCount) {
            for (column in 0 until columnCount) {
                val hits = intAt(blob, offsetOfHits + (phrase * columnCount + column) * INT_BYTES)
                if (hits > 0) columns += column
            }
        }
        return columns
    }

    private const val INT_BYTES = 4
    private const val HEADER_BYTES = 3 * INT_BYTES

    /**
     * The row count the idf term is measured against.
     *
     * FTS4's blob does not carry the table's row count, so a constant stands in. It is a constant
     * rather than the real count because the real count would make a document's *score* change when an
     * unrelated document is added, which would make a saved search's order unstable. 1000 is the scale
     * at which a term stops being rare, and it is the one number here that is a choice rather than a
     * derivation.
     */
    private const val ROW_COUNT_FOR_IDF = 1000.0

    /** How quickly term frequency saturates; 1.2 is the classic BM25 value. */
    private const val LENGTH_DAMPING = 1.2

    private const val MAX_PHRASES = 64
    private const val MAX_COLUMNS = 32
}
