// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfProtection
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** One PDF document taking part in a merge: which document, its password if it has one, its pages in order, and its bookmarks. */
data class MergeRequest(
    val documentId: DocumentId,
    val password: String?,
    val pages: List<Int>,
    val keepBookmarks: Boolean,
)

/** What a split made: the new documents, and the pages that are larger than the target on their own. */
data class SplitOutcome(val documents: List<Document>, val oversizedPages: List<Int>)

/**
 * The PDF tools as use cases (M3 phase 3.5): the operations the page-tool screens call and nothing else.
 *
 * The rules that decide *how* a change is written live here, next to the planners, so two screens cannot disagree:
 *
 * - page edits on a document are saved in place when the file allows it (FR-PDF-008), and a version snapshot is taken first;
 * - every other result (a merge, a split part, a compressed or protected copy) is a new library document, so the original
 *   is never replaced by a tool that only meant to make a copy;
 * - a full rewrite of an encrypted document is refused, because the writer does not hold its owner password and a rewrite
 *   would silently drop the protection.
 *
 * The operations take the [PdfInfo] they were planned from, so the caller reads the file once and the file is not read twice
 * with two answers. Nothing here keeps a password: the screen passes it in for each call.
 */
class PdfToolActions(
    private val repository: DocumentRepository,
    private val editor: PdfEditor,
    private val dispatchers: AppDispatchers,
    /** Where writes are made before they are adopted by the library, and where size predictions are measured. */
    private val scratchDirectory: File,
) {
    private val predictor = PdfSizePredictor(editor, scratchDirectory)

    /** Opens a PDF document's file to read its pages, bookmarks and permissions. */
    suspend fun inspect(documentId: DocumentId, password: String?): PdfOpenResult = withContext(dispatchers.io) {
        val file = repository.pdfFile(documentId)
        if (!file.isFile) PdfOpenResult.Unreadable(REASON_MISSING) else editor.inspect(file.absolutePath, password)
    }

    /**
     * Saves [pages] as the document's pages: removed ones leave, the rest follow in this order and turn to their rotations.
     * The file is changed in place when it can be; otherwise a new file replaces it, and only for a file that is not encrypted.
     */
    suspend fun editPages(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
    ): OsResult<Unit> = withContext(dispatchers.io) { runPageEdit(documentId, password, info, pages) }

    /** Makes a new document from the given PDF documents, in order (FR-PDF-002). */
    suspend fun merge(requests: List<MergeRequest>, title: String, bookmarkEachFile: Boolean): OsResult<Document> =
        withContext(dispatchers.io) { runMerge(requests, title, bookmarkEachFile) }

    /** Splits a PDF document into new documents, one per part of [mode] (FR-PDF-003). */
    suspend fun split(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        mode: SplitMode,
    ): OsResult<SplitOutcome> = withContext(dispatchers.io) { runSplit(documentId, password, info, mode) }

    /** The predicted size of the document at [compression] (null for no recompression), before anything is written (FR-PDF-004). */
    suspend fun predictCompression(documentId: DocumentId, password: String?, info: PdfInfo, compression: PdfCompression?): OsResult<Long> =
        withContext(dispatchers.io) {
            val title = titleOf(documentId) ?: return@withContext missing()
            OsResult.success(predictor.predict(allPages(documentId, password, info), title, compression))
        }

    /** The best setting whose predicted size is under [targetBytes] (FR-PDF-004's target-size mode). */
    suspend fun fitToTarget(documentId: DocumentId, password: String?, info: PdfInfo, targetBytes: Long): OsResult<CompressFit> =
        withContext(dispatchers.io) {
            val title = titleOf(documentId) ?: return@withContext missing()
            val source = allPages(documentId, password, info)
            OsResult.success(CompressPlanner.fit(targetBytes) { setting -> predictor.predict(source, title, setting) })
        }

    /** Writes a compressed copy of the document as a new document. */
    suspend fun compress(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
    ): OsResult<Document> = withContext(dispatchers.io) {
        writeCopy(documentId, password, info, label = LABEL_COMPRESSED, protection = null, compression = compression)
    }

    /** Writes an AES-256 copy of the document as a new document, with [permissions] (FR-PDF-007). */
    suspend fun protect(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        userPassword: String,
        ownerPassword: String,
        permissions: PdfPermissions,
    ): OsResult<Document> = withContext(dispatchers.io) {
        val problem = PdfPasswords.problem(userPassword, ownerPassword)
        if (problem != null) return@withContext fail<Document>(problem)
        val protection = PdfProtection(
            userPassword = userPassword,
            ownerPassword = PdfPasswords.ownerFor(userPassword, ownerPassword),
            permissions = permissions,
        )
        writeCopy(documentId, password, info, label = LABEL_PROTECTED, protection = protection, compression = null)
    }

    /** Writes a copy of an encrypted document without its password, as a new document (FR-PDF-007: remove restrictions, explicitly). */
    suspend fun unlock(documentId: DocumentId, password: String, info: PdfInfo): OsResult<Document> =
        withContext(dispatchers.io) {
            writeCopy(documentId, password, info, label = LABEL_UNLOCKED, protection = null, compression = null)
        }

    // ---------------------------------------------------------------- the work

    private suspend fun runPageEdit(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
    ): OsResult<Unit> {
        if (!PagePlan.isValid(info.pageCount, pages)) return fail(REASON_EDIT_INVALID)
        val file = repository.pdfFile(documentId)
        val title = titleOf(documentId) ?: return missing()
        val incremental = PagePlan.canSaveIncrementally(PagePlan.removed(info.pageCount, pages), info.bookmarks)
        if (info.encrypted && !incremental) return fail(REASON_ENCRYPTED_REWRITE)
        if (!repository.snapshotPdf(documentId, REASON_EDIT).isSuccess) return fail(REASON_SNAPSHOT)

        val kept = pages.map { PdfSourcePage(index = it.sourceIndex, rotation = it.rotation) }
        if (incremental) {
            when (val saved = editor.editInPlace(file.absolutePath, password, kept)) {
                is PdfInPlaceResult.Saved -> return repository.refreshPdfCounts(documentId, pages.size)
                is PdfInPlaceResult.Failed -> return fail(saved.reasonKey)
                PdfInPlaceResult.NeedsRewrite -> Unit
            }
        }
        val work = repository.pdfWorkFile(documentId)
        val assembly = PdfAssembly(
            destination = work.absolutePath,
            title = title,
            sources = listOf(PdfSource(file.absolutePath, password, kept)),
            bookmarks = BookmarkRemap.remap(info.bookmarks, PagePlan.newIndexOf(pages)),
        )
        return when (val written = editor.assemble(assembly)) {
            is PdfWriteResult.Written -> repository.replacePdfFile(documentId, work, pages.size)
            is PdfWriteResult.Failed -> fail(written.reasonKey)
        }
    }

    private suspend fun runMerge(requests: List<MergeRequest>, title: String, bookmarkEachFile: Boolean): OsResult<Document> {
        if (requests.size < 2) return fail(REASON_MERGE_TWO)
        val inputs = ArrayList<MergeInput>(requests.size)
        for (request in requests) {
            val name = titleOf(request.documentId) ?: return missing()
            val file = repository.pdfFile(request.documentId)
            val opened = editor.inspect(file.absolutePath, request.password)
            if (opened !is PdfOpenResult.Opened) return fail(openFailure(opened))
            inputs += MergeInput(
                path = file.absolutePath,
                password = request.password,
                title = name,
                info = opened.info,
                pages = request.pages,
                keepBookmarks = request.keepBookmarks,
            )
        }
        val plan = MergePlanner.plan(inputs, bookmarkEachFile)
        if (plan.pageCount == 0) return fail(REASON_NO_PAGES)
        val target = scratchFile("merge")
        return when (val written = editor.assemble(PdfAssembly(target.absolutePath, title, plan.sources, plan.bookmarks))) {
            is PdfWriteResult.Written -> repository.createPdfDocument(title, File(written.path), plan.pageCount)
            is PdfWriteResult.Failed -> fail(written.reasonKey)
        }
    }

    private suspend fun runSplit(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        mode: SplitMode,
    ): OsResult<SplitOutcome> {
        val file = repository.pdfFile(documentId)
        val title = titleOf(documentId) ?: return missing()
        val plan = SplitPlanner.plan(mode, info) { page ->
            val single = PdfSource(file.absolutePath, password, listOf(PdfSourcePage(page, info.pages[page].rotation)))
            predictor.predict(single, title, compression = null)
        }
        val parts = when (plan) {
            is SplitPlan.Parts -> plan
            is SplitPlan.Invalid -> return fail(plan.reasonKey)
        }
        val written = ArrayList<Pair<File, Int>>(parts.parts.size)
        try {
            for ((position, part) in parts.parts.withIndex()) {
                val target = scratchFile("split")
                val pages = part.map { PdfSourcePage(index = it, rotation = info.pages[it].rotation) }
                val bookmarks = BookmarkRemap.remap(info.bookmarks, part.withIndex().associate { (place, page) -> page to place })
                val assembly = PdfAssembly(
                    destination = target.absolutePath,
                    title = partTitle(title, position + 1, parts.parts.size),
                    sources = listOf(PdfSource(file.absolutePath, password, pages)),
                    bookmarks = bookmarks,
                )
                when (val result = editor.assemble(assembly)) {
                    is PdfWriteResult.Written -> written += File(result.path) to part.size
                    is PdfWriteResult.Failed -> return fail(result.reasonKey)
                }
            }
            val documents = ArrayList<Document>(written.size)
            for ((position, pair) in written.withIndex()) {
                val partName = partTitle(title, position + 1, written.size)
                val document = repository.createPdfDocument(partName, pair.first, pair.second).getOrNull()
                    ?: return fail(REASON_WRITE)
                documents += document
            }
            return OsResult.success(SplitOutcome(documents, parts.oversizedPages))
        } finally {
            written.forEach { (scratch, _) -> scratch.delete() }
        }
    }

    private suspend fun writeCopy(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        label: String,
        protection: PdfProtection?,
        compression: PdfCompression?,
    ): OsResult<Document> {
        val file = repository.pdfFile(documentId)
        val title = titleOf(documentId) ?: return missing()
        val copyTitle = "$title ($label)"
        val target = scratchFile("copy")
        val assembly = PdfAssembly(
            destination = target.absolutePath,
            title = copyTitle,
            sources = listOf(PdfSource(file.absolutePath, password, allPageList(info))),
            bookmarks = info.bookmarks,
            protection = protection,
            compression = compression,
        )
        return when (val written = editor.assemble(assembly)) {
            is PdfWriteResult.Written -> repository.createPdfDocument(copyTitle, File(written.path), info.pageCount)
            is PdfWriteResult.Failed -> fail(written.reasonKey)
        }
    }

    private suspend fun titleOf(documentId: DocumentId): String? = repository.document(documentId)?.title

    private fun allPages(documentId: DocumentId, password: String?, info: PdfInfo): PdfSource =
        PdfSource(repository.pdfFile(documentId).absolutePath, password, allPageList(info))

    private fun allPageList(info: PdfInfo): List<PdfSourcePage> =
        info.pages.mapIndexed { index, page -> PdfSourcePage(index = index, rotation = page.rotation) }

    private fun scratchFile(purpose: String): File {
        scratchDirectory.mkdirs()
        return File(scratchDirectory, "$purpose-${UUID.randomUUID()}.pdf")
    }

    private fun openFailure(result: PdfOpenResult): String = when (result) {
        PdfOpenResult.PasswordRequired -> REASON_PASSWORD_REQUIRED
        PdfOpenResult.WrongPassword -> REASON_WRONG_PASSWORD
        is PdfOpenResult.Unreadable -> result.reasonKey
        is PdfOpenResult.Opened -> REASON_UNREADABLE
    }

    companion object {
        const val REASON_MISSING = "pdf_missing"
        const val REASON_UNREADABLE = "pdf_unreadable"
        const val REASON_PASSWORD_REQUIRED = "pdf_password_required"
        const val REASON_WRONG_PASSWORD = "pdf_wrong_password"
        const val REASON_EDIT_INVALID = "pdf_edit_invalid"
        const val REASON_ENCRYPTED_REWRITE = "pdf_edit_encrypted_rewrite"
        const val REASON_SNAPSHOT = "pdf_snapshot_failed"
        const val REASON_MERGE_TWO = "pdf_merge_needs_two"
        const val REASON_NO_PAGES = "pdf_no_pages"
        const val REASON_WRITE = "pdf_write_failed"
        const val REASON_EDIT = "edit-pages"
        const val LABEL_COMPRESSED = "compressed"
        const val LABEL_PROTECTED = "protected"
        const val LABEL_UNLOCKED = "unlocked"

        /** A part's title, numbered, e.g. "Contract (part 2 of 5)". */
        fun partTitle(title: String, part: Int, parts: Int): String = "$title (part $part of $parts)"

        private fun <T> fail(reasonKey: String): OsResult<T> = OsResult.failure(OsError.Failed(reasonKey))

        private fun <T> missing(): OsResult<T> = OsResult.failure(OsError.NotFound)
    }
}
