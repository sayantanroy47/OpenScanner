// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.rules.Facts.EXPENSES
import app.openscanner.core.domain.rules.Facts.OTHER
import app.openscanner.core.domain.rules.Facts.TAX
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import app.openscanner.core.testing.TimeBudget
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.math.BigDecimal

class RuleEvaluatorTest {
    private val receipt = Facts.doc()

    // ---------------------------------------------------------------- document type

    @Test
    fun `a type that matches with enough confidence is a match`() {
        val verdict = RuleEvaluator.evaluate(RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f), receipt)
        assertThat(verdict).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `a different type is a miss`() {
        val verdict = RuleEvaluator.evaluate(RuleCondition.DocumentTypeIs(DocumentType.PASSPORT), receipt)
        assertThat(verdict).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `the right type read with low confidence is unsure, so it can be held for review`() {
        val low = receipt.copy(typeConfidence = 0.5f)
        val verdict = RuleEvaluator.evaluate(RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f), low)
        assertThat(verdict).isEqualTo(Verdict.UNSURE)
    }

    @Test
    fun `a type the person chose has no confidence and so matches`() {
        val chosen = receipt.copy(typeConfidence = null)
        assertThat(RuleEvaluator.evaluate(RuleCondition.DocumentTypeIs(DocumentType.RECEIPT), chosen)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `a confidence exactly at the minimum is enough`() {
        val exact = receipt.copy(typeConfidence = 0.8f)
        assertThat(RuleEvaluator.evaluate(RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f), exact)).isEqualTo(Verdict.MATCH)
    }

    // ---------------------------------------------------------------- text

    @Test
    fun `any word matches when one of the terms is in the text, ignoring case`() {
        val condition = RuleCondition.TextContains(terms = "pharmacy, croma")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `any word misses when no term is in the text`() {
        val condition = RuleCondition.TextContains(terms = "pharmacy, bakery")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `text matching ignores diacritics, so a term without accents finds an accented word, decomposed or not`() {
        val german = receipt.copy(text = "Rechnung Müller GmbH\nGesamtbetrag 40,00 EUR")
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(terms = "muller"), german)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(matcher = TextMatcher.EXACT_PHRASE, terms = "Müller GmbH"), german))
            .isEqualTo(Verdict.MATCH)
        // The same word with the umlaut written as a separate combining mark, as some OCR engines return it.
        val decomposed = receipt.copy(text = "Müller")
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(terms = "muller"), decomposed)).isEqualTo(Verdict.MATCH)
        val cafe = receipt.copy(text = "Café Lumière")
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(terms = "cafe"), cafe)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(terms = "lumiere"), cafe)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `all words needs every term`() {
        val all = RuleCondition.TextContains(matcher = TextMatcher.ALL_WORDS, terms = "croma, total")
        val one = RuleCondition.TextContains(matcher = TextMatcher.ALL_WORDS, terms = "croma, bakery")
        assertThat(RuleEvaluator.evaluate(all, receipt)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(one, receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `an empty term list matches nothing for all words`() {
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(matcher = TextMatcher.ALL_WORDS, terms = " , "), receipt))
            .isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `a phrase must appear as those words in that order`() {
        val text = receipt.copy(text = "Return policy: tax return within 30 days")
        val phrase = RuleCondition.TextContains(matcher = TextMatcher.EXACT_PHRASE, terms = "tax return")
        val reversed = RuleCondition.TextContains(matcher = TextMatcher.EXACT_PHRASE, terms = "return tax")
        assertThat(RuleEvaluator.evaluate(phrase, text)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(reversed, text)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `punctuation between words does not stop a phrase matching`() {
        val text = receipt.copy(text = "Total: 1,299.00 (EUR)")
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(matcher = TextMatcher.EXACT_PHRASE, terms = "total 1 299"), text))
            .isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `a regular expression finds a match ignoring case`() {
        val condition = RuleCondition.TextContains(matcher = TextMatcher.REGEX, terms = "total\\s+\\d+\\.\\d{2}")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `an invalid regular expression matches nothing rather than failing`() {
        val condition = RuleCondition.TextContains(matcher = TextMatcher.REGEX, terms = "([unclosed")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `a regular expression that backtracks for ever gives up as no match`() {
        val text = receipt.copy(text = "a".repeat(40) + "!")
        val condition = RuleCondition.TextContains(matcher = TextMatcher.REGEX, terms = "(a+)+$")
        val started = System.nanoTime()
        assertThat(RuleEvaluator.evaluate(condition, text)).isEqualTo(Verdict.NO_MATCH)
        assertThat(System.nanoTime() - started).isLessThan(TimeBudget.nanos(5_000_000_000L))
    }

    @Test
    fun `fuzzy matching tolerates a typo in a longer word`() {
        val text = receipt.copy(text = "Pharmacy Rosen, receipt")
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(matcher = TextMatcher.FUZZY, terms = "pharmacyy"), text))
            .isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(matcher = TextMatcher.FUZZY, terms = "bakery"), text))
            .isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `fuzzy matching does not forgive a short word`() {
        val condition = RuleCondition.TextContains(matcher = TextMatcher.FUZZY, terms = "tax")
        assertThat(RuleEvaluator.evaluate(condition, receipt.copy(text = "tex"))).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `the title subject reads the title, not the text`() {
        val titled = receipt.copy(title = "Croma lease", text = "nothing here")
        val condition = RuleCondition.TextContains(subject = TextSubject.TITLE, terms = "lease")
        assertThat(RuleEvaluator.evaluate(condition, titled)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.TextContains(terms = "lease"), titled)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `the issuer subject reads the issuer, and a document with no issuer is a miss`() {
        val condition = RuleCondition.TextContains(subject = TextSubject.ISSUER, matcher = TextMatcher.EXACT_PHRASE, terms = "croma")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.MATCH)
        val noIssuer = receipt.copy(fields = emptyMap())
        assertThat(RuleEvaluator.evaluate(condition, noIssuer)).isEqualTo(Verdict.NO_MATCH)
    }

    // ---------------------------------------------------------------- extracted fields

    @Test
    fun `a date before an operand compares as a date, not as text`() {
        val before = RuleCondition.FieldIs("DATE", CompareOp.BEFORE, "2026-11-01")
        val after = RuleCondition.FieldIs("DATE", CompareOp.AFTER, "2026-11-01")
        assertThat(RuleEvaluator.evaluate(before, receipt)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(after, receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `a date that is not a date is not compared as one`() {
        val condition = RuleCondition.FieldIs("ISSUER", CompareOp.BEFORE, "2026-11-01")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `an amount compares numerically, so 1,299 is more than 1000`() {
        val fields = receipt.copy(fields = mapOf("TOTAL" to ExtractedValue("1,299.00", 0.9f)))
        assertThat(RuleEvaluator.evaluate(RuleCondition.FieldIs("TOTAL", CompareOp.GREATER_THAN, "1000"), fields))
            .isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.FieldIs("TOTAL", CompareOp.AT_MOST, "1000"), fields))
            .isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `an amount in european notation compares numerically`() {
        val fields = receipt.copy(fields = mapOf("TOTAL" to ExtractedValue("1.299,50 EUR", 0.9f)))
        assertThat(RuleEvaluator.evaluate(RuleCondition.FieldIs("TOTAL", CompareOp.GREATER_THAN, "1299.4"), fields))
            .isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `text equality ignores case and surrounding spaces`() {
        val condition = RuleCondition.FieldIs("ISSUER", CompareOp.EQUALS, "  CROMA ")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `contains checks a part of a text field`() {
        val condition = RuleCondition.FieldIs("ISSUER", CompareOp.CONTAINS, "rom")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `a field that is missing is a miss`() {
        val condition = RuleCondition.FieldIs("TOTAL", CompareOp.GREATER_THAN, "1")
        assertThat(RuleEvaluator.evaluate(condition, receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `a field that holds but was read with low confidence is unsure`() {
        val low = receipt.copy(fields = mapOf("DATE" to ExtractedValue("2026-10-05", 0.3f)))
        val condition = RuleCondition.FieldIs("DATE", CompareOp.BEFORE, "2027-01-01", minConfidence = 0.6f)
        assertThat(RuleEvaluator.evaluate(condition, low)).isEqualTo(Verdict.UNSURE)
    }

    @Test
    fun `a low-confidence field that does not hold is a miss, not unsure`() {
        val low = receipt.copy(fields = mapOf("DATE" to ExtractedValue("2026-10-05", 0.3f)))
        val condition = RuleCondition.FieldIs("DATE", CompareOp.AFTER, "2027-01-01", minConfidence = 0.6f)
        assertThat(RuleEvaluator.evaluate(condition, low)).isEqualTo(Verdict.NO_MATCH)
    }

    // ---------------------------------------------------------------- tags, folders, pages, source

    @Test
    fun `a tag condition checks presence, and its negation checks absence`() {
        val tagged = receipt.copy(tags = setOf(TAX))
        assertThat(RuleEvaluator.evaluate(RuleCondition.HasTag(TAX), tagged)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.HasTag(TAX, present = false), tagged)).isEqualTo(Verdict.NO_MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.HasTag(TAX, present = false), receipt)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `a folder condition checks the document's folder`() {
        val filed = receipt.copy(folder = EXPENSES)
        assertThat(RuleEvaluator.evaluate(RuleCondition.InFolder(EXPENSES), filed)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.InFolder(OTHER), filed)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `a page count condition compares the number of pages`() {
        val three = receipt.copy(pageCount = 3)
        assertThat(RuleEvaluator.evaluate(RuleCondition.PageCount(CompareOp.AT_LEAST, 3), three)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.PageCount(CompareOp.LESS_THAN, 3), three)).isEqualTo(Verdict.NO_MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.PageCount(CompareOp.NOT_EQUALS, 1), three)).isEqualTo(Verdict.MATCH)
    }

    @Test
    fun `a source mode condition checks how the document was made`() {
        assertThat(RuleEvaluator.evaluate(RuleCondition.SourceModeIs(SourceMode.RECEIPT), receipt)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.SourceModeIs(SourceMode.IMPORT), receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    // ---------------------------------------------------------------- groups

    @Test
    fun `an empty AND matches every document and an empty OR matches none`() {
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(all = true), receipt)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(all = false), receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `an AND needs every part, and one miss is a miss even beside an unsure part`() {
        val miss = RuleCondition.SourceModeIs(SourceMode.IMPORT)
        val unsure = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.99f)
        val match = RuleCondition.SourceModeIs(SourceMode.RECEIPT)
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(true, listOf(match, match)), receipt)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(true, listOf(match, miss, unsure)), receipt)).isEqualTo(Verdict.NO_MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(true, listOf(match, unsure)), receipt)).isEqualTo(Verdict.UNSURE)
    }

    @Test
    fun `an OR needs one part, and a match beside an unsure part is a match`() {
        val miss = RuleCondition.SourceModeIs(SourceMode.IMPORT)
        val unsure = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.99f)
        val match = RuleCondition.SourceModeIs(SourceMode.RECEIPT)
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(false, listOf(miss, match)), receipt)).isEqualTo(Verdict.MATCH)
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(false, listOf(miss, unsure)), receipt)).isEqualTo(Verdict.UNSURE)
        assertThat(RuleEvaluator.evaluate(RuleCondition.Group(false, listOf(miss, miss)), receipt)).isEqualTo(Verdict.NO_MATCH)
    }

    @Test
    fun `groups nest, so a receipt from a shop or a store is found`() {
        val nested = RuleCondition.Group(
            all = true,
            items = listOf(
                RuleCondition.SourceModeIs(SourceMode.RECEIPT),
                RuleCondition.Group(
                    all = false,
                    items = listOf(RuleCondition.TextContains(terms = "shop"), RuleCondition.TextContains(terms = "croma")),
                ),
            ),
        )
        assertThat(RuleEvaluator.evaluate(nested, receipt)).isEqualTo(Verdict.MATCH)
    }

    // ---------------------------------------------------------------- triggers and cadence

    @Test
    fun `the finished trigger fires for every document`() {
        SourceMode.entries.forEach { mode -> assertThat(RuleTriggers.fires(RuleTrigger.Finished, mode)).isTrue() }
    }

    @Test
    fun `a captured trigger fires for captures, filtered by mode, and never for imports`() {
        assertThat(RuleTriggers.fires(RuleTrigger.Captured(), SourceMode.RECEIPT)).isTrue()
        assertThat(RuleTriggers.fires(RuleTrigger.Captured(), SourceMode.IMPORT)).isFalse()
        assertThat(RuleTriggers.fires(RuleTrigger.Captured(SourceMode.RECEIPT), SourceMode.RECEIPT)).isTrue()
        assertThat(RuleTriggers.fires(RuleTrigger.Captured(SourceMode.RECEIPT), SourceMode.BOOK)).isFalse()
    }

    @Test
    fun `an imported trigger fires only for imports`() {
        assertThat(RuleTriggers.fires(RuleTrigger.Imported, SourceMode.IMPORT)).isTrue()
        assertThat(RuleTriggers.fires(RuleTrigger.Imported, SourceMode.RECEIPT)).isFalse()
    }

    @Test
    fun `a scheduled trigger is never fired by a document`() {
        assertThat(RuleTriggers.fires(RuleTrigger.Scheduled(), SourceMode.RECEIPT)).isFalse()
    }

    @Test
    fun `a scheduled rule is due when it has never run or its period has passed`() {
        val monthly = RuleTrigger.Scheduled(Cadence.MONTHLY)
        val day = 24L * 60 * 60 * 1000
        assertThat(RuleTriggers.due(monthly, lastRunAt = null, now = 0)).isTrue()
        assertThat(RuleTriggers.due(monthly, lastRunAt = 0, now = 29 * day)).isFalse()
        assertThat(RuleTriggers.due(monthly, lastRunAt = 0, now = 30 * day)).isTrue()
        assertThat(RuleTriggers.due(RuleTrigger.Scheduled(Cadence.DAILY), lastRunAt = 0, now = day)).isTrue()
    }

    @Test
    fun `a scheduled rule is due when the clock has been set back past its last run`() {
        val monthly = RuleTrigger.Scheduled(Cadence.MONTHLY)
        val day = 24L * 60 * 60 * 1000
        // A year back: without the check the rule would wait out the whole year before it ran again.
        assertThat(RuleTriggers.due(monthly, lastRunAt = 365 * day, now = 10 * day)).isTrue()
    }

    // ---------------------------------------------------------------- amounts and dates

    @Test
    fun `amounts read in the usual notations`() {
        val cases = mapOf(
            "1,234.50" to "1234.50",
            "1.234,50" to "1234.50",
            "€12" to "12",
            "12.50 EUR" to "12.50",
            "1.234" to "1234",
            "12,5" to "12.5",
            "1,000,000" to "1000000",
            "-3" to "-3",
            "USD 9,99" to "9.99",
        )
        cases.forEach { (text, expected) ->
            assertThat(Amounts.parse(text)).isEqualTo(BigDecimal(expected))
        }
    }

    @Test
    fun `text with no digits is not an amount`() {
        assertThat(Amounts.parse("total")).isNull()
        assertThat(Amounts.parse("")).isNull()
    }

    @Test
    fun `an ISO date is not read as an amount`() {
        assertThat(Compare.amount("2026-10-05")).isNull()
    }

    @Test
    fun `ordering maps each operator onto the comparison result`() {
        assertThat(Compare.ordered(0, CompareOp.AT_MOST)).isTrue()
        assertThat(Compare.ordered(-1, CompareOp.AT_LEAST)).isFalse()
        assertThat(Compare.ordered(1, CompareOp.NOT_EQUALS)).isTrue()
        assertThat(Compare.ordered(0, CompareOp.CONTAINS)).isFalse()
    }
}
