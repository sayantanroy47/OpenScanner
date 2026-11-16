// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.DocumentType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth

/**
 * A question typed in plain words, split into what the filters can answer and what is left for the full-text index
 * (M6 6.4, FR-AI-014).
 *
 * "invoices over 500 from IKEA in 2025" becomes three filters (type receipt, amount at least 500, scanned in 2025) and
 * the text "IKEA". The filters are applied to documents, never matched against words, so a filter cannot be defeated by
 * a word that happens not to be in the text.
 *
 * @param raw the query as typed, trimmed.
 * @param text the words the filters did not take, minus filler words such as "from" and "the". Empty when the whole
 *   question was filters.
 * @param filters every filter the rules read, all of which must hold.
 */
data class ParsedQuery(
    val raw: String,
    val text: String,
    val filters: List<SearchFilter>,
) {
    val hasFilters: Boolean get() = filters.isNotEmpty()

    /** True when an amount filter is present, which needs the text of each candidate document to be read. */
    val needsAmounts: Boolean get() = filters.any { it is SearchFilter.AmountBetween }

    /** True when a filter reads the text of each candidate: an amount, or a word left out ("without IKEA"). */
    val needsText: Boolean get() = filters.any { it.readsText }
}

/**
 * The rules that read a question. Pure: today's date is an argument, so a test gives the same answer on every day of the
 * year, and nothing here needs a model. A phrase the rules cannot read stays as words, which the full-text index answers
 * as it always has.
 *
 * **Deliberately narrow.** Each rule is a short phrase with a clear meaning ("last March", "over 500", "in 2025"). A bare
 * number is never a year, and it is an amount only after a bound word ("over", "under", "between"): a search for an invoice
 * number must still find the invoice number.
 *
 * **Extending it.** A new filter is three things: a [SearchFilter] subclass, a branch in [SearchFilter.matches], and a
 * matcher added to [matchers]. Tags and folders (FR-LIB-002) arrive that way with phase 2.1.
 */
object QueryParser {
    fun parse(input: String, today: LocalDate): ParsedQuery {
        val raw = input.trim()
        val scan = Scan(tokenize(raw), today)
        val filters = mutableListOf<SearchFilter>()
        val residual = mutableListOf<String>()
        var index = 0
        while (index < scan.tokens.size) {
            val match = matchers.firstNotNullOfOrNull { matcher -> matcher(scan, index) }
            if (match != null) {
                filters += match.filter
                index += match.consumed
            } else {
                val token = scan.tokens[index]
                if (token.key !in FILLER) residual += token.raw
                index++
            }
        }
        return ParsedQuery(raw = raw, text = residual.joinToString(" "), filters = filters)
    }

    private class Token(val raw: String, val key: String)

    private class Scan(val tokens: List<Token>, val today: LocalDate) {
        fun key(index: Int): String = tokens.getOrNull(index)?.key.orEmpty()
    }

    private class Match(val filter: SearchFilter, val consumed: Int)

    /**
     * Words in quotation marks are literal: a quoted phrase is words for the index even when it reads like a filter, so
     * "last March" in quotes is searched as those two words and not as a date. Their key carries [LITERAL_KEY], which no
     * rule matches and no filler word equals.
     */
    private fun tokenize(input: String): List<Token> {
        val tokens = ArrayList<Token>()
        var inQuote = false
        for (raw in input.split(WHITESPACE).filter { it.isNotEmpty() }) {
            val quotes = raw.count { it in QUOTES }
            val literal = inQuote || quotes > 0
            if (quotes % 2 == 1) inQuote = !inQuote
            val key = raw.lowercase().trim { it in EDGE_PUNCTUATION }
            if (key.isEmpty()) continue
            tokens += Token(raw, if (literal) LITERAL_KEY + key else key)
        }
        return tokens
    }

