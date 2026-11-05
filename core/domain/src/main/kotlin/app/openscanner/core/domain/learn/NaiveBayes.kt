// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.learn

import kotlin.math.exp
import kotlin.math.ln

/** One filing the person made: the label they chose and the words the document was made of at the time. */
class LabelledExample(
    val label: String,
    val tokens: List<String>,
)

/** The label a classifier picked, with the probability it gives that label among the labels it knows. */
data class Prediction(
    val label: String,
    val probability: Float,
)

/**
 * A multinomial naive Bayes classifier over the words of a document (M6 6.1-03, FR-AI-005).
 *
 * It is the simplest learner that is honest about what it does: a count of how often each word appeared with each label, Laplace
 * smoothing so a word never seen with a label gets a small probability rather than zero, and the prior of each label from how
 * often it was filed. Nothing is fitted by gradient descent, so the model is exactly the counts in the stored examples and can be
 * re-derived from them at any time. A label with fewer than [MIN_EXAMPLES] filings is not learned: one filing is an anecdote, and a
 * guess from it would be a confident-looking wrong answer.
 *
 * The model is built from the examples in the database (`classifier_example`), so there is no second copy to keep in step.
 */
class NaiveBayes private constructor(
    private val documentsPerLabel: Map<String, Int>,
    private val termCounts: Map<String, Map<String, Int>>,
    private val tokensPerLabel: Map<String, Int>,
    private val vocabulary: Int,
    private val documents: Int,
    private val alpha: Double,
) {
    /** The labels this model can answer with. */
    val labels: Set<String> get() = documentsPerLabel.keys

    /**
     * The most probable label for [tokens], with its probability among the labels the model knows. Null until the model knows
     * [MIN_LABELS] labels, each filed [MIN_EXAMPLES] times: a single label is not a choice, so it is never offered as a certainty.
     */
    fun predict(tokens: List<String>): Prediction? = rank(tokens, limit = 1).firstOrNull()

    /**
     * The [limit] most probable labels for [tokens], most probable first, with their probabilities among the labels the model knows. The
     * probabilities of all the labels sum to one, so the second and third are alternatives the person can weigh against the first.
     */
    fun rank(tokens: List<String>, limit: Int): List<Prediction> {
        // One known label is not a choice: its probability is 1 by construction, and a document would be offered that label at
        // full confidence whatever its words are. The probabilities mean something only between two or more alternatives.
        if (documentsPerLabel.size < MIN_LABELS || limit <= 0) return emptyList()
        val scores = documentsPerLabel.keys.associateWith { logScore(it, tokens) }
        val highest = scores.values.max()
        val weights = scores.mapValues { exp(it.value - highest) }
        val total = weights.values.sum()
        return weights.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { Prediction(it.key, (it.value / total).toFloat()) }
    }

    /** The log of P(label) times the probability of every token given the label, up to a constant that is the same for all labels. */
    private fun logScore(label: String, tokens: List<String>): Double {
        val prior = ln(documentsPerLabel.getValue(label).toDouble() / documents)
        val counts = termCounts.getValue(label)
        val denominator = tokensPerLabel.getValue(label) + alpha * vocabulary
        var score = prior
        // With no word known to any label (every example had no text), a word's probability is 1 / 0: there is nothing to learn a
        // word from, so the prior alone decides, rather than an infinite score that makes every probability NaN (A9b-004).
        if (denominator <= 0.0) return score
        for (token in tokens) {
            val seen = counts[token] ?: 0
            score += ln((seen + alpha) / denominator)
        }
        return score
    }

    companion object {
        /** A label needs this many filings before the model answers with it. */
        const val MIN_EXAMPLES: Int = 2

        /** The model answers only when it has at least this many learned labels to choose between. */
        const val MIN_LABELS: Int = 2

        /** Laplace smoothing. One pseudo-count per word keeps an unseen word from ruling a label out. */
        const val ALPHA: Double = 1.0

        /** Builds the model from [examples]. Labels with fewer than [MIN_EXAMPLES] examples are left out. */
        fun train(examples: List<LabelledExample>, alpha: Double = ALPHA): NaiveBayes {
            val byLabel = examples.groupBy { it.label }.filterValues { it.size >= MIN_EXAMPLES }
            val kept = byLabel.values.flatten()
            val termCounts = byLabel.mapValues { (_, rows) ->
                val counts = HashMap<String, Int>()
                rows.forEach { row -> row.tokens.forEach { token -> counts[token] = (counts[token] ?: 0) + 1 } }
                counts
            }
            val vocabulary = termCounts.values.flatMap { it.keys }.toSet().size
            return NaiveBayes(
                documentsPerLabel = byLabel.mapValues { it.value.size },
                termCounts = termCounts,
                tokensPerLabel = termCounts.mapValues { (_, counts) -> counts.values.sum() },
                vocabulary = vocabulary,
                documents = kept.size,
                alpha = alpha,
            )
        }
    }
}
