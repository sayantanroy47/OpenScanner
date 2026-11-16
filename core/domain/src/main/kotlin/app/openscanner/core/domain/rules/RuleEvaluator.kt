// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import java.math.BigDecimal
import java.text.Normalizer
import java.time.LocalDate

/**
 * The answer a condition gives for one document (FR-WFL-001, ARD 14).
 *
 * [UNSURE] is the answer a low-confidence fact gives: the condition would hold if the fact is right. A rule with
 * `holdWhenUnsure` sends such a document to the log for the person to decide, rather than acting on a guess.
 */
enum class Verdict { MATCH, NO_MATCH, UNSURE }

/**
 * Evaluates conditions against a document's facts. Pure: no storage, no clock, no locale beyond the text rules, so every
 * case is a host test.
 *
 * Groups combine three-valued: an AND is a miss if any part misses, a match if every part matches, and unsure otherwise; an
 * OR is a match if any part matches, a miss if every part misses, and unsure otherwise. An empty AND matches every document,
 * an empty OR matches none.
 */
object RuleEvaluator {
    fun evaluate(condition: RuleCondition, facts: DocumentFacts): Verdict = when (condition) {
        is RuleCondition.DocumentTypeIs -> {
            when {
                facts.docType != condition.type -> Verdict.NO_MATCH
                facts.typeConfidence != null && facts.typeConfidence < condition.minConfidence -> Verdict.UNSURE
                else -> Verdict.MATCH
            }
        }

        is RuleCondition.TextContains -> {
            val subject = when (condition.subject) {
                TextSubject.TEXT -> facts.text
                TextSubject.TITLE -> facts.title
                TextSubject.ISSUER -> facts.fields[MetadataField.ISSUER.name]?.value ?: return Verdict.NO_MATCH
            }
            flag(TextMatch.matches(subject, condition.matcher, condition.terms))
        }

        is RuleCondition.FieldIs -> {
            fieldVerdict(condition, facts)
        }

        is RuleCondition.HasTag -> {
            flag(facts.tags.contains(condition.tag) == condition.present)
        }

        is RuleCondition.InFolder -> {
            flag(facts.folder == condition.folder)
        }

        is RuleCondition.PageCount -> {
            flag(Compare.ordered(facts.pageCount.compareTo(condition.count), condition.op))
        }

        is RuleCondition.SourceModeIs -> {
            flag(facts.sourceMode == condition.mode)
        }

        is RuleCondition.Group -> {
            group(condition, facts)
        }
    }

    private fun fieldVerdict(condition: RuleCondition.FieldIs, facts: DocumentFacts): Verdict {
        val found = facts.fields[condition.field] ?: return Verdict.NO_MATCH
        val holds = Compare.holds(found.value, condition.op, condition.operand) ?: return Verdict.NO_MATCH
        return when {
            !holds -> Verdict.NO_MATCH
            found.confidence < condition.minConfidence -> Verdict.UNSURE
            else -> Verdict.MATCH
        }
    }

    private fun group(group: RuleCondition.Group, facts: DocumentFacts): Verdict {
        val verdicts = group.items.map { evaluate(it, facts) }
        if (group.all) {
            return when {
                verdicts.isEmpty() -> Verdict.MATCH
                verdicts.any { it == Verdict.NO_MATCH } -> Verdict.NO_MATCH
                verdicts.all { it == Verdict.MATCH } -> Verdict.MATCH
                else -> Verdict.UNSURE
            }
        }
        return when {
            verdicts.isEmpty() -> Verdict.NO_MATCH
            verdicts.any { it == Verdict.MATCH } -> Verdict.MATCH
            verdicts.all { it == Verdict.NO_MATCH } -> Verdict.NO_MATCH
            else -> Verdict.UNSURE
        }
    }

    private fun flag(holds: Boolean): Verdict = if (holds) Verdict.MATCH else Verdict.NO_MATCH
}

/**
 * When a rule runs for a document (FR-WFL-001, FR-WFL-002). Scheduled rules are not triggered by a document; they run on the
 * clock through [RuleEngine.runScheduled].
 */
