// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfProtection
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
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
    /** The one versioning service: a change to a PDF's file is snapshotted through it before the change (FR-LIB-012). */
    private val versions: DocumentVersions,
) : PdfToolApi {
    private val predictor = PdfSizePredictor(editor, scratchDirectory)

    override fun pdfDocuments(): Flow<List<Document>> =
        repository.observeLive().map { documents -> documents.filter { it.kind == DocumentKind.PDF } }

    override suspend fun document(documentId: DocumentId): Document? = withContext(dispatchers.io) {
        repository.document(documentId)
    }

    override suspend fun inspect(documentId: DocumentId, password: String?): PdfOpenResult = withContext(dispatchers.io) {
        val file = repository.pdfFile(documentId) ?: return@withContext PdfOpenResult.Unreadable(missingReason(documentId))
        editor.inspect(file.absolutePath, password)
    }

    override suspend fun editPages(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Unit> = withContext(dispatchers.io) { runPageEdit(documentId, password, info, pages, onProgress) }

    override suspend fun merge(
        requests: List<MergeRequest>,
        title: String,
        bookmarkEachFile: Boolean,
        onProgress: PageProgress?,
    ): OsResult<Document> = withContext(dispatchers.io) { runMerge(requests, title, bookmarkEachFile, onProgress) }

    override suspend fun split(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        mode: SplitMode,
        onProgress: PageProgress?,
    ): OsResult<SplitOutcome> = withContext(dispatchers.io) { runSplit(documentId, password, info, mode, onProgress) }

    override suspend fun predictCompression(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression?,
    ): OsResult<Long> = predictCompression(documentId, password, info, compression, onProgress = null)

    override suspend fun predictCompression(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression?,
        onProgress: PageProgress?,
    ): OsResult<Long> = withContext(dispatchers.io) {
        val title = titleOf(documentId) ?: return@withContext missing()
        val source = sourceOf(documentId, password, info) ?: return@withContext missingFor<Long>(documentId)
        try {
            OsResult.success(predictor.predict(source, title, compression, onProgress))
        } catch (error: SizePredictionException) {
            fail<Long>(REASON_PREDICTION)
        }
    }

    override suspend fun fitToTarget(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        targetBytes: Long,
    ): OsResult<CompressFit> = fitToTarget(documentId, password, info, targetBytes, onProgress = null)

    override suspend fun fitToTarget(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        targetBytes: Long,
        onProgress: PageProgress?,
    ): OsResult<CompressFit> = withContext(dispatchers.io) {
        val title = titleOf(documentId) ?: return@withContext missing()
        val source = sourceOf(documentId, password, info) ?: return@withContext missingFor<CompressFit>(documentId)
        // The bisection measures a few settings; the fall-back can measure every one. The count stays one short of the end until
        // the search is over, so a search that needs fewer settings jumps to done rather than claiming it early.
        val most = CompressPlanner.LADDER.size
        var measured = 0
        onProgress?.invoke(0, most)
        try {
            val fit = CompressPlanner.fit(targetBytes) { setting ->
                predictor.predict(source, title, setting).also {
                    measured++
                    onProgress?.invoke(minOf(measured, most - 1), most)
                }
            }
            onProgress?.invoke(most, most)
            OsResult.success(fit)
        } catch (error: SizePredictionException) {
            fail<CompressFit>(REASON_PREDICTION)
        }
    }

    override suspend fun compress(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Document> = withContext(dispatchers.io) {
        // A compressed copy is a full rewrite, and the writer holds no owner password: written, it would come out with no password at
        // all, so "Make smaller" would quietly remove a file's protection (A4a-002). Refused, as compressing in place is.
        if (info.encrypted) return@withContext fail<Document>(REASON_ENCRYPTED_REWRITE)
        writeCopy(
            documentId,
            password,
            info,
            label = LABEL_COMPRESSED,
            protection = null,
            compression = compression,
            onProgress = onProgress,
        )
    }

    override suspend fun protect(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        userPassword: String,
        ownerPassword: String,
        permissions: PdfPermissions,
        onProgress: PageProgress?,
    ): OsResult<Document> = withContext(dispatchers.io) {
        val problem = PdfPasswords.problem(userPassword, ownerPassword)
        if (problem != null) return@withContext fail<Document>(problem)
        val protection = PdfProtection(
            userPassword = userPassword,
            ownerPassword = PdfPasswords.ownerFor(userPassword, ownerPassword, restricted = permissions != PdfPermissions.ALL),
            permissions = permissions,
        )
        writeCopy(documentId, password, info, label = LABEL_PROTECTED, protection = protection, compression = null, onProgress = onProgress)
    }

    override suspend fun unlock(documentId: DocumentId, password: String?, info: PdfInfo, onProgress: PageProgress?): OsResult<Document> =
        withContext(dispatchers.io) {
            writeCopy(documentId, password, info, label = LABEL_UNLOCKED, protection = null, compression = null, onProgress = onProgress)
        }

    override suspend fun images(documentId: DocumentId, password: String?): PdfReadResult<List<PdfImageInfo>> =
        withContext(dispatchers.io) {
            val file = repository.pdfFile(documentId) ?: return@withContext PdfReadResult.Unreadable(missingReason(documentId))
            editor.images(file.absolutePath, password)
        }

    override suspend fun textLines(
        documentId: DocumentId,
        password: String?,
        pageIndex: Int,
    ): PdfReadResult<List<PdfTextLine>> = withContext(dispatchers.io) {
        val file = repository.pdfFile(documentId) ?: return@withContext PdfReadResult.Unreadable(missingReason(documentId))
        editor.textLines(file.absolutePath, password, pageIndex)
    }

    override suspend fun editContent(
        documentId: DocumentId,
        password: String?,
        edits: List<PdfContentEdit>,
    ): ContentEditOutcome = withContext(dispatchers.io) { runContentEdit(documentId, password, edits) }

    override suspend fun restoreVersion(documentId: DocumentId, snapshotId: String): OsResult<Unit> = withContext(dispatchers.io) {
        // A restore writes the file, so it waits for any other write of it (the lock is shared with the edits).
        val restore = suspend { versions.restore(documentId.value, snapshotId) { repository.document(documentId)?.pageCount } }
        val restored = repository.pdfFile(documentId)?.let { PdfFileLocks.of(it).withLock { restore() } } ?: restore()
        if (restored) OsResult.success(Unit) else fail(REASON_RESTORE)
    }

    override suspend fun newestVersionId(documentId: DocumentId): String? =
        withContext(dispatchers.io) { versions.list(documentId.value).firstOrNull()?.id }

    override suspend fun compressInPlace(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
    ): OsResult<Unit> = compressInPlace(documentId, password, info, compression, onProgress = null)

    override suspend fun compressInPlace(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Unit> = withContext(dispatchers.io) { runCompressInPlace(documentId, password, info, compression, onProgress) }

    // ---------------------------------------------------------------- the work

    private suspend fun runPageEdit(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Unit> {
        val own = ownOnly(pages, documentId)
        if (!PagePlan.isValid(info.pageCount, own)) return fail(REASON_EDIT_INVALID)
        val file = repository.pdfFile(documentId) ?: return missingFor(documentId)
        return PdfFileLocks.of(file).withLock {
            // Another screen may have saved the file since this one read it, so the page numbers are checked against the file as it is now.
            val now = when (val opened = editor.inspect(file.absolutePath, password)) {
                is PdfOpenResult.Opened -> opened.info
                else -> return@withLock fail<Unit>(openFailure(opened))
            }
            if (!PagePlan.isValid(now.pageCount, own)) return@withLock fail<Unit>(REASON_EDIT_INVALID)
            editPagesLocked(documentId, file, password, now, own, pages, onProgress)
        }
    }

    /** The page edit itself, run under the file's lock: no other write of the file runs while it is saved. */
    private suspend fun editPagesLocked(
        documentId: DocumentId,
        file: File,
        password: String?,
        info: PdfInfo,
        own: List<OutputPage>,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Unit> {
        val title = titleOf(documentId) ?: return missing()
        val incremental = PagePlan.isInPlaceResult(own) &&
            PagePlan.canSaveIncrementally(PagePlan.removed(info.pageCount, own), info.bookmarks)
        if (info.encrypted && !incremental) return fail(REASON_ENCRYPTED_REWRITE)
        val loaded = insertedFiles(own, documentId)
        val inserted = loaded.getOrNull() ?: return fail(loaded.errorOrNull()?.messageKey ?: REASON_UNREADABLE)
        if (versions.snapshotPdf(documentId.value, REASON_EDIT) == null) return fail(REASON_SNAPSHOT)

        val kept = own.map { PdfSourcePage(index = it.sourceIndex, rotation = it.rotation) }
        if (incremental) {
            when (val saved = editor.editInPlace(file.absolutePath, password, kept)) {
                // The file is already saved: its counts follow even under a Stop, so the row never disagrees with it (A6b-030).
                is PdfInPlaceResult.Saved -> return withContext(NonCancellable) { repository.refreshPdfCounts(documentId, pages.size) }

                is PdfInPlaceResult.Failed -> return fail(saved.reasonKey)

                // The writer could not save in place, so it would rewrite the file, and a rewrite of an encrypted file drops its
                // protection: the edit is refused instead, as it is for an edit that was never incremental.
                PdfInPlaceResult.NeedsRewrite -> if (info.encrypted) return fail(REASON_ENCRYPTED_REWRITE)
            }
        }
        val work = repository.pdfWorkFile(documentId)
        val assembly = PdfAssembly(
            destination = work.absolutePath,
            title = title,
            sources = AssemblyRuns.runs(own, file.absolutePath, password, inserted),
            bookmarks = BookmarkRemap.remap(info.bookmarks, PagePlan.ownPositions(own)),
            onPage = onProgress,
        )
        onProgress?.invoke(0, own.size)
        return when (val written = editor.assemble(assembly)) {
            is PdfWriteResult.Written -> replaceWhole(documentId, work, pages.size)
            is PdfWriteResult.Failed -> fail(written.reasonKey)
        }
    }

    /**
     * Moves a finished rewrite over the document's file and records its counts, as one step that a Stop cannot cut in two (A6b-030):
     * the file and the row always agree. The change is saved, and its version was snapshotted before it, so it is not rolled back.
     */
    private suspend fun replaceWhole(documentId: DocumentId, work: File, pageCount: Int): OsResult<Unit> =
        withContext(NonCancellable) { repository.replacePdfFile(documentId, work, pageCount) }

    /**
     * Adopts a finished write into the library as new documents (A6b-030). Once the file is whole, a Stop must not leave half of the
     * adoption behind, so it runs to its end whatever happens to the caller. When the caller was stopped meanwhile, the documents it
     * made are removed again and the stop goes on to the caller, so "Stopped. Nothing was changed." stays true; a caller still
     * waiting gets the result.
     */
    private suspend fun <T> adopting(madeOf: (T) -> List<DocumentId>, adopt: suspend () -> OsResult<T>): OsResult<T> {
        val caller = currentCoroutineContext()
        val adopted = withContext(NonCancellable) {
            val result = adopt()
            if (!caller.isActive) {
                result.getOrNull()?.let(madeOf)?.forEach { repository.purge(it, deleteExports = true) }
            }
            result
        }
        caller.ensureActive()
        return adopted
    }

    private suspend fun adoptingOne(adopt: suspend () -> OsResult<Document>): OsResult<Document> =
        adopting({ document -> listOf(document.id) }, adopt)

    /**
     * Snapshots the file, then applies [edits] to it (phase 5.5, FR-PDF-012). The snapshot is kept whatever the edit does, so an undo
     * always has the version the edit started from. A saved edit refreshes the document's size.
     */
    private suspend fun runContentEdit(
        documentId: DocumentId,
        password: String?,
        edits: List<PdfContentEdit>,
    ): ContentEditOutcome {
        val file = repository.pdfFile(documentId)
            ?: return ContentEditOutcome(PdfContentResult.Failed(missingReason(documentId)), null)
        if (edits.isEmpty()) return ContentEditOutcome(PdfContentResult.Failed(REASON_EDIT_INVALID), null)
        return PdfFileLocks.of(file).withLock { editContentLocked(documentId, file, password, edits) }
    }

    private suspend fun editContentLocked(
        documentId: DocumentId,
        file: File,
        password: String?,
        edits: List<PdfContentEdit>,
    ): ContentEditOutcome {
        val snapshot = versions.snapshotPdf(documentId.value, REASON_CONTENT_EDIT)
            ?: return ContentEditOutcome(PdfContentResult.Failed(REASON_SNAPSHOT), null)
        val result = editor.editContent(file.absolutePath, password, edits)
        if (result is PdfContentResult.Saved) {
            withContext(NonCancellable) { repository.refreshPdfCounts(documentId, repository.document(documentId)?.pageCount ?: 0) }
        }
        return ContentEditOutcome(result, snapshot)
    }

    /**
     * Writes [compression] over the document's own file (FR-PDF-020): a snapshot first, then the copy is written beside the file and
     * replaces it. An encrypted file is refused, because the writer does not hold its owner password.
     */
    private suspend fun runCompressInPlace(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Unit> {
        val file = repository.pdfFile(documentId) ?: return missingFor(documentId)
        return PdfFileLocks.of(file).withLock { compressInPlaceLocked(documentId, file, password, info, compression, onProgress) }
    }

    private suspend fun compressInPlaceLocked(
        documentId: DocumentId,
        file: File,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Unit> {
        val title = titleOf(documentId) ?: return missing()
        if (info.encrypted) return fail(REASON_ENCRYPTED_REWRITE)
        if (versions.snapshotPdf(documentId.value, REASON_COMPRESS_IN_PLACE) == null) return fail(REASON_SNAPSHOT)
        val work = repository.pdfWorkFile(documentId)
        val assembly = PdfAssembly(
            destination = work.absolutePath,
            title = title,
            sources = listOf(PdfSource(file.absolutePath, password, allPageList(info))),
            bookmarks = info.bookmarks,
            compression = compression,
            onPage = onProgress,
        )
        onProgress?.invoke(0, info.pageCount)
        return try {
            when (val written = editor.assemble(assembly)) {
                is PdfWriteResult.Written -> replaceWhole(documentId, work, info.pageCount)
                is PdfWriteResult.Failed -> fail(written.reasonKey)
            }
        } finally {
            // The original is replaced only by a whole copy (replaceWhole moves it, so nothing is left here then). A copy that was
            // stopped or failed is removed, and the original is as it was.
            work.delete()
        }
    }

    private suspend fun runMerge(
        requests: List<MergeRequest>,
        title: String,
        bookmarkEachFile: Boolean,
        onProgress: PageProgress?,
    ): OsResult<Document> {
        if (requests.size < 2) return fail(REASON_MERGE_TWO)
        val inputs = ArrayList<MergeInput>(requests.size)
        val carried = ArrayList<Carried>(requests.size)
        for (request in requests) {
            // The bookmark takes the title of the document the request names: the PDF copy's, for a scan (A6-011).
            val name = titleOf(request.documentId) ?: return missing()
            val file = repository.pdfFile(request.documentId) ?: return missingFor(request.documentId)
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
            carried += Carried(request.password, opened.info)
        }
        val decided = protectionFor(carried)
        if (decided.errorOrNull() != null) return fail(reasonOf(decided))
        val plan = MergePlanner.plan(inputs, bookmarkEachFile)
        if (plan.pageCount == 0) return fail(REASON_NO_PAGES)
        val target = scratchFile("merge")
        onProgress?.invoke(0, plan.pageCount)
        val assembly = PdfAssembly(
            target.absolutePath,
            title,
            plan.sources,
            plan.bookmarks,
            protection = decided.getOrNull(),
            onPage = onProgress,
        )
        return try {
            when (val written = editor.assemble(assembly)) {
                is PdfWriteResult.Written -> adoptingOne { repository.createToolDocument(title, File(written.path), plan.pageCount) }
                is PdfWriteResult.Failed -> fail(written.reasonKey)
            }
        } finally {
            // A document that was made has taken the file; a failed one leaves it behind, so it is removed either way.
            target.delete()
        }
    }

    private suspend fun runSplit(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        mode: SplitMode,
        onProgress: PageProgress?,
    ): OsResult<SplitOutcome> {
        val file = repository.pdfFile(documentId) ?: return missingFor(documentId)
        val title = titleOf(documentId) ?: return missing()
        val decided = protectionFor(listOf(Carried(password, info)))
        if (decided.errorOrNull() != null) return fail(reasonOf(decided))
        var measured = 0
        val plan = try {
            SplitPlanner.plan(
                mode,
                info,
                // Two pages measured as one file: its fixed part is counted once, which is how a part's size is estimated (SplitPlanner).
                pairBytes = { first, second ->
                    val pair = PdfSource(
                        file.absolutePath,
                        password,
                        listOf(PdfSourcePage(first, info.pages[first].rotation), PdfSourcePage(second, info.pages[second].rotation)),
                    )
                    predictor.predict(pair, title, compression = null)
                },
            ) { page ->
                val single = PdfSource(file.absolutePath, password, listOf(PdfSourcePage(page, info.pages[page].rotation)))
                predictor.predict(single, title, compression = null).also {
                    // A split by size measures every page before it writes anything, so the pages measured count as progress.
                    measured++
                    onProgress?.invoke(measured, info.pageCount)
                }
            }
        } catch (error: SizePredictionException) {
            return fail(REASON_PREDICTION)
        }
        val parts = when (plan) {
            is SplitPlan.Parts -> plan
            is SplitPlan.Invalid -> return fail(plan.reasonKey)
        }
        val written = ArrayList<Pair<File, Int>>(parts.parts.size)
        // Progress counts the pages of every part together, so a split of 12 pages reads "Page 7 of 12" across its parts.
        val totalPages = parts.parts.sumOf { it.size }
        onProgress?.invoke(0, totalPages)
        var pagesBefore = 0
        try {
            for ((position, part) in parts.parts.withIndex()) {
                val target = scratchFile("split")
                val pages = part.map { PdfSourcePage(index = it, rotation = info.pages[it].rotation) }
                val bookmarks = BookmarkRemap.remap(info.bookmarks, part.withIndex().associate { (place, page) -> page to place })
                val before = pagesBefore
                val partProgress: PageProgress? = onProgress?.let { report -> { done: Int, _: Int -> report(before + done, totalPages) } }
                val assembly = PdfAssembly(
                    destination = target.absolutePath,
                    title = partTitle(title, position + 1, parts.parts.size),
                    sources = listOf(PdfSource(file.absolutePath, password, pages)),
                    bookmarks = bookmarks,
                    protection = decided.getOrNull(),
                    onPage = partProgress,
                )
                pagesBefore += part.size
                when (val result = editor.assemble(assembly)) {
                    is PdfWriteResult.Written -> written += File(result.path) to part.size
                    is PdfWriteResult.Failed -> return fail(result.reasonKey)
                }
            }
            // Every part is adopted, or none: a Stop in the middle of the adoption cannot leave the first parts in the library.
            return adopting<SplitOutcome>({ outcome -> outcome.documents.map { it.id } }) {
                adoptParts(title, written, parts.oversizedPages)
            }
        } finally {
            written.forEach { (scratch, _) -> scratch.delete() }
        }
    }

    /** The written parts of a split as library documents, all of them or none. */
    private suspend fun adoptParts(title: String, written: List<Pair<File, Int>>, oversizedPages: List<Int>): OsResult<SplitOutcome> {
        val documents = ArrayList<Document>(written.size)
        for ((position, pair) in written.withIndex()) {
            val partName = partTitle(title, position + 1, written.size)
            val document = repository.createToolDocument(partName, pair.first, pair.second).getOrNull()
            if (document == null) {
                // A split that stops part-way leaves none of its parts behind. The ones already made are removed, since nobody has
                // seen them, so a retry makes the whole split again rather than a second copy of its first parts.
                documents.forEach { repository.purge(it.id, deleteExports = true) }
                return fail(REASON_WRITE)
            }
            documents += document
        }
        return OsResult.success(SplitOutcome(documents, oversizedPages))
    }

    private suspend fun writeCopy(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        label: String,
        protection: PdfProtection?,
        compression: PdfCompression?,
        onProgress: PageProgress? = null,
    ): OsResult<Document> {
        val file = repository.pdfFile(documentId) ?: return missingFor(documentId)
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
            onPage = onProgress,
        )
        onProgress?.invoke(0, info.pageCount)
        return try {
            when (val written = editor.assemble(assembly)) {
                is PdfWriteResult.Written -> adoptingOne { repository.createToolDocument(copyTitle, File(written.path), info.pageCount) }
                is PdfWriteResult.Failed -> fail(written.reasonKey)
            }
        } finally {
            target.delete()
        }
    }

    override suspend fun extract(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
    ): OsResult<Document> = extract(documentId, password, info, pages, onProgress = null)

    override suspend fun extract(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Document> = withContext(dispatchers.io) { runExtract(documentId, password, info, pages, onProgress) }

    /** Writes [pages], in their order, as a new document: the selection the person made, as it reads now (FR-PDF-001). */
    private suspend fun runExtract(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Document> {
        val own = ownOnly(pages, documentId)
        if (!PagePlan.isValid(info.pageCount, own)) return fail(REASON_EDIT_INVALID)
        val file = repository.pdfFile(documentId) ?: return missingFor(documentId)
        val title = titleOf(documentId) ?: return missing()
        val loaded = insertedFiles(own, documentId)
        val inserted = loaded.getOrNull() ?: return fail(loaded.errorOrNull()?.messageKey ?: REASON_UNREADABLE)
        val decided = protectionFor(listOf(Carried(password, info)) + inserted.values.map { Carried(it.password, it.info) })
        if (decided.errorOrNull() != null) return fail(reasonOf(decided))
        val extractedTitle = "$title ($LABEL_EXTRACTED)"
        val target = scratchFile("extract")
        val assembly = PdfAssembly(
            destination = target.absolutePath,
            title = extractedTitle,
            sources = AssemblyRuns.runs(own, file.absolutePath, password, inserted),
            bookmarks = BookmarkRemap.remap(info.bookmarks, PagePlan.ownPositions(own)),
            protection = decided.getOrNull(),
            onPage = onProgress,
        )
        onProgress?.invoke(0, own.size)
        return try {
            when (val written = editor.assemble(assembly)) {
                is PdfWriteResult.Written -> adoptingOne { repository.createToolDocument(extractedTitle, File(written.path), own.size) }
                is PdfWriteResult.Failed -> fail(written.reasonKey)
            }
        } finally {
            target.delete()
        }
    }

    /** The pages with the edited document's own id taken off, so a page of this document is never treated as inserted. */
    private fun ownOnly(pages: List<OutputPage>, documentId: DocumentId): List<OutputPage> =
        pages.map { if (it.document == documentId) it.copy(document = null) else it }

    /**
     * The other library PDFs the pages come from, opened without a password: an inserted document that is locked cannot be written
     * from, and the failure says so.
     */
    private suspend fun insertedFiles(pages: List<OutputPage>, own: DocumentId): OsResult<Map<DocumentId, InsertedFile>> {
        val ids = pages.mapNotNull { it.document }.filter { it != own }.distinct()
        val files = HashMap<DocumentId, InsertedFile>()
        for (id in ids) {
            val file = repository.pdfFile(id) ?: return fail(missingReason(id))
            when (val opened = editor.inspect(file.absolutePath, password = null)) {
                is PdfOpenResult.Opened -> files[id] = InsertedFile(file.absolutePath, null, opened.info)
                else -> return fail(openFailure(opened))
            }
        }
        return OsResult.success(files)
    }

    private suspend fun titleOf(documentId: DocumentId): String? = repository.document(documentId)?.title

    /**
     * Why a document has no PDF file to work on. A scan has none until its PDF copy is made, so a tool that reaches a scan directly
     * is told so, and the screen can send the person to the copy step rather than say the file is missing (critique P0, A14-011).
     */
    private suspend fun missingReason(documentId: DocumentId): String =
        if (repository.document(documentId)?.kind == DocumentKind.SCAN) REASON_NEEDS_COPY else REASON_MISSING

    private suspend fun <T> missingFor(documentId: DocumentId): OsResult<T> =
        if (repository.document(documentId)?.kind == DocumentKind.SCAN) fail(REASON_NEEDS_COPY) else missing()

    /** The whole document as a source, or null when the document has no file. */
    private suspend fun sourceOf(documentId: DocumentId, password: String?, info: PdfInfo): PdfSource? =
        repository.pdfFile(documentId)?.let { PdfSource(it.absolutePath, password, allPageList(info)) }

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

    /** Why a read of a file failed: the reason the failure carries, or the missing-file reason when it carries none. */
    private fun reasonOf(result: OsResult<*>): String = result.errorOrNull()?.messageKey ?: REASON_MISSING

    /** One source of an output, as the protection of the output is decided: the password it was opened with, and what its file allows. */
    private class Carried(val password: String?, val info: PdfInfo)

    /**
     * The protection an output of [sources] takes (A4a-013). Security follows the document, as in Acrobat: an encrypted source's output is
     * encrypted with the password it was opened with (none for an owner-only file), a fresh random owner password, and the permissions every
     * such source allows. A source whose owner has denied assembling its pages is refused, since a split, extract or merge is an assembly.
     * A source with no password and every permission keeps nothing, so its output is written unprotected, as before. Sources with different
     * passwords cannot share one protection, so such a merge is refused, and the person removes a password first.
     */
    private fun protectionFor(sources: List<Carried>): OsResult<PdfProtection?> {
        if (sources.any { !it.info.permissions.assemble }) return fail(REASON_SOURCE_DENIES_ASSEMBLY)
        val kept = sources.filter { it.info.encrypted && (it.password != null || it.info.permissions != PdfPermissions.ALL) }
        if (kept.isEmpty()) return OsResult.success(null)
        val passwords = kept.map { it.password.orEmpty() }.distinct()
        if (passwords.size > 1) return fail(REASON_MERGE_PROTECTED)
        val userPassword = passwords.single()
        val permissions = kept.map { it.info.permissions }.reduce { a, b -> allowedByBoth(a, b) }
        return OsResult.success(
            PdfProtection(
                userPassword = userPassword,
                ownerPassword = PdfPasswords.ownerFor(userPassword, "", restricted = true),
                permissions = permissions,
            ),
        )
    }

    /** The permissions that both [a] and [b] allow: a restriction of either source holds in the output made from both. */
    private fun allowedByBoth(a: PdfPermissions, b: PdfPermissions): PdfPermissions = PdfPermissions(
        print = a.print && b.print,
        modify = a.modify && b.modify,
        copy = a.copy && b.copy,
        annotate = a.annotate && b.annotate,
        fillForms = a.fillForms && b.fillForms,
        accessibility = a.accessibility && b.accessibility,
        assemble = a.assemble && b.assemble,
        printHighQuality = a.printHighQuality && b.printHighQuality,
    )

    companion object {
        const val REASON_MISSING = "pdf_missing"

        /** A scan asked to be edited as a PDF before its PDF copy exists: the copy step (PdfCopyViewModel) makes it first. */
        const val REASON_NEEDS_COPY = "pdf_needs_copy"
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
        const val REASON_CONTENT_EDIT = "content-edit"
        const val REASON_COMPRESS_IN_PLACE = "compress-in-place"
        const val REASON_RESTORE = "pdf_restore_failed"

        /** A source whose owner has denied assembling its pages (A4a-013): it cannot be split, extracted or merged. */
        const val REASON_SOURCE_DENIES_ASSEMBLY = "pdf_source_denies_assembly"

        /** A merge of files with different passwords: one protection cannot keep each of them (A4a-013). */
        const val REASON_MERGE_PROTECTED = "pdf_merge_protected"

        /** A size prediction the writer could not make, for example on a full disk: the key the compress screen explains. */
        const val REASON_PREDICTION = "pdf_compress_prediction_failed"
        const val LABEL_COMPRESSED = "compressed"
        const val LABEL_PROTECTED = "protected"
        const val LABEL_UNLOCKED = "unlocked"
        const val LABEL_EXTRACTED = "extracted"

        /** A part's title, numbered, e.g. "Contract (part 2 of 5)". */
        fun partTitle(title: String, part: Int, parts: Int): String = "$title (part $part of $parts)"

        private fun <T> fail(reasonKey: String): OsResult<T> = OsResult.failure(OsError.Failed(reasonKey))

        private fun <T> missing(): OsResult<T> = OsResult.failure(OsError.NotFound)
    }
}
