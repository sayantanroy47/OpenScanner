// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.RunSourcePdfs
import app.openscanner.core.domain.recipe.RecipeDocument
import app.openscanner.core.domain.rules.RuleEngine
import app.openscanner.core.model.Automation
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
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

    /**
     * The PDF a run [runId] reads for [id] (X7-011, A14-008): a PDF document's own file, or for a scan a copy only this run holds, made
     * the same way Share makes its PDF. Null when there is none. Given back when the run ends.
     */
    suspend fun sourceFor(id: DocumentId, runId: String): File?

    /** The most recent live documents, newest first, for "Run on…" opened with no documents chosen (R.7). */
    suspend fun recent(limit: Int): List<Document>

    /**
     * Gives back the copies [sourceFor] made for run [runId] when the run was never recorded, so they do not wait for the weekly
     * sweep. A recorded run gives them back itself when it ends; nothing is given back here for it.
     */
    suspend fun release(runId: String) {}
}

/** [RecipeDocuments] over the app's document repository. */
@ContributesBinding(AppScope::class, binding = binding<RecipeDocuments>())
@SingleIn(AppScope::class)
@Inject
class RepositoryRecipeDocuments(
    private val repository: DocumentRepository,
    private val runSources: RunSourcePdfs,
) : RecipeDocuments {
    override suspend fun document(id: DocumentId): Document? = repository.document(id)

    override suspend fun pdfFile(id: DocumentId): File? = repository.pdfFile(id)

    override suspend fun sourceFor(id: DocumentId, runId: String): File? = runSources.sourceFor(id, runId)

    override suspend fun recent(limit: Int): List<Document> = repository.observeRecent(limit).first()

    override suspend fun release(runId: String) = runSources.release(runId)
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
 * Resolves the chosen documents to the batch the engine runs. A PDF is copied from its own file; a scan is exported to a PDF for the run,
 * so a copy run takes scans too (A14-008). A document that is not in the library, or whose PDF cannot be had, is counted as skipped.
 */
suspend fun RecipeDocuments.batchOf(ids: List<String>, runId: String): RecipeBatch {
    val included = mutableListOf<RecipeDocument>()
    var skipped = 0
    for (id in ids.distinct()) {
        val documentId = DocumentId(id)
        val document = document(documentId)
        val file = if (document == null) null else sourceFor(documentId, runId)
        if (file == null || document == null) {
            skipped++
        } else {
            included += RecipeDocument(documentId = id, sourcePath = file.absolutePath, title = document.title)
        }
    }
    return RecipeBatch(documents = included, skipped = skipped)
}

/** How many of the chosen documents a copy run takes, and how many it leaves out. */
data class RecipeCount(
    val runnable: Int,
    val skipped: Int,
)

/**
 * The count the setup screen shows, worked out without exporting anything: choosing a document must not make a PDF of it. A scan counts as
 * runnable, because the run exports it; [batchOf] is the same rule with the exports made.
 */
suspend fun RecipeDocuments.countCopyable(ids: List<String>): RecipeCount {
    val distinct = ids.distinct()
    val runnable = distinct.count { id ->
        val documentId = DocumentId(id)
        val document = document(documentId)
        when {
            document == null -> false
            document.kind == DocumentKind.PDF -> pdfFile(documentId) != null
            else -> true
        }
    }
    return RecipeCount(runnable = runnable, skipped = distinct.size - runnable)
}