    /**
     * The rules that make a filter. The order matters: a longer phrase is tried before the shorter words inside it.
     * [exclusion] is not one of them: it asks whether the word after it starts a filter, so it must not ask itself.
     */
    private val filterMatchers: List<(Scan, Int) -> Match?> = listOf(
        this::relativeSpan,
        this::thisOrLastUnit,
        this::dayWord,
        this::yearPhrase,
        this::monthPhrase,
        this::yearRange,
        this::amountBetween,
        this::amountBound,
        this::documentType,
        this::pinnedWord,
    )

    /** Every rule, in the order a question is read: the filters, then the words left out. */
    private val matchers: List<(Scan, Int) -> Match?> = filterMatchers + this::exclusion

    /** "last 7 days", "past 2 months": the N days, weeks, months or years up to and including today. */
    private fun relativeSpan(scan: Scan, i: Int): Match? {
        if (scan.key(i) != "last" && scan.key(i) != "past") return null
        val count = scan.key(i + 1).toIntOrNull()?.takeIf { it in 1..MAX_RELATIVE } ?: return null
        val unit = scan.key(i + 2).removeSuffix("s").takeIf { it in UNITS } ?: return null
        val from = when (unit) {
            "day" -> scan.today.minusDays(count - 1L)
            "week" -> scan.today.minusDays(7L * count - 1)
            "month" -> scan.today.minusMonths(count.toLong()).plusDays(1)
            else -> scan.today.minusYears(count.toLong()).plusDays(1)
        }
        return Match(SearchFilter.ScannedBetween(from, scan.today, phrase(scan, i, 3)), 3)
    }

    /** "this week", "last month", "last year", "previous week". */
    private fun thisOrLastUnit(scan: Scan, i: Int): Match? {
        val word = scan.key(i)
        if (word != "this" && word != "last" && word != "previous") return null
        val unit = scan.key(i + 1).takeIf { it in setOf("week", "month", "year") } ?: return null
        val today = scan.today
        val back = word != "this"
        val (from, to) = when (unit) {
            "week" -> {
                val monday = today.with(DayOfWeek.MONDAY)
                if (back) monday.minusWeeks(1) to monday.minusDays(1) else monday to monday.plusDays(6)
            }

            "month" -> {
                val month = if (back) YearMonth.from(today).minusMonths(1) else YearMonth.from(today)
                month.atDay(1) to month.atEndOfMonth()
            }

            else -> {
                val year = if (back) today.year - 1 else today.year
                LocalDate.of(year, 1, 1) to LocalDate.of(year, 12, 31)
            }
        }
        return Match(SearchFilter.ScannedBetween(from, to, phrase(scan, i, 2)), 2)
    }

    /** "today" and "yesterday". */
    private fun dayWord(scan: Scan, i: Int): Match? = when (scan.key(i)) {
        "today" -> {
            Match(SearchFilter.ScannedBetween(scan.today, scan.today, phrase(scan, i, 1)), 1)
        }

        "yesterday" -> {
            val day = scan.today.minusDays(1)
            Match(SearchFilter.ScannedBetween(day, day, phrase(scan, i, 1)), 1)
        }

        else -> {
            null
        }
    }

    /** "in 2025", "since 2024", "before 2023", "after 2024", "from 2022". A year needs one of these words in front of it. */
    private fun yearPhrase(scan: Scan, i: Int): Match? {
        val word = scan.key(i)
        val year = yearOf(scan.key(i + 1)) ?: return null
        val filter = when (word) {
            "in", "during", "of" -> SearchFilter.ScannedBetween(
                LocalDate.of(year, 1, 1),
                LocalDate.of(year, 12, 31),
                phrase(scan, i, 2),
            )

            "since", "from" -> SearchFilter.ScannedBetween(LocalDate.of(year, 1, 1), null, phrase(scan, i, 2))

            "after" -> SearchFilter.ScannedBetween(LocalDate.of(year + 1, 1, 1), null, phrase(scan, i, 2))

            "before" -> SearchFilter.ScannedBetween(null, LocalDate.of(year - 1, 12, 31), phrase(scan, i, 2))

            else -> return null
        }
        return Match(filter, 2)
    }

