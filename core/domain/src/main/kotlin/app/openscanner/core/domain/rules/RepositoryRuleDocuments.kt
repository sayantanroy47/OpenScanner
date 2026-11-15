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
import app.openscanner.core.model.Page
import app.openscanner.core.model.TagId
import kotlinx.coroutines.flow.first
import java.io.File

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
    /**
     * The text and total last read for a few documents, each with the stamp of the files it was read from. The engine asks for
     * a document's facts several times per automation and per step, and the steps never change the text; reading and decoding
     * every page's OCR file each time cost thousands of file reads for one finished document.
     */
    private val recent = object : LinkedHashMap<DocumentId, ReadText>(CACHED_DOCUMENTS, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DocumentId, ReadText>?): Boolean = size > CACHED_DOCUMENTS
    }

    override suspend fun facts(id: DocumentId): DocumentFacts? {
        val document = documentRepo.document(id)?.takeUnless { it.isTrashed } ?: return null
        val pages = documentRepo.pages(id)
        val (_, text, total) = readText(id, pages)
        // The extracted values, and the total read from the lines when the document has one (FR-WFL-002, amount conditions).
        val values = fieldRepo.get(id).associate { it.field.name to ExtractedValue(it.value, it.confidence) }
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

    /**
     * The recognised text of [pages] and the total found in it, read again only when a page, its OCR file or its render has
     * changed since the last read. The stamp covers what [OcrJob.readRecorded] looks at: the page row, the OCR file's time and
     * length, and the render's time (a newer render makes the recorded text stale).
     */
    private suspend fun readText(id: DocumentId, pages: List<Page>): ReadText {
        val stamp = pages.map { page ->
            Triple(page, ocr.resultStamp(page), File(page.renderPath ?: page.originalPath).lastModified())
        }
        synchronized(recent) { recent[id] }?.takeIf { it.stamp == stamp }?.let { return it }
        val read = pages.mapNotNull { page -> ocr.readRecorded(page) }
        val text = read.joinToString("\n") { it.text }
        val total = TotalFinder.find(read.flatMap { page -> page.lines.map { it.text } })
        return ReadText(stamp, text, total).also { synchronized(recent) { recent[id] = it } }
    }

    /** A document's text and total as read, with the stamp of the files they came from. */
    private data class ReadText(val stamp: List<Any>, val text: String, val total: ExtractedValue?)

    override suspend fun liveDocuments(): List<DocumentId> = documentRepo.observeLive().first().map { it.id }

    override suspend fun titlesExcept(id: DocumentId): List<String> = documentRepo.liveTitlesExcept(id)

    override suspend fun folders(): Set<FolderId> = folderRepo.observeAll().first().map { it.id }.toSet()

    override suspend fun liveTags(): Set<TagId> = tagRepo.observeAll().first().map { it.id }.toSet()

    // The writes below throw when the repository refuses them (a folder deleted since the plan, a database error). The engine then
    // leaves the entry PENDING, so the log does not claim a change that never happened (A11e).
    override suspend fun setFolder(id: DocumentId, folder: FolderId?) {
        documentRepo.moveToFolder(listOf(id), folder).getOrThrow()
    }

    override suspend fun setPinned(id: DocumentId, pinned: Boolean) {
        documentRepo.setPinned(id, pinned).getOrThrow()
    }

    override suspend fun setColor(id: DocumentId, color: DocumentColor?) {
        documentRepo.setColor(id, color).getOrThrow()
    }

    /** A rename the person has locked is refused by the repository, and that refusal is what the engine logs as skipped. */
    override suspend fun rename(id: DocumentId, title: String): Boolean {
        if (documentRepo.document(id)?.title == title) return true
        return documentRepo.nameAutomatically(id, title)
    }

    /**
     * A tag deleted since the automation was saved is not linked: a link to a missing tag would be a dangling row, and it would make
     * the rest of the step fail. The other tags are added as asked (A11e).
     */
    override suspend fun addTags(id: DocumentId, tags: List<TagId>) {
        val existing = existingTags(tags)
        if (existing.isNotEmpty()) tagRepo.assign(listOf(id), existing).getOrThrow()
    }

    override suspend fun removeTags(id: DocumentId, tags: List<TagId>) {
        if (tags.isNotEmpty()) tagRepo.unassign(listOf(id), tags).getOrThrow()
    }

    /** The tags of [tags] that still exist, in the order asked. */
    private suspend fun existingTags(tags: List<TagId>): List<TagId> {
        if (tags.isEmpty()) return emptyList()
        val known = tagRepo.observeAll().first().map { it.id }.toSet()
        return tags.filter { it in known }
    }

    private companion object {
        /** How many documents' text is kept: enough for a scheduled run's working set, small enough not to matter in memory. */
        const val CACHED_DOCUMENTS = 4
        const val LOAD_FACTOR = 0.75f
    }
}