object RuleTriggers {
    /** True when a document from [sourceMode] that has just finished processing should be looked at by a rule with [trigger]. */
    fun fires(trigger: RuleTrigger, sourceMode: SourceMode): Boolean = when (trigger) {
        RuleTrigger.Finished -> true
        is RuleTrigger.Captured -> sourceMode != SourceMode.IMPORT && (trigger.mode == null || trigger.mode == sourceMode)
        RuleTrigger.Imported -> sourceMode == SourceMode.IMPORT
        is RuleTrigger.Scheduled -> false
    }

    /**
     * A scheduled rule is due when it has never run, or when its period has passed since it last ran. A clock set back past the
     * last run makes it due, as [AutomationTriggers.due] does.
     */
    fun due(trigger: RuleTrigger.Scheduled, lastRunAt: Long?, now: Long): Boolean =
        lastRunAt == null || now < lastRunAt || now - lastRunAt >= trigger.every.periodMillis
}

/**
 * Text matching for [RuleCondition.TextContains] (FR-WFL-001: any word, all words, exact, regex, fuzzy).
 *
 * Words are the letter and digit runs of the text, lower-cased, so punctuation and line breaks never split a phrase that
 * a reader would see as one.
 */
object TextMatch {
    private val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val COMBINING_MARK = Regex("\\p{M}+")

