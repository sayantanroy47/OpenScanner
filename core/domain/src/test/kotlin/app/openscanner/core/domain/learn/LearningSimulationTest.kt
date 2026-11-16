// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.learn

import app.openscanner.core.domain.suggest.SuggestionFixture
import app.openscanner.core.domain.suggest.SuggestionKinds
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.random.Random

/**
 * The exit criterion of M6 6.1 (FR-AI-005): the correction rate drops by at least 30 % after 50 filed documents.
 *
 * A labelled synthetic sequence stands in for a person's filing. Each of 60 documents is made of words from its own folder's
 * vocabulary, a few words shared by every folder, and two words borrowed from another folder (the confusion a real library has). The
 * classifier is asked where each document goes before the person files it; a correction is any answer that is not the folder the person
 * chose, including no answer at all. The rate over the first ten documents, before anything is learned, is the baseline; the rate over
 * the ten documents filed after the first fifty is what learning achieved. The sequence is seeded, so the result is the same every run.
 *
 * The learner is the real one: the examples go through [app.openscanner.core.domain.learn.ClassifierRepository] into the in-memory
 * `classifier_example` table, and every prediction rebuilds the model from those rows.
 */
class LearningSimulationTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }

    private val folders = listOf("Tax", "Insurance", "Utilities", "Medical")

    private val vocabulary: Map<String, List<String>> = mapOf(
        "Tax" to listOf("invoice", "vat", "net", "total", "return", "allowance", "hmrc", "income"),
        "Insurance" to listOf("policy", "premium", "cover", "excess", "claim", "renewal", "insurer", "coverage"),
        "Utilities" to listOf("meter", "kilowatt", "reading", "tariff", "supplier", "standing", "gas", "usage"),
        "Medical" to listOf("prescription", "dosage", "clinic", "doctor", "patient", "referral", "pharmacy", "appointment"),
    )

    private val shared = listOf("page", "dear", "customer", "reference", "date", "account", "address", "number", "contact", "thank")

    /** A synthetic document of [folder]: nine of its own words, three shared words, and two words of another folder. */
    private fun document(random: Random, folder: String): List<String> {
        val own = vocabulary.getValue(folder)
        val other = vocabulary.getValue(folders.filter { it != folder }.random(random))
        val words = mutableListOf<String>()
        repeat(9) { words += own[random.nextInt(own.size)] }
        repeat(3) { words += shared[random.nextInt(shared.size)] }
        repeat(2) { words += other[random.nextInt(other.size)] }
        return words.shuffled(random)
    }

    /** Runs the sequence and returns, for each document, whether the classifier needed a correction for it. */
    private suspend fun runSequence(seed: Int, count: Int, learn: Boolean, learner: SuggestionFixture = world): List<Boolean> {
        val random = Random(seed)
        return (0 until count).map { index ->
            val folder = folders.random(random)
            val words = document(random, folder)
            val answer = learner.classifier.model(SuggestionKinds.FOLDER).predict(words)?.label
            if (learn) learner.classifier.learn(DocumentId("doc-$index"), SuggestionKinds.FOLDER, folder, words)
            answer != folder
        }
    }

    @Test
    fun `after fifty filed documents the correction rate is at least thirty per cent below the baseline`() = runTest {
        val corrections = runSequence(seed = 2026, count = 60, learn = true)
        val baseline = corrections.take(10).count { it }.toDouble() / 10
        val afterFifty = corrections.drop(50).count { it }.toDouble() / 10
        assertThat(afterFifty).isAtMost(baseline * 0.7)
    }

    @Test
    fun `the learner's answers improve as the filings build up, not only at the end`() = runTest {
        val corrections = runSequence(seed = 2026, count = 60, learn = true)
        val early = corrections.take(20).count { it }
        val late = corrections.drop(40).count { it }
        assertThat(late).isLessThan(early)
    }

    @Test
    fun `without learning every document needs a correction, so the learning is what makes the difference`() = runTest {
        val untaught = runSequence(seed = 2026, count = 60, learn = false)
        assertThat(untaught.all { it }).isTrue()
    }

    @Test
    fun `the same seeded sequence gives the same corrections every run`() = runTest {
        val first = runSequence(seed = 7, count = 30, learn = true)
        // A second learner, so the second run starts where the first did and not from the examples the first one filed.
        val second = runSequence(seed = 7, count = 30, learn = true, learner = SuggestionFixture(temp))
        assertThat(second).isEqualTo(first)
    }

    @Test
    fun `forgetting a filing takes away what it taught, so the answer can change back`() = runTest {
        val words = vocabulary.getValue("Tax")
        repeat(3) { index -> world.classifier.learn(DocumentId("tax-$index"), SuggestionKinds.FOLDER, "Tax", words) }
        repeat(3) { index ->
            world.classifier.learn(DocumentId("med-$index"), SuggestionKinds.FOLDER, "Medical", vocabulary.getValue("Medical"))
        }
        assertThat(world.classifier.model(SuggestionKinds.FOLDER).predict(words)?.label).isEqualTo("Tax")
        repeat(3) { index -> world.classifier.forget(DocumentId("tax-$index"), SuggestionKinds.FOLDER) }
        assertThat(world.classifier.model(SuggestionKinds.FOLDER).labels).containsExactly("Medical")
    }
}
