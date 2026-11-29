// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.correspondent

import app.openscanner.core.model.findAllIn
import java.text.Normalizer
import java.util.Locale

/**
 * An IBAN read from a document's text (M6 6.1-04, FR-AI-006). Only an IBAN whose mod-97 check passes is kept (ISO 13616): a
 * sequence of letters and digits that happens to start with two letters and two digits is not a bank account.
 */
data class FoundIban(val value: String)

object Iban {
    /** Candidates in upper-cased text: two letters, two digits, then groups of up to four characters, spaces allowed. */
    private val CANDIDATE = Regex("""\b[A-Z]{2}\d{2}(?: ?[A-Z0-9]{4}){2,7}(?: ?[A-Z0-9]{1,4})?\b""")

    /** The IBAN with its spaces removed and its letters upper-cased. */
    fun normalise(raw: String): String = raw.replace(" ", "").uppercase(Locale.ROOT)

    /** True when [raw] is a well-formed IBAN whose mod-97 remainder is 1. */
    fun isValid(raw: String): Boolean {
        val iban = normalise(raw)
        if (iban.length !in 15..34) return false
        if (!Regex("""[A-Z]{2}\d{2}[A-Z0-9]+""").matches(iban)) return false
        val rearranged = iban.substring(4) + iban.substring(0, 4)
        var remainder = 0
        for (ch in rearranged) {
            remainder = if (ch.isDigit()) {
                (remainder * 10 + (ch - '0')) % 97
            } else {
                (remainder * 100 + (ch - 'A' + 10)) % 97
            }
        }
        return remainder == 1
    }

    /**
     * The valid IBANs in [text], in the order they appear, each once. The candidate pattern is greedy, so a word that follows an IBAN
     * on the same line can be taken into it; the longest prefix of the candidate that passes mod-97 is the IBAN.
     */
    fun find(text: String): List<FoundIban> {
        val upper = text.uppercase(Locale.ROOT)
        return CANDIDATE.findAllIn(upper)
            .mapNotNull { match ->
                val compact = normalise(match.value)
                (compact.length downTo MIN_LENGTH).asSequence()
                    .map { compact.take(it) }
                    .firstOrNull { candidate -> isValid(candidate) }
            }
            .distinct()
            .map(::FoundIban)
            .toList()
    }

    private const val MIN_LENGTH = 15
}

/** A tax identifier read from a labelled place in the text. [kind] says which format matched. */
data class FoundTaxId(val kind: TaxIdChecks.Kind, val value: String)

/**
 * Tax IDs (VAT, GST, EIN) read from the text, where a label names them (FR-AI-006).
 *
 * The check is the format a country publishes, not the national check digit: an EU VAT number is checked for its country prefix
 * and length, a German one for its nine digits, an Indian GSTIN for its fifteen-character layout, a US EIN for its nine digits. A
 * number in the wrong format is not a tax ID and is not kept.
 */
object TaxIds {
    private val LABELLED = Regex(
        """(?iu)\b(?:VAT|USt-?IdNr|UST-IdNr|MwSt|TVA|IVA|BTW|GSTIN|GST|Tax\s?ID|TIN|EIN|Steuernummer|Steuer-?Nr|NIF|P\.?IVA)\b\.?""" +
            """\s*(?:no\.?|nr\.?|number|num\.?|id|#)?\s*[:#.]?\s*([A-Za-z0-9][A-Za-z0-9 ./-]{4,20}[A-Za-z0-9])""",
    )

    private val VAT_SHAPE = Regex("""(DE|FR|IT|ES|NL|BE|GB)[0-9A-Z]{8,13}""")
    private val GSTIN = Regex("""\d{2}[A-Z]{5}\d{4}[A-Z][A-Z0-9]Z[A-Z0-9]""")
    private val EIN = Regex("""\d{2}-?\d{7}""")

    fun find(text: String): List<FoundTaxId> {
        val found = LinkedHashSet<FoundTaxId>()
        LABELLED.findAllIn(text).forEach { match ->
            val label = match.value.substringBefore(match.groupValues[1]).lowercase(Locale.ROOT)
            // A tax ID is written in capitals and digits, and may be grouped in spaces. The value stops at the first word with a
            // lower-case letter, which is where the sentence after it starts. Of the groupings that have a published format, the longest wins.
            val tokens = match.groupValues[1].split(' ')
                .takeWhile { token -> token.none(Char::isLowerCase) }
                .filter { it.isNotEmpty() }
            // Dots and slashes are printed as separators too ("DE 136.695.976"); the check runs on the digits and letters alone.
            val candidates = tokens.indices.map { end ->
                tokens.subList(0, end + 1).joinToString("").replace(".", "").replace("/", "").uppercase(Locale.ROOT)
            }
            candidates.asReversed().firstNotNullOfOrNull { classify(label, it) }?.let(found::add)
        }
        return found.toList()
    }

    private fun classify(label: String, value: String): FoundTaxId? = when {
        VAT_SHAPE.matches(value) -> {
            TaxIdChecks.vat(value)?.let { FoundTaxId(it, value) }
        }

        GSTIN.matches(value) && TaxIdChecks.gstin(value) -> {
            FoundTaxId(TaxIdChecks.Kind.INDIAN_GST, value)
        }

        label.contains("ein") && EIN.matches(value) && TaxIdChecks.usEinPrefixValid(value.replace("-", "")) -> {
            FoundTaxId(TaxIdChecks.Kind.US_EIN, value.replace("-", ""))
        }

        else -> {
            null
        }
    }
}

/**
 * The key a correspondent is matched on (FR-AI-006): lower-cased letters and digits, with the company word at the end taken off, so
 * "Acme Ltd", "ACME Limited" and "Acme, Ltd." are one correspondent. Diacritics are folded ("Müller" and "Muller" are one), and the
 * dots of an abbreviation are dropped ("S.A.S." is "SAS").
 */
object CorrespondentKey {
    private val LEGAL_ENDINGS: Set<String> = setOf(
        "ltd", "limited", "llc", "inc", "incorporated", "plc", "corp", "corporation", "co", "company", "gmbh", "ag", "kg", "ug",
        "sarl", "sas", "sa", "srl", "spa", "bv", "nv", "ab", "oy", "as", "pty", "pvt", "llp", "lp",
    )

    /** A full stop between two letters: the dots of an abbreviation such as S.A.S. or S.p.A. */
    private val DOT_IN_ABBREVIATION = Regex("""(?<=\p{L})\.(?=\p{L})""")
    private val COMBINING_MARK = Regex("""\p{M}+""")
    private val NOT_LETTER_OR_DIGIT = Regex("""[^\p{L}\p{Nd}]+""")

    /** The key of [name], as the correspondents are stored and looked up. */
    fun of(name: String): String {
        val folded = Normalizer.normalize(name.lowercase(Locale.ROOT).replace("ß", "ss"), Normalizer.Form.NFD)
            .replace(COMBINING_MARK, "")
            .replace(DOT_IN_ABBREVIATION, "")
        return keyFrom(folded)
    }

    /**
     * The key [name] had before diacritics were folded and abbreviation dots were dropped. Correspondents stored by an earlier build
     * carry this key, so a lookup that misses on [of] tries it too, and the stored correspondent is found without a migration.
     */
    fun legacyOf(name: String): String = keyFrom(name.lowercase(Locale.ROOT))

    private fun keyFrom(text: String): String {
        val words = text
            .replace(NOT_LETTER_OR_DIGIT, " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() }
            .toMutableList()
        while (words.size > 1 && words.last() in LEGAL_ENDINGS) words.removeAt(words.lastIndex)
        return words.joinToString(" ")
    }
}
