// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.domain.naming.NamingFacts
import app.openscanner.core.domain.naming.NamingTemplate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Measures the extraction on the eval fixture (`naming/eval-samples.json`) and prints the numbers the phase reports.
 *
 * Each field of each sample is one of four outcomes: correct (the same value as a reader would give, compared without case or
 * punctuation), wrong (a value was kept and it is not the one), missed (the document has one and none was kept) or spurious (none
 * is there and a value was kept). A sample with no value and none kept counts as correct.
 *
 * These are measurements on a fixture written for this phase, by the people who wrote the rules. They say how well the rules
 * do on text like that, not on the documents people will scan, and they are not a claim about the field.
 */
class NamingEvalTest {
    private enum class Outcome { CORRECT, WRONG, MISSED, SPURIOUS, CORRECT_ABSENT }

    private class Tally {
        val outcomes = mutableListOf<Outcome>()
        val failures = mutableListOf<String>()
        fun count(outcome: Outcome) = outcomes.count { it == outcome }
        val accuracy: Double get() = (count(Outcome.CORRECT) + count(Outcome.CORRECT_ABSENT)).toDouble() / outcomes.size
        val confidentErrors: Int get() = count(Outcome.WRONG) + count(Outcome.SPURIOUS)
    }

    private fun judge(expected: String?, actual: String?, same: (String, String) -> Boolean): Outcome = when {
        expected == null && actual == null -> Outcome.CORRECT_ABSENT
        expected == null -> Outcome.SPURIOUS
        actual == null -> Outcome.MISSED
        same(expected, actual) -> Outcome.CORRECT
        else -> Outcome.WRONG
    }

    private fun sameText(a: String, b: String) = Grounding.key(a) == Grounding.key(b)

    @Test
    fun `extraction accuracy on the eval fixture`() {
        val samples = EvalSamples.load()
        assertThat(samples.size).isAtLeast(30)
        val date = Tally()
        val issuer = Tally()
        val title = Tally()
        var ungroundedKept = 0
        samples.forEach { sample ->
            val result = MetadataExtractor.extract(listOf(sample.page), sample.locale, EVAL_TODAY)
            ungroundedKept += result.fields.values.count { !Grounding.literalAt(sample.page.text, it.box, it.literal) }

            val dateOutcome = judge(sample.expectDate, result.date?.toString()) { a, b -> a == b }
            date.outcomes += dateOutcome
            if (dateOutcome == Outcome.WRONG || dateOutcome == Outcome.SPURIOUS || dateOutcome == Outcome.MISSED) {
                date.failures += "${sample.id}: expected ${sample.expectDate}, got ${result.date} ($dateOutcome)"
            }
            val issuerOutcome = judge(sample.expectIssuer, result.issuer, ::sameText)
            issuer.outcomes += issuerOutcome
            if (issuerOutcome != Outcome.CORRECT && issuerOutcome != Outcome.CORRECT_ABSENT) {
                issuer.failures += "${sample.id}: expected ${sample.expectIssuer}, got ${result.issuer} ($issuerOutcome)"
            }
            val titleOutcome = judge(sample.expectTitle, result.title, ::sameText)
            title.outcomes += titleOutcome
            if (titleOutcome != Outcome.CORRECT && titleOutcome != Outcome.CORRECT_ABSENT) {
                title.failures += "${sample.id}: expected ${sample.expectTitle}, got ${result.title} ($titleOutcome)"
            }
        }

        val report = buildString {
            appendLine("Naming eval: ${samples.size} samples (naming/eval-samples.json), today = $EVAL_TODAY")
            listOf("date" to date, "issuer" to issuer, "title" to title).forEach { (name, tally) ->
                appendLine(
                    "  %-7s accuracy %5.1f %%  correct %2d  correct-absent %2d  wrong %d  missed %d  spurious %d".format(
                        name,
                        tally.accuracy * 100,
                        tally.count(Outcome.CORRECT),
                        tally.count(Outcome.CORRECT_ABSENT),
                        tally.count(Outcome.WRONG),
                        tally.count(Outcome.MISSED),
                        tally.count(Outcome.SPURIOUS),
                    ),
                )
            }
            appendLine("  kept values that fail the grounding check: $ungroundedKept")
            listOf("date" to date, "issuer" to issuer, "title" to title).forEach { (name, tally) ->
                tally.failures.forEach { appendLine("  [$name] $it") }
            }
        }
        println(report)

        // The invariant that always holds: nothing the extractor keeps is ungrounded (NFR-AI-001).
        assertThat(ungroundedKept).isEqualTo(0)
        // No accuracy floor is asserted here. The accuracy has not been measured yet (see the phase report): the first run of
        // this test prints the numbers, and a floor is set from them at the next gate. Until then a regression shows in the report.
    }

    @Test
    fun `the fixture's template names come out the same as a person would name them`() {
        val sample = EvalSamples.load().single { it.id == "invoice-uk-acme" }
        val result = MetadataExtractor.extract(listOf(sample.page), sample.locale, EVAL_TODAY)
        val name = NamingTemplate.render(
            NamingTemplate.DEFAULT,
            NamingFacts(date = result.date, issuer = result.issuer, title = result.title, firstLine = result.firstLine),
            sample.locale,
        )
        assertThat(name).isEqualTo("2026-03-14 Acme Ltd")
    }
}