    /**
     * "March 2025", "in March", "last March", "this March". A bare month name is a month only with a word in front of it,
     * because "may" is also a modal verb.
     */
    private fun monthPhrase(scan: Scan, i: Int): Match? {
        val prefixed = scan.key(i) in MONTH_PREFIXES
        val j = if (prefixed) i + 1 else i
        val month = MONTHS[scan.key(j)] ?: return null
        val year = yearOf(scan.key(j + 1))
        val today = scan.today
        val (from, to, consumed) = when {
            year != null -> {
                val ym = YearMonth.of(year, month)
                Triple(ym.atDay(1), ym.atEndOfMonth(), j + 2 - i)
            }

            !prefixed -> {
                return null
            }

            else -> {
                val current = YearMonth.from(today)
                val sameYear = YearMonth.of(current.year, month)
                val chosen = when (scan.key(i)) {
                    // "last March" is the most recent March before this month, so it is never this month.
                    "last", "previous" -> if (sameYear.isBefore(current)) sameYear else sameYear.minusYears(1)

                    "this" -> sameYear

                    // "in March" is the most recent March that has happened, this month included.
                    else -> if (sameYear.isAfter(current)) sameYear.minusYears(1) else sameYear
                }
                Triple(chosen.atDay(1), chosen.atEndOfMonth(), j + 1 - i)
            }
        }
        return Match(SearchFilter.ScannedBetween(from, to, phrase(scan, i, consumed)), consumed)
    }

    /** "over 500", "more than 500", "at least 500", "above $1,000": the amount in the text is at least this. */
    private fun amountBound(scan: Scan, i: Int): Match? {
        val word = scan.key(i)
        val (lower, offset) = when {
            word in OVER_WORDS -> true to 1
            (word == "more" || word == "greater") && scan.key(i + 1) == "than" -> true to 2
            word == "at" && scan.key(i + 1) == "least" -> true to 2
            word in UNDER_WORDS -> false to 1
            (word == "less") && scan.key(i + 1) == "than" -> false to 2
            word == "at" && scan.key(i + 1) == "most" -> false to 2
            else -> return null
        }
        val number = parseMoneyWord(scan.tokens.getOrNull(i + offset)?.raw ?: return null) ?: return null
        // "over 2 pages" and "under 10 years" are counts of something, not money.
        if (scan.key(i + offset + 1) in COUNT_UNITS) return null
        val filter = if (lower) {
            SearchFilter.AmountBetween(number, null, phrase(scan, i, offset + 1))
        } else {
            SearchFilter.AmountBetween(null, number, phrase(scan, i, offset + 1))
        }
        return Match(filter, offset + 1)
    }

    /** "between 2020 and 2025": the scanned dates from the first whole year to the last. Four-digit years only, so a sum is never one. */
    private fun yearRange(scan: Scan, i: Int): Match? {
        if (scan.key(i) != "between") return null
        val first = yearOf(scan.key(i + 1)) ?: return null
        if (scan.key(i + 2) != "and") return null
        val last = yearOf(scan.key(i + 3)) ?: return null
        val filter = SearchFilter.ScannedBetween(
            LocalDate.of(minOf(first, last), 1, 1),
            LocalDate.of(maxOf(first, last), 12, 31),
            phrase(scan, i, 4),
        )
        return Match(filter, 4)
    }

    /** "between 100 and 500". */
    private fun amountBetween(scan: Scan, i: Int): Match? {
        if (scan.key(i) != "between") return null
        val low = parseMoneyWord(scan.tokens.getOrNull(i + 1)?.raw ?: return null) ?: return null
        if (scan.key(i + 2) != "and") return null
        val high = parseMoneyWord(scan.tokens.getOrNull(i + 3)?.raw ?: return null) ?: return null
        if (scan.key(i + 4) in COUNT_UNITS) return null
        return Match(SearchFilter.AmountBetween(minOf(low, high), maxOf(low, high), phrase(scan, i, 4)), 4)
    }

