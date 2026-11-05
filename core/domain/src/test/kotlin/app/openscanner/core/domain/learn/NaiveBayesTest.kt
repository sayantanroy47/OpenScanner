// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.learn

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NaiveBayesTest {
    private fun example(label: String, vararg tokens: String) = LabelledExample(label, tokens.toList())

    @Test
    fun `a model with no labels answers nothing`() {
        assertThat(NaiveBayes.train(emptyList()).predict(listOf("invoice"))).isNull()
    }

    @Test
    fun `a label filed only once is not learned, because one filing is not a pattern`() {
        val model = NaiveBayes.train(listOf(example("Tax", "invoice", "vat")))
        assertThat(model.labels).isEmpty()
        assertThat(model.predict(listOf("invoice"))).isNull()
    }

    @Test
    fun `a label filed twice is learned and the words that carried it win`() {
        val model = NaiveBayes.train(
            listOf(
                example("Tax", "invoice", "vat", "total"),
                example("Tax", "invoice", "vat", "tax"),
                example("Medical", "prescription", "doctor", "dosage"),
                example("Medical", "prescription", "clinic", "dosage"),
            ),
        )
        assertThat(model.predict(listOf("invoice", "vat"))?.label).isEqualTo("Tax")
        assertThat(model.predict(listOf("prescription", "dosage"))?.label).isEqualTo("Medical")
    }

    @Test
    fun `probabilities are between zero and one and the best label is the most probable`() {
        val model = NaiveBayes.train(
            listOf(
                example("A", "alpha", "shared"),
                example("A", "alpha", "shared"),
                example("B", "beta", "shared"),
                example("B", "beta", "shared"),
            ),
        )
        val prediction = model.predict(listOf("alpha"))!!
        assertThat(prediction.label).isEqualTo("A")
        assertThat(prediction.probability).isGreaterThan(0.5f)
        assertThat(prediction.probability).isAtMost(1f)
    }

    @Test
    fun `a word never seen with a label does not rule that label out`() {
        val model = NaiveBayes.train(
            listOf(
                example("A", "alpha"),
                example("A", "alpha"),
                example("B", "beta"),
                example("B", "beta"),
            ),
        )
        // "unseen" appears with neither label, so it changes nothing: the decision rests on the words both models know.
        assertThat(model.predict(listOf("alpha", "unseen"))?.label).isEqualTo("A")
        assertThat(model.predict(listOf("unseen"))).isNotNull()
    }

    @Test
    fun `the prior favours the label filed more often when the words are no help`() {
        val model = NaiveBayes.train(
            listOf(
                example("Frequent", "noise"),
                example("Frequent", "noise"),
                example("Frequent", "noise"),
                example("Rare", "other"),
                example("Rare", "other"),
            ),
        )
        assertThat(model.predict(emptyList())?.label).isEqualTo("Frequent")
    }

    @Test
    fun `labels with too few filings are left out of a model that has enough`() {
        val model = NaiveBayes.train(
            listOf(
                example("Learned", "word"),
                example("Learned", "word"),
                example("Other", "other"),
                example("Other", "other"),
                example("Single", "word"),
            ),
        )
        assertThat(model.labels).containsExactly("Learned", "Other")
        assertThat(model.predict(listOf("word"))?.label).isEqualTo("Learned")
    }

    @Test
    fun `one learned label is not offered as a certainty, because there is nothing to compare it with`() {
        val model = NaiveBayes.train(
            listOf(
                example("Folder", "invoice", "vat"),
                example("Folder", "invoice", "total"),
                example("Folder", "invoice", "tax"),
            ),
        )
        assertThat(model.labels).containsExactly("Folder")
        assertThat(model.predict(listOf("invoice"))).isNull()
        assertThat(model.rank(listOf("invoice"), limit = 3)).isEmpty()
    }

    @Test
    fun `training is deterministic, the same examples give the same answers`() {
        val examples = listOf(
            example("A", "one", "two"),
            example("A", "one", "three"),
            example("B", "four", "five"),
            example("B", "four", "six"),
        )
        val first = NaiveBayes.train(examples).predict(listOf("one", "five"))
        val second = NaiveBayes.train(examples.reversed()).predict(listOf("one", "five"))
        assertThat(first?.label).isEqualTo(second?.label)
        assertThat(first?.probability).isWithin(1e-6f).of(second!!.probability)
    }

    @Test
    fun `a smoothing constant of zero is not allowed to make an unseen word certain`() {
        val model = NaiveBayes.train(
            listOf(
                example("A", "alpha"),
                example("A", "alpha"),
                example("B", "beta"),
                example("B", "beta"),
            ),
            alpha = NaiveBayes.ALPHA,
        )
        val prediction = model.predict(listOf("gamma"))!!
        assertThat(prediction.probability).isWithin(1e-4f).of(0.5f)
    }

    @Test
    fun `labels whose examples had no words give the prior, not a NaN probability`() {
        // Every example is empty (scans with no recognised text): no word is known to any label, so a new document's words cannot
        // favour one label over another. The probabilities stay numbers that sum to one.
        val model = NaiveBayes.train(
            listOf(example("Tax"), example("Tax"), example("Medical"), example("Medical")),
        )
        val ranked = model.rank(listOf("gamma"), limit = 2)
        assertThat(ranked).hasSize(2)
        ranked.forEach { assertThat(it.probability.isNaN()).isFalse() }
        assertThat(ranked.sumOf { it.probability.toDouble() }).isWithin(1e-4).of(1.0)
    }
}
