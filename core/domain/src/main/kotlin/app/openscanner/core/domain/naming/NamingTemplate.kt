// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.model.findAllIn
import app.openscanner.core.model.replaceEach
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * What the naming template can say about a document (FR-AI-003).
 *
 * Every field is optional: a template is written for the documents it will meet, and a document with no date or no issuer
 * still gets a name, from the parts it does have. [type] is always null until the document-type classifier exists (FR-AI-001):
 * `{type}` then resolves to nothing and a fallback picks the next part, so no name ever says a type the app did not read.
 */
data class NamingFacts(
    val date: LocalDate? = null,
    val issuer: String? = null,
    val title: String? = null,
    /**
     * The first line of the page's text, for documents with no title read from them. A line that is not a usable name (see
     * [NamingTemplate.isUsableFirstLine]) is left out by the template, so an OCR fragment never becomes the name.
     */
    val firstLine: String? = null,
    val type: String? = null,
)

/**
 * The token template that names a document when it is saved (FR-AI-003, M1 2.3-01).
 *
 * A template is text with tokens in braces:
 *
 * - `{date}` or `{date:<pattern>}`: the document date. A pattern is a java.time pattern (`yyyy-MM-dd`, `d MMM yyyy`), or one
 *   of the locale-aware styles `short`, `medium`, `long` and `full`, which print the date the way the device's language does.
 * - `{issuer}`, `{title}`, `{firstline}`, `{type}`: the text parts, as read from the document.
 * - `{counter}` or `{counter:<width>}`: the first number from 1 that makes the name unused among the other documents, padded to
 *   [width] digits when one is given.
 * - `{a|b|c}`: the first of the tokens with a value. This is the fallback: `{type|issuer|title}` uses the issuer when there is no
 *   type.
 *
 * A token with no value resolves to nothing, and the separators left around it are tidied: `2026-10-17 - ` becomes `2026-10-17`.
 * An unknown token is an error the editor shows, and it resolves to nothing if a template containing one is used anyway. The
 * result is made safe for a filename, because a document name is also a file name when it is exported.
 */
object NamingTemplate {
    /** The template a new install names documents with: the date, then the issuer or the title. */
    const val DEFAULT: String = "{date:yyyy-MM-dd} {issuer|title|firstline}"

    /** The date pattern a `{date}` without an argument, and a pattern that cannot be used, fall back to. */
    const val DEFAULT_DATE_PATTERN: String = "yyyy-MM-dd"

    /** The highest number `{counter}` tries before it gives up on a name. */
    const val MAX_COUNTER: Int = 999

    /** The fewest letters a first line needs to name a document, and the length of the run of letters it must contain. */
    const val MIN_FIRST_LINE_LETTERS: Int = 3

    private val LETTER_RUN = Regex("\\p{L}{${MIN_FIRST_LINE_LETTERS},}")

    /**
     * True when [line] can name a document: at least [MIN_FIRST_LINE_LETTERS] letters, and a run of that many letters somewhere in a
     * row. A one-letter OCR fragment ("I"), a stray mark or digits with two letters are not names, so the template falls back to the
     * next part (and, with no date or title either, the document keeps the title the app gave it), instead of renaming it "I"
     * (Milestone R, R.5 fix). A line whose words do not look like words (see [NameQuality.isWordyLine]) is not a name either.
     */
    fun isUsableFirstLine(line: String?): Boolean =
        line != null &&
            line.count { it.isLetter() } >= MIN_FIRST_LINE_LETTERS &&
            LETTER_RUN.containsMatchIn(line) &&
            NameQuality.isWordyLine(line)

    /** The token names the template knows. */
    val TOKENS: List<String> = listOf("date", "issuer", "title", "firstline", "type", "counter")

    /** A problem with a template, which the editor shows and the saving refuses. */
    sealed interface Problem {
        /** The template is blank. */
        data object Empty : Problem

        /** A brace is not closed, or a token has a brace inside it. */
        data object Unbalanced : Problem

        /** A token name the template does not know. */
        data class UnknownToken(val name: String) : Problem

        /** A `{date:…}` pattern that java.time cannot format a date with. */
        data class BadDatePattern(val pattern: String) : Problem

        /** A `{counter:…}` width that is not a whole number. */
        data class BadCounterWidth(val width: String) : Problem
    }

    private val TOKEN = Regex("""\{([^{}]*)\}""")
    private val STYLES = mapOf(
        "short" to FormatStyle.SHORT,
        "medium" to FormatStyle.MEDIUM,
        "long" to FormatStyle.LONG,
        "full" to FormatStyle.FULL,
    )

    /** Separators that are left over when a token before or after them has no value. */
    private const val SEPARATORS = "-–—|·,;:_"
    private val DOUBLED_SEPARATOR = Regex("""([$SEPARATORS])\s*[$SEPARATORS]""")
    private val EDGE = Regex("""^[\s$SEPARATORS]+|[\s$SEPARATORS]+$""")
    private val SPACES = Regex("""\s+""")

