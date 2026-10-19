// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.TagId
import kotlinx.coroutines.flow.first

/**
 * [RuleDocuments] over the app's repositories (FR-WFL-001).
 *
 * The facts are read from what the pipeline already recorded: the document row, the recognised text of each page, the tags and
 * the extracted values. Nothing is read from the image, so a rule runs in the time it takes to read a few rows.
 */
class RepositoryRuleDocuments(
    private val documentRepo: DocumentRepository,
    private val tagRepo: TagRepository,
    private val folderRepo: FolderRepository,
    private val fieldRepo: ExtractedFieldRepository,
    private val ocr: OcrJob,
) : RuleDocuments {
    override suspend fun facts(id: DocumentId): DocumentFacts? {
        val document = documentRepo.document(id)?.takeUnless { it.isTrashed } ?: return null
        val pages = documentRepo.pages(id)
        val read = pages.mapNotNull { page -> ocr.readRecorded(page) }
        val text = read.joinToString("\n") { it.text }
        // The extracted values, and the total read from the lines when the document has one (FR-WFL-002, amount conditions).
        val values = fieldRepo.get(id).associate { it.field.name to ExtractedValue(it.value, it.confidence) }
        val total = TotalFinder.find(read.flatMap { page -> page.lines.map { it.text } })
        return DocumentFacts(
            documentId = id,
            title = document.title,
            titleLocked = document.titleLocked,
            docType = document.docType,
            typeConfidence = document.typeConfidence,
            sourceMode = document.sourceMode,
            folder = document.folder,
            tags = tagRepo.observeOf(id).first().map { it.id }.toSet(),
            pinned = document.pinned,
            color = document.color,
            pageCount = pages.size,
            text = text,
            firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim(),
            fields = if (total == null) values else values + (TotalFinder.FIELD to total),
        )
    }

    override suspend fun liveDocuments(): List<DocumentId> = documentRepo.observeLive().first().map { it.id }

    override suspend fun titlesExcept(id: DocumentId): List<String> = documentRepo.liveTitlesExcept(id)

    override suspend fun folders(): Set<FolderId> = folderRepo.observeAll().first().map { it.id }.toSet()

    override suspend fun setFolder(id: DocumentId, folder: FolderId?) {
        documentRepo.moveToFolder(listOf(id), folder)
    }

    override suspend fun setPinned(id: DocumentId, pinned: Boolean) {
        documentRepo.setPinned(id, pinned)
    }

    override suspend fun setColor(id: DocumentId, color: DocumentColor?) {
        documentRepo.setColor(id, color)
    }

    /** A rename the person has locked is refused by the repository, and that refusal is what the engine logs as skipped. */
    override suspend fun rename(id: DocumentId, title: String): Boolean {
        if (documentRepo.document(id)?.title == title) return true
        return documentRepo.nameAutomatically(id, title)
    }

    override suspend fun addTags(id: DocumentId, tags: List<TagId>) {
        if (tags.isNotEmpty()) tagRepo.assign(listOf(id), tags)
    }

    override suspend fun removeTags(id: DocumentId, tags: List<TagId>) {
        if (tags.isNotEmpty()) tagRepo.unassign(listOf(id), tags)
    }
}