    /** "invoices", "receipts", "passport", "id card", "business cards", "qr code". The type is what the word names. */
    private fun documentType(scan: Scan, i: Int): Match? {
        val first = scan.key(i)
        val second = scan.key(i + 1).removeSuffix("s")
        TWO_WORD_TYPES.firstOrNull { (word, next, _) -> first == word && second == next }?.let { (_, _, type) ->
            return Match(SearchFilter.OfType(type, phrase(scan, i, 2)), 2)
        }
        val type = SINGLE_WORD_TYPES[first.removeSuffix("s")] ?: return null
        if (leadsOwnPhrase(scan, i)) return null
        return Match(SearchFilter.OfType(type, phrase(scan, i, 1)), 1)
    }

    /**
     * "table of contents", "book a meeting": the type word heads a phrase of its own, so it is words for the index and not a
     * filter. A type word followed by a filter, a name or the end of the question is still the type: "invoices over 500",
     * "receipts from IKEA", "bill for the plumber".
     */
    private fun leadsOwnPhrase(scan: Scan, i: Int): Boolean {
        if (scan.key(i + 1) !in PHRASE_LINKS) return false
        // "table of 2025" and "table of March" are a date filter on the question, as they are anywhere else.
        if (yearPhrase(scan, i + 1) != null || monthPhrase(scan, i + 1) != null) return false
        val next = scan.tokens.getOrNull(i + 2)?.key.orEmpty()
        return next.isNotEmpty() && next !in FILLER
    }

    private fun pinnedWord(scan: Scan, i: Int): Match? = when (scan.key(i)) {
        "pinned", "favourite", "favourites", "favorite", "favorites", "starred" -> {
            Match(SearchFilter.Pinned(phrase(scan, i, 1)), 1)
        }

        else -> {
            null
        }
    }

    /**
     * "without IKEA", "not IKEA", "-IKEA": the document must not contain the word, in its title or its text (A9d-018).
     *
     * A word that starts a filter is not left out, so the filter keeps the meaning it had: "not pinned" is the words "not" and the
     * pinned filter. A quoted word is always the words, as a quoted phrase is everywhere else.
     */
    private fun exclusion(scan: Scan, i: Int): Match? {
        val token = scan.tokens.getOrNull(i) ?: return null
        val (wordToken, consumed) = when {
            token.raw.length > 1 && token.raw.startsWith("-") -> token to 1
            token.key == "without" || token.key == "not" -> (scan.tokens.getOrNull(i + 1) ?: return null) to 2
            else -> return null
        }
        val word = (if (consumed == 1) token.raw.substring(1) else wordToken.raw)
            .trim { it in EDGE_PUNCTUATION || it in QUOTES }
        if (word.isEmpty() || !word.first().isLetterOrDigit() || word.lowercase() in FILLER) return null
        val quoted = wordToken.key.startsWith(LITERAL_KEY)
        if (!quoted && startsFilter(word, scan.today)) return null
        return Match(SearchFilter.Exclude(word, phrase(scan, i, consumed)), consumed)
    }

    /** True when [word], read alone, is one a filter rule takes: a kind of document, a month, a year, a day, "pinned". */
    private fun startsFilter(word: String, today: LocalDate): Boolean {
        val alone = Scan(listOf(Token(word, word.lowercase())), today)
        return filterMatchers.any { matcher -> matcher(alone, 0) != null }
    }

    /** The words as typed, joined back together, so a chip can say what produced it. */
    private fun phrase(scan: Scan, start: Int, count: Int): String =
        (start until start + count).mapNotNull { scan.tokens.getOrNull(it)?.raw }.joinToString(" ")

    private fun yearOf(key: String): Int? =
        if (key.length == 4) key.toIntOrNull()?.takeIf { it in MIN_YEAR..MAX_YEAR } else null