    /** Every problem with [template]; empty when it is one the engine will render as written. */
    fun problems(template: String): List<Problem> {
        if (template.isBlank()) return listOf(Problem.Empty)
        val found = linkedSetOf<Problem>()
        if (TOKEN.replace(template, "").any { it == '{' || it == '}' }) found += Problem.Unbalanced
        TOKEN.findAllIn(template).forEach { match ->
            match.groupValues[1].split('|').forEach { alternative ->
                val (name, argument) = split(alternative)
                when (name) {
                    "date" -> if (argument.isNotBlank() && argument.lowercase(Locale.ROOT) !in STYLES) {
                        val usable = runCatching { DateTimeFormatter.ofPattern(argument).format(SAMPLE_DATE) }.isSuccess
                        if (!usable) found += Problem.BadDatePattern(argument)
                    }

                    "counter" -> if (argument.isNotBlank() && argument.trim().toIntOrNull() == null) {
                        found += Problem.BadCounterWidth(argument)
                    }

                    in TOKENS -> Unit

                    else -> found += Problem.UnknownToken(name)
                }
            }
        }
        return found.toList()
    }

    /**
     * The name [template] gives the document described by [facts], or null when no part of it has a value.
     *
     * [takenTitles] are the titles of the other documents; they matter only to `{counter}`, which steps past any name already
     * used (compared without case). The result is sanitised for a filename and bounded in length.
     */
    fun render(
        template: String,
        facts: NamingFacts,
        locale: Locale,
        takenTitles: Collection<String> = emptyList(),
    ): String? {
        val source = template.ifBlank { DEFAULT }
        val usesCounter = TOKEN.findAllIn(source).any { match ->
            match.groupValues[1].split('|').any { split(it).first == "counter" }
        }
        if (!usesCounter) return finish(fill(source, facts, locale, counter = null))
        val taken = takenTitles.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        for (number in 1..MAX_COUNTER) {
            val candidate = finish(fill(source, facts, locale, counter = number)) ?: return null
            if (candidate.lowercase(Locale.ROOT) !in taken) return candidate
        }
        return null
    }

    /** Replaces every token in [source] with its value, or with nothing where it has none. */
    private fun fill(source: String, facts: NamingFacts, locale: Locale, counter: Int?): String =
        TOKEN.replaceEach(source) { match -> valueOf(match.groupValues[1], facts, locale, counter).orEmpty() }

    /** The first alternative of a token body that has a value. */
    private fun valueOf(body: String, facts: NamingFacts, locale: Locale, counter: Int?): String? {
        for (alternative in body.split('|')) {
            val (name, argument) = split(alternative)
            val value = when (name) {
                "date" -> facts.date?.let { formatDate(it, argument, locale) }

                "issuer" -> facts.issuer

                "title" -> facts.title

                "firstline" -> facts.firstLine?.takeIf { isUsableFirstLine(it) }

                "type" -> facts.type

                "counter" -> counter?.let { number ->
                    val width = argument.trim().toIntOrNull() ?: 0
                    number.toString().padStart(width, '0')
                }

                else -> null
            }
            val trimmed = value?.let { SPACES.replace(it, " ").trim() }
            if (!trimmed.isNullOrEmpty()) return trimmed
        }
        return null
    }

    /** `name:argument`, with the name lower-cased and the argument kept as written. */
    private fun split(alternative: String): Pair<String, String> {
        val colon = alternative.indexOf(':')
        return if (colon < 0) {
            alternative.trim().lowercase(Locale.ROOT) to ""
        } else {
            alternative.substring(0, colon).trim().lowercase(Locale.ROOT) to alternative.substring(colon + 1)
        }
    }

    /**
     * The date in [argument]'s form. A style is locale-aware; a pattern is built for [locale] too, so its month names are in the
     * device's language, and a pattern that cannot format a date falls back to the plain ISO-like default rather than to nothing.
     */
    private fun formatDate(date: LocalDate, argument: String, locale: Locale): String {
        val style = STYLES[argument.trim().lowercase(Locale.ROOT)]
        if (style != null) {
            return DateTimeFormatter.ofLocalizedDate(style).withLocale(locale).format(date)
        }
        val pattern = argument.ifBlank { DEFAULT_DATE_PATTERN }
        return runCatching { DateTimeFormatter.ofPattern(pattern, locale).format(date) }
            .getOrElse { DateTimeFormatter.ofPattern(DEFAULT_DATE_PATTERN, locale).format(date) }
    }

    /**
     * Tidies the separators the empty tokens left, and makes the result a safe name: a name that is empty after this is null,
     * because the caller then keeps the title the document already has.
     */
    private fun finish(raw: String): String? {
        var text = SPACES.replace(raw, " ")
        // Two separators in a row (from an empty token between two of them) collapse to the first one, until none are left.
        while (true) {
            val next = DOUBLED_SEPARATOR.replaceEach(text) { it.groupValues[1] }
            if (next == text) break
            text = next
        }
        text = EDGE.replace(text, "").trim()
        if (text.isBlank()) return null
        return FilenameTemplate.sanitise(text)
    }

    private val SAMPLE_DATE: LocalDate = LocalDate.of(2026, 10, 17)
}
