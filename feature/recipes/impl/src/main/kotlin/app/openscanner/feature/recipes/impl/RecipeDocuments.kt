// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.recipe.RecipeDocument
import app.openscanner.core.domain.rules.RuleEngine
import app.openscanner.core.model.Automation
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * What a run needs from the library: each chosen document's title and its PDF file, and the recent documents to choose from when
 * none were chosen. A seam, so the run setup is tested without the repository (the same shape as the other features' library seams).
 */
interface RecipeDocuments {
    /** The document, or null when it is not in the library. */
    suspend fun document(id: DocumentId): Document?

    /** The PDF file of a PDF document, or null when the document is not one or its file is missing. */
    suspend fun pdfFile(id: DocumentId): File?

    /** The most recent live documents, newest first, for "Run on…" opened with no documents chosen (R.7). */
    suspend fun recent(limit: Int): List<Document>
}

/** [RecipeDocuments] over the app's document repository. */
@ContributesBinding(AppScope::class, binding = binding<RecipeDocuments>())
@SingleIn(AppScope::class)
@Inject
class RepositoryRecipeDocuments(private val repository: DocumentRepository) : RecipeDocuments {
    override suspend fun document(id: DocumentId): Document? = repository.document(id)

    override suspend fun pdfFile(id: DocumentId): File? = repository.pdfFile(id)

    override suspend fun recent(limit: Int): List<Document> = repository.observeRecent(limit).first()
}

/**
 * "I tap Run" for an automation that changes documents in place (R.7): its steps on each chosen document, each logged with Undo. A
 * seam over the engine, so the run setup is tested without it.
 */
interface InPlaceRuns {
    /** Runs [automation] on [documentIds] and returns how many documents it acted on. */
    suspend fun run(automation: Automation, documentIds: List<DocumentId>): Int
}

/** [InPlaceRuns] over the automation engine. */
@ContributesBinding(AppScope::class, binding = binding<InPlaceRuns>())
@SingleIn(AppScope::class)
@Inject
class EngineInPlaceRuns(private val engine: RuleEngine) : InPlaceRuns {
    override suspend fun run(automation: Automation, documentIds: List<DocumentId>): Int =
        engine.runNow(automation, documentIds).size
}

/** The documents a copy run can take, and how many of the chosen ones it has to leave out because they have no PDF file. */
data class RecipeBatch(
    val documents: List<RecipeDocument>,
    val skipped: Int,
)

/**
 * Resolves the chosen documents to the batch the engine runs: a document with a PDF file is included with its title, and one without is
 * counted as skipped. A copy is made from a PDF, so a scan document is left out rather than failed inside the run.
 */
suspend fun RecipeDocuments.batchOf(ids: List<String>): RecipeBatch {
    val included = mutableListOf<RecipeDocument>()
    var skipped = 0
    for (id in ids.distinct()) {
        val documentId = DocumentId(id)
        val file = pdfFile(documentId)
        val title = document(documentId)?.title
        if (file == null || title == null) {
            skipped++
        } else {
            included += RecipeDocument(documentId = id, sourcePath = file.absolutePath, title = title)
        }
    }
    return RecipeBatch(documents = included, skipped = skipped)
}