    /** A money word the user typed: "500", "$500", "1,200.50". Null when the word is not a number. */
    private fun parseMoneyWord(raw: String): Double? {
        val core = raw.trim { it in EDGE_PUNCTUATION || it in CURRENCY }
        if (core.isEmpty() || !core.first().isDigit()) return null
        if (!core.all { it.isDigit() || it == '.' || it == ',' }) return null
        return MoneyText.parse(core)
    }

    private const val MIN_YEAR = 1900
    private const val MAX_YEAR = 2100
    private const val MAX_RELATIVE = 3650

    private val WHITESPACE = Regex("\\s+")
    private const val EDGE_PUNCTUATION = ".,;:!?\"'()[]{}<>"
    private const val QUOTES = "\"“”„"
    private const val LITERAL_KEY = "\u0000"
    private const val CURRENCY = "\$£€¥"

    private val UNITS = setOf("day", "week", "month", "year")

    /** Words that count things, so a number before one is a count ("over 2 pages"), not an amount of money. */
    private val COUNT_UNITS = setOf(
        "day", "days", "week", "weeks", "month", "months", "year", "years", "hour", "hours", "minute", "minutes",
        "page", "pages", "item", "items", "time", "times", "document", "documents", "scan", "scans", "file", "files",
        "word", "words", "line", "lines", "copy", "copies",
    )
    private val OVER_WORDS = setOf("over", "above", "exceeding")
    private val UNDER_WORDS = setOf("under", "below")
    private val MONTH_PREFIXES = setOf("in", "of", "during", "last", "this", "previous")

    /** The words that join a type word to the phrase it heads: "table of contents", "book a meeting". */
    private val PHRASE_LINKS = setOf("of", "a", "an", "the")

    private val MONTHS: Map<String, Month> = buildMap {
        Month.entries.forEach { month ->
            val name = month.name.lowercase()
            put(name, month)
            put(name.take(3), month)
        }
        put("sept", Month.SEPTEMBER)
    }

    private val SINGLE_WORD_TYPES: Map<String, DocumentType> = mapOf(
        "receipt" to DocumentType.RECEIPT,
        "invoice" to DocumentType.RECEIPT,
        "bill" to DocumentType.RECEIPT,
        "passport" to DocumentType.PASSPORT,
        "book" to DocumentType.BOOK,
        "whiteboard" to DocumentType.WHITEBOARD,
        "photo" to DocumentType.PHOTO,
        "picture" to DocumentType.PHOTO,
        "photograph" to DocumentType.PHOTO,
        "table" to DocumentType.TABLE,
        "spreadsheet" to DocumentType.TABLE,
        "evidence" to DocumentType.EVIDENCE,
        "barcode" to DocumentType.BARCODE,
    )

    /** First word, second word (singular, so "cards" and "card" both match), and the type. */
    private val TWO_WORD_TYPES: List<Triple<String, String, DocumentType>> = listOf(
        Triple("business", "card", DocumentType.BUSINESS_CARD),
        Triple("id", "card", DocumentType.ID_CARD),
        Triple("identity", "card", DocumentType.ID_CARD),
        Triple("qr", "code", DocumentType.BARCODE),
    )

    /**
     * Words that carry no meaning in a search and are dropped from the text the index sees. "over", "last" and the
     * other words of a phrase are here too, for the case where a phrase did not match and only its words are left.
     */
    private val FILLER = setOf(
        "a", "an", "the", "of", "in", "on", "at", "from", "with", "about", "my", "me", "i", "we", "our", "show", "find",
        "get", "all", "any", "some", "that", "which", "is", "are", "was", "were", "be", "it", "please", "and", "or",
        "to", "by", "for", "what", "when", "where", "how", "much", "many", "documents", "document", "docs", "doc",
        "scans", "scan", "files", "file", "pages", "page", "items", "things", "want", "need", "do", "does", "did",
        "have", "has", "had", "during", "since", "after", "before", "over", "under", "above", "below", "than", "least",
        "most", "more", "greater", "less", "between", "last", "this", "previous", "past", "around", "exceeding",
    )
}
