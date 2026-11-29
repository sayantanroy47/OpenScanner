// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.domain.naming.NamingFacts
import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.testing.TimeBudget
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The budget for automatic naming (NFR, FR-AI-001 and FR-AI-003): extraction and naming take at most 300 ms per document.
 *
 * Measured on the host JVM over the eval fixture, one page of OCR text per document, after a warm-up. The host is faster than a
 * phone, so this is a regression gate and not the device number: a phone sign-off is recorded with the phase. The gate is on the
 * slowest document's average, so one slow sample cannot hide behind the rest.
 */
class NamingBenchmarkTest {
    private fun nameOf(page: ExtractionPage, locale: java.util.Locale): String? {
        val result = MetadataExtractor.extract(listOf(page), locale, EVAL_TODAY)
        return NamingTemplate.render(
            NamingTemplate.DEFAULT,
            NamingFacts(date = result.date, issuer = result.issuer, title = result.title, firstLine = result.firstLine),
            locale,
        )
    }

    @Test
    fun `extraction and naming take at most 300 ms per document`() {
        val samples = EvalSamples.load()
        repeat(WARM_UP_PASSES) { samples.forEach { nameOf(it.page, it.locale) } }

        val slowest = samples.map { sample ->
            val timings = (1..MEASURED_PASSES).map {
                val start = System.nanoTime()
                nameOf(sample.page, sample.locale)
                (System.nanoTime() - start) / NANOS_PER_MILLI
            }
            sample.id to timings.average()
        }
        val worst = slowest.maxBy { it.second }
        val overall = slowest.map { it.second }.average()
        println(
            "Naming timing on the host: %d documents, mean %.2f ms, slowest %.2f ms (%s)".format(
                samples.size,
                overall,
                worst.second,
                worst.first,
            ),
        )
        assertThat(worst.second).isLessThan(TimeBudget.millis(BUDGET_MILLIS))
    }

    private companion object {
        const val BUDGET_MILLIS = 300.0
        const val WARM_UP_PASSES = 3
        const val MEASURED_PASSES = 5
        const val NANOS_PER_MILLI = 1_000_000.0
    }
}
