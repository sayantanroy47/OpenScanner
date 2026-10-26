// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.DocumentType
import java.time.LocalDate

/**
 * One condition a document must meet to be in a result (M6 6.4, FR-AI-014).
 *
 * Every filter is about the *document*: when it was scanned, what kind it is, whether it is pinned, and the amounts
 * printed in its text. [source] is the words that produced the filter, kept so a filter can be shown as a chip the person
 * can read and can be removed.
 *
 * The set is closed on purpose: [matches] is exhaustive, so a new filter cannot be added without deciding how it is
 * matched. Tags and folders (FR-LIB-002) will be added here with phase 2.1.
 */
sealed interface SearchFilter {
    val source: String

    /** True when the subject meets this condition. */
    fun matches(subject: SearchSubject): Boolean

    /**
     * Scanned between two dates, both inclusive. Either bound may be open. "Scanned" means the document's creation date:
     * the one the library already shows, and the only date every document has.
     */
    data class ScannedBetween(
        val from: LocalDate?,
        val to: LocalDate?,
        override val source: String,
    ) : SearchFilter {
        override fun matches(subject: SearchSubject): Boolean =
            (from == null || !subject.scannedOn.isBefore(from)) && (to == null || !subject.scannedOn.isAfter(to))
    }

    /** Of one kind, as the capture recorded it. */
    data class OfType(
        val type: DocumentType,
        override val source: String,
    ) : SearchFilter {
        override fun matches(subject: SearchSubject): Boolean = subject.docType == type
    }

    /**
     * Has an amount in its text within the bounds, both inclusive. "over 500" is a minimum; "under 500" a maximum; "between
     * 100 and 500" both. The amounts are read from the document's recognised text by [MoneyText.amountsIn].
     */
    data class AmountBetween(
        val min: Double?,
        val max: Double?,
        override val source: String,
    ) : SearchFilter {
        override fun matches(subject: SearchSubject): Boolean = subject.amounts.any { amount ->
            (min == null || amount >= min) && (max == null || amount <= max)
        }
    }

    /** Pinned in the library. */
    data class Pinned(
        override val source: String,
    ) : SearchFilter {
        override fun matches(subject: SearchSubject): Boolean = subject.pinned
    }
}

/**
 * What a filter is matched against: one document, with the facts the filters ask about.
 *
 * [amounts] is empty unless the query has an amount filter, because reading every document's text for a query that does
 * not need it would cost a scan of the whole index for nothing.
 */
data class SearchSubject(
    val documentId: String,
    val title: String,
    val docType: DocumentType,
    val pinned: Boolean,
    val scannedOn: LocalDate,
    val amounts: List<Double> = emptyList(),
)

/** True when a subject meets every filter of the query. A query with no filters accepts everything. */
fun ParsedQuery.accepts(subject: SearchSubject): Boolean = filters.all { it.matches(subject) }

/** Reads and reads back money: the amounts a person types, and the amounts printed on a page. */
object MoneyText {
    /**
     * Amounts that appear in a page's text.
     *
     * An amount is a number with a currency sign, with thousands separators, or with a decimal part. A plain integer is not
     * counted, because a plain integer is as likely to be a date, a code or a page number, and counting those would make
     * "over 500" match every document with a long number in it.
     */
    fun amountsIn(text: String): List<Double> = AMOUNT_IN_TEXT.findAll(text)
        .mapNotNull { parse(it.value.trimEnd('.', ',')) }
        .toList()

    /**
     * The value of a number written with separators: "1,234.56", "1.234,56", "$500", "500.". The last separator followed by
     * one or two digits is the decimal point; any other separator is a thousands mark. Null when there are no digits.
     */
    fun parse(text: String): Double? {
        val digits = text.filter { it.isDigit() || it == '.' || it == ',' }
        if (digits.none { it.isDigit() }) return null
        val last = digits.indexOfLast { it == '.' || it == ',' }
        val decimals = if (last >= 0) digits.length - last - 1 else 0
        return if (last >= 0 && decimals in 1..2) {
            val whole = digits.substring(0, last).filter { it.isDigit() }.ifEmpty { "0" }
            val fraction = digits.substring(last + 1)
            "$whole.$fraction".toDoubleOrNull()
        } else {
            digits.filter { it.isDigit() }.toDoubleOrNull()
        }
    }

    private val AMOUNT_IN_TEXT = Regex("""[\$£€¥]\s?\d[\d.,]*|\d{1,3}(?:[.,]\d{3})+(?:[.,]\d{1,2})?|\d+[.,]\d{1,2}(?!\d)""")
}