    /**
     * [text] lower-cased with its diacritics removed (NFD, then the combining marks dropped), so `Müller` and `muller` are the same
     * word, and a term typed without accents finds the accented word in a scan's OCR text.
     */
    fun fold(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(COMBINING_MARK, "")

    fun words(text: String): List<String> = fold(text).split(NOT_A_WORD).filter { it.isNotEmpty() }

    /** The comma-separated terms, trimmed, without empty ones. */
    fun terms(terms: String): List<String> = terms.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun matches(text: String, matcher: TextMatcher, terms: String): Boolean {
        val haystack = words(text)
        val wanted = terms(terms)
        return when (matcher) {
            TextMatcher.ANY_WORD -> wanted.any { phrase -> contains(haystack, words(phrase)) }

            TextMatcher.ALL_WORDS -> wanted.isNotEmpty() && wanted.all { phrase -> contains(haystack, words(phrase)) }

            TextMatcher.EXACT_PHRASE -> contains(haystack, words(terms))

            TextMatcher.REGEX -> terms.isNotBlank() && runCatching {
                val bounded = DeadlineText(text.take(MAX_REGEX_CHARS), System.nanoTime() + REGEX_BUDGET_NANOS)
                Regex(terms.trim(), RegexOption.IGNORE_CASE).containsMatchIn(bounded)
            }.getOrDefault(false)

            TextMatcher.FUZZY -> wanted.isNotEmpty() && wanted.all { phrase ->
                words(phrase).isNotEmpty() && words(phrase).all { word -> haystack.any { near(it, word) } }
            }
        }
    }

    /**
     * The text a regular expression is run over, which gives up once [deadlineNanos] has passed.
     *
     * A pattern such as `(a+)+$` backtracks for longer than the age of the universe on some texts, and a regex match cannot be
     * cancelled: it runs inside the rules engine's lock, under the processing pipeline, and would hold both for good. The
     * matcher reads the text one character at a time, so reading it is where the time is checked; the throw ends the match,
     * which then counts as no match.
     */
    private class DeadlineText(private val text: CharSequence, private val deadlineNanos: Long) : CharSequence {
        private var reads = 0

        override val length: Int get() = text.length

        override fun get(index: Int): Char {
            if (++reads and CHECK_EVERY_MASK == 0 && System.nanoTime() > deadlineNanos) throw RegexTimeout()
            return text[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            DeadlineText(text.subSequence(startIndex, endIndex), deadlineNanos)

        override fun toString(): String = text.toString()
    }

    /** A regular expression ran past its time. */
    private class RegexTimeout : RuntimeException("the regular expression took too long")

    /** At most this much of a document's text is searched by a regular expression. */
    private const val MAX_REGEX_CHARS = 200_000

    /** How long one regular expression may run over one document: far more than a sane pattern needs. */
    private const val REGEX_BUDGET_NANOS = 250_000_000L

    /** The clock is read once every 1,024 characters read, not on every one. */
    private const val CHECK_EVERY_MASK = 1023

    /** True when [phrase] occurs as consecutive words in [haystack]. An empty phrase never occurs. */
    fun contains(haystack: List<String>, phrase: List<String>): Boolean {
        if (phrase.isEmpty() || phrase.size > haystack.size) return false
        for (start in 0..haystack.size - phrase.size) {
            if (phrase.indices.all { haystack[start + it] == phrase[it] }) return true
        }
        return false
    }

    /** Typo tolerance: short words must match exactly, longer ones may differ by one or two edits. */
    fun near(word: String, wanted: String): Boolean {
        val allowed = when {
            wanted.length <= 3 -> 0
            wanted.length <= 6 -> 1
            else -> 2
        }
        return editDistance(word, wanted) <= allowed
    }

    /** Levenshtein distance, two rows at a time. */
    fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}

/**
 * Comparisons for [RuleCondition.FieldIs] and [RuleCondition.PageCount].
 *
 * A value compares as a date when both sides are ISO dates, as an amount when both sides read as numbers, and as text
 * otherwise (ignoring case). A comparison that cannot be made, such as a date operator on text, holds for nothing.
 */
object Compare {
    /** Whether `value op operand` holds, or null when the two cannot be compared at all. */
    fun holds(value: String, op: CompareOp, operand: String): Boolean? {
        if (op == CompareOp.CONTAINS) return TextMatch.fold(value).contains(TextMatch.fold(operand.trim()))
        val valueDate = date(value)
        val operandDate = date(operand)
        if (op == CompareOp.BEFORE || op == CompareOp.AFTER) {
            if (valueDate == null || operandDate == null) return null
            return ordered(valueDate.compareTo(operandDate), op)
        }
        val valueAmount = amount(value)
        val operandAmount = amount(operand)
        val ordering: Int = when {
            valueDate != null && operandDate != null -> valueDate.compareTo(operandDate)
            valueAmount != null && operandAmount != null -> valueAmount.compareTo(operandAmount)
            else -> value.trim().lowercase().compareTo(operand.trim().lowercase())
        }
        return ordered(ordering, op)
    }

    /** Whether an ordering (negative, zero, positive) satisfies [op]. */
    fun ordered(ordering: Int, op: CompareOp): Boolean = when (op) {
        CompareOp.EQUALS -> ordering == 0
        CompareOp.NOT_EQUALS -> ordering != 0
        CompareOp.LESS_THAN -> ordering < 0
        CompareOp.AT_MOST -> ordering <= 0
        CompareOp.GREATER_THAN -> ordering > 0
        CompareOp.AT_LEAST -> ordering >= 0
        CompareOp.BEFORE -> ordering < 0
        CompareOp.AFTER -> ordering > 0
        CompareOp.CONTAINS -> false
    }

    /** An ISO date (`2026-10-05`), or null. */
    fun date(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

    /** An amount in either common notation, or null. See [Amounts.parse]. */
    fun amount(text: String): BigDecimal? = if (date(text) != null) null else Amounts.parse(text)
}

/**
 * Reads an amount of money or a number from text (`1,234.50`, `1.234,50`, `€12`, `12.50 EUR`, `-3`).
 *
 * Currency symbols, letters and spaces are ignored. When both `.` and `,` appear, the one that comes last is the decimal
 * separator and the other groups thousands. A single separator that is followed by exactly three digits is read as a
 * thousands group (`1.234` is 1234), which is the reading receipts use most. Otherwise it is the decimal separator.
 */
object Amounts {
    fun parse(text: String): BigDecimal? {
        val kept = text.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }
        if (kept.none { it.isDigit() }) return null
        val negative = kept.startsWith("-") && kept.count { it == '-' } == 1
        val body = kept.replace("-", "")
        val separators = body.filter { it == '.' || it == ',' }
        val decimalAt = when {
            separators.isEmpty() -> -1
            separators.toSet().size == 2 -> maxOf(body.lastIndexOf('.'), body.lastIndexOf(','))
            separators.length == 1 && body.length - body.indexOf(separators) - 1 != 3 -> body.indexOf(separators)
            else -> -1
        }
        val normalised = if (decimalAt < 0) {
            body.filter { it.isDigit() }
        } else {
            body.substring(0, decimalAt).filter { it.isDigit() } + "." + body.substring(decimalAt + 1).filter { it.isDigit() }
        }
        val value = normalised.trimEnd('.').toBigDecimalOrNull() ?: return null
        return if (negative) value.negate() else value
    }
}
