// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.learn

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.ClassifierDao
import app.openscanner.core.database.ClassifierExampleEntity
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * The examples the personal classifier learns from (M6 6.1-03, FR-AI-005), kept in the database.
 *
 * Each filing the person confirms or corrects is one example: the label they chose and the words of the document at that time. The
 * model is rebuilt from these rows whenever it is needed ([model]), so the examples are the whole of what the classifier knows, and
 * forgetting a filing (an undo) removes exactly what it taught.
 */
class ClassifierRepository(
    private val dao: ClassifierDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** A model trained on [rows] examples. The count is checked on each read, so an example written elsewhere still retrains it. */
    private class Trained(val rows: Int, val model: NaiveBayes)

    private val cacheLock = Mutex()

    /**
     * The last model per label kind. Training reads every example of the kind, and a pipeline run asks for the same kind once per document,
     * so the model is kept until an example of its kind changes (library-organise #18).
     */
    private val trained = HashMap<String, Trained>()

    /** Records that [documentId] was filed under [label] of [labelKind], with the words [tokens] it was made of. Replaces its earlier example of that kind. */
    suspend fun learn(documentId: DocumentId, labelKind: String, label: String, tokens: List<String>): Unit = withContext(dispatchers.io) {
        dao.upsert(
            ClassifierExampleEntity(
                documentId = documentId.value,
                labelKind = labelKind,
                label = label,
                tokens = tokens.joinToString(" "),
                learnedAt = now(),
            ),
        )
        // An upsert that replaces an example keeps the count the same, so the cached model is dropped rather than trusted on count alone.
        cacheLock.withLock { trained -= labelKind }
    }

    /** Removes what [documentId] taught the learner for [labelKind]; used when the filing that taught it is undone. */
    suspend fun forget(documentId: DocumentId, labelKind: String): Unit = withContext(dispatchers.io) {
        dao.forget(documentId.value, labelKind)
        cacheLock.withLock { trained -= labelKind }
    }

    /** The examples of one label kind, as the classifier reads them. */
    suspend fun examples(labelKind: String): List<LabelledExample> = withContext(dispatchers.io) {
        dao.examples(labelKind).map { row ->
            LabelledExample(label = row.label, tokens = row.tokens.split(' ').filter(String::isNotEmpty))
        }
    }

    /**
     * The classifier for one label kind, trained on every example of that kind. Training is CPU work, so it runs on the IO dispatcher
     * rather than on the caller's (library-organise #13), and a model already trained on the same number of examples is reused.
     */
    suspend fun model(labelKind: String): NaiveBayes = withContext(dispatchers.io) {
        cacheLock.withLock {
            val rows = dao.count(labelKind)
            trained[labelKind]?.takeIf { it.rows == rows }?.let { return@withLock it.model }
            val model = NaiveBayes.train(examples(labelKind))
            trained[labelKind] = Trained(rows, model)
            model
        }
    }

    suspend fun count(labelKind: String): Int = withContext(dispatchers.io) { dao.count(labelKind) }
}
