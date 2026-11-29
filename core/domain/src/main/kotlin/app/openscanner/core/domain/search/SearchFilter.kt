// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.findAllIn
import java.text.Normalizer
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

    /**
     * Has none of [term] in its title or its text: "without IKEA", "not IKEA", "-IKEA" (A9d-018). The word is matched as the search
     * folds text (no capitals, no accents), and counts only where a word starts with it ([WordText.startsAWord]), so "ikea" also leaves out
     * "IKEAs" but "rent" leaves out "rental", not "current". A subject whose text was never read is left out, as an amount filter leaves it out.
     *
     * [SearchSubject.foundWords] holds the excluded words that start a word of the title or text; the rule is applied where it is read
     * (NaturalSearch), so this only checks membership.
     */
    data class Exclude(
        val term: String,
        override val source: String,
    ) : SearchFilter {
        override fun matches(subject: SearchSubject): Boolean {
            val found = subject.foundWords ?: return false
            return WordText.fold(term) !in found
        }
    }
}

/** True for a filter that can only be decided from the text of a document, so the text of each candidate must be read. */
internal val SearchFilter.readsText: Boolean
    get() = this is SearchFilter.AmountBetween || this is SearchFilter.Exclude

/**
 * What a filter is matched against: one document, with the facts the filters ask about.
 *
 * [amounts] and [foundWords] are empty unless the query has a filter that reads text, because reading every document's text for a
 * query that does not need it would cost a scan of the whole index for nothing. [foundWords] is null when the text was not read at all,
 * and an exclusion then leaves the document out, as an amount filter does.
 *
 * @param foundWords the excluded words the title or text holds, folded by [WordText.fold].
 */
data class SearchSubject(
    val documentId: String,
    val title: String,
    val docType: DocumentType,
    val pinned: Boolean,
    val scannedOn: LocalDate,
    val amounts: List<Double> = emptyList(),
    val foundWords: Set<String>? = null,
)

/** True when a subject meets every filter of the query. A query with no filters accepts everything. */
fun ParsedQuery.accepts(subject: SearchSubject): Boolean = filters.all { it.matches(subject) }

/** How the search reads words: without capitals and without accents, as the word index folds them (A9d-018). */
object WordText {
    private val MARKS = Regex("\\p{Mn}+")

    /** [text] lower-cased, with its accents taken off. */
    fun fold(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")

    /**
     * True when [term] starts a word of [folded] (both folded by [fold]): it is at the start of the text, or follows a character that is
     * neither a letter nor a digit. "rent" starts "rent", "rents" and "rental", not "current" or "parent" (A9d-018).
     */
    fun startsAWord(folded: String, term: String): Boolean {
        if (term.isEmpty()) return false
        var at = folded.indexOf(term)
        while (at >= 0) {
            if (at == 0 || !folded[at - 1].isLetterOrDigit()) return true
            at = folded.indexOf(term, at + 1)
        }
        return false
    }
}

/** Reads and reads back money: the amounts a person types, and the amounts printed on a page. */
object MoneyText {
    /**
     * Amounts that appear in a page's text.
     *
     * An amount is a number with a currency sign, with thousands separators, or with a decimal part. A plain integer is not
     * counted, because a plain integer is as likely to be a date, a code or a page number, and counting those would make
     * "over 500" match every document with a long number in it.
     */
    fun amountsIn(text: String): List<Double> = AMOUNT_IN_TEXT.findAllIn(text)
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

    /** The words that name a total. A whole number right after one of them is read as its amount (A9d-020). */
    private val TOTAL_WORD =
        """(?i:\b(?:total\s+ttc|total|amount|sum|balance|gesamt|summe|betrag|montant|totale|importe|saldo)\b)"""

    /** The words that follow a count ("Total 3 pages"): a number before one of them is a count, not money. */
    private val COUNT_WORD = """(?i:(?:pages?|items?|copies|days?|years?|months?|documents?)\b)"""

    /**
     * A number grouped in threes by spaces, as French and Czech write thousands ("1 200", "1 200,50"). The separator is any space
     * separator (`\p{Zs}`: a space, a no-break space, a narrow no-break space). Read only beside a currency sign or code, or after a
     * total word, so a phone number or a code of digits is not money.
     */
    private val SPACE_GROUPED = """\d{1,3}(?:\p{Zs}\d{3})+(?:[.,]\d{1,2})?"""

    /** The currency codes written beside an amount ("EUR 1 200", "1 200 EUR"). */
    private val CURRENCY_CODE = """(?:EUR|USD|GBP|INR|CHF)"""

    /**
     * A currency-signed number, a whole number written before its currency sign ("500 €"), a number with thousands marks, or a number with
     * a one- or two-digit decimal part. The last two are not part of a longer dotted run, so a date such as "24.10.2025" or a version such as
     * "1.2.3" is not read as the amount "24.10".
     *
     * The fourth form is a whole number that comes straight after a total word ("TOTAL 500", "Amount: 500"). It is not read when it is
     * a year (1900 to 2099), when it is part of a date or a code ("TOTAL 24.10.2025", "TOTAL 2025-01"), or when a count word follows it.
     */
    private val AMOUNT_IN_TEXT = Regex(
        // A space-grouped number in front of a sign or code: "€ 1 200,50", "EUR 1 200".
        """(?:[\$£€¥]\s?|\b""" + CURRENCY_CODE + """\s?)""" + SPACE_GROUPED + """(?![\d]|[.,]\d)""" +
            """|[\$£€¥]\s?\d[\d.,]*""" +
            """|(?<![\d.,])\d{1,3}(?:[.,]\d{3})+(?:[.,]\d{1,2})?(?![\d]|[.,]\d)""" +
            """|(?<![\d.,])\d+[.,]\d{1,2}(?![\d]|[.,]\d)""" +
            // A space-grouped number after which a sign or code follows: "1 200,50 €", "1 200 EUR".
            """|(?<![\d.,])""" + SPACE_GROUPED + """(?![\d]|[.,]\d)(?=\s?(?:[\$£€¥]|""" + CURRENCY_CODE + """\b))""" +
            // A whole number in front of a currency sign ("500 €", "Paid 1200€"): without this the amount is not read at all.
            """|(?<![\d.,])\d+(?=\s?[\$£€¥])""" +
            // A space-grouped number straight after a total word: "TOTAL 1 200,50".
            """|""" + TOTAL_WORD + """[:=]?[ \t]*(?<![\d.,])""" + SPACE_GROUPED + """(?![\d]|[.,]\d)(?![ \t]*""" +
            COUNT_WORD + ")" +
            """|""" +
            TOTAL_WORD +
            """[:=]?[ \t]*(?!(?:19|20)\d\d(?!\d))(?<![\d.,])\d+(?![\d]|[.,/\-:]\d)(?![ \t]*""" +
            COUNT_WORD +
            ")",
    )
}
