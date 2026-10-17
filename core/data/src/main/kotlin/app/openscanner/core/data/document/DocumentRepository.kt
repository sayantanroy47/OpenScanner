// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.OcrResultDao
import app.openscanner.core.database.PageDao
import app.openscanner.core.database.PageEntity
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.VersionDao
import app.openscanner.core.database.VersionEntity
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.LibraryFilter
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeCodec
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The single source of truth for documents and pages (ARD 5.1 core:data).
 *
 * It owns the mapping between the domain model and the storage rows, and it is the only place that
 * writes to the document, page and version tables besides the pipeline. The UI observes these flows
 * directly: Room is the single source of truth, so there is no event bus (ARD 9).
 */
class DocumentRepository(
    private val documents: DocumentDao,
    private val pages: PageDao,
    private val versions: VersionDao,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
    /**
     * The time every write stamps, in epoch milliseconds. The wall clock in the app; a test passes a fixed one,
     * because a screenshot of "saved 8:29 PM" is a baseline that fails an hour later.
     */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /**
     * The search index, kept in step with the documents (M1 1.8-08): a rename gives the indexed pages the new title, and
     * a delete takes them out. Null where no index exists, as in a test that is not about search.
     */
    private val search: SearchDao? = null,
    /** The recognised-text records, so a page that moves to another document takes its record with it (M1 1.16-04). */
    private val ocrResults: OcrResultDao? = null,
) {
    // ---------------------------------------------------------------- reads

    fun observeRecent(limit: Int = 100): Flow<List<Document>> =
        documents.observeRecent(limit).map { list -> list.map(DocumentEntity::toDomain) }

    fun observeLive(): Flow<List<Document>> =
        documents.observeLive().map { list -> list.map(DocumentEntity::toDomain) }

    /**
     * The trash as a person sees it. A document whose pages all went into another one by a merge is trashed only so the merge can be
     * undone; with nothing in it there is nothing to restore, so it is not listed (and [DocumentActions.purgeExpired] removes it).
     */
    fun observeTrash(): Flow<List<Document>> =
        documents.observeTrash().map { list -> list.map(DocumentEntity::toDomain).filter { it.pageCount > 0 } }

    /** Unfinished capture sessions, offered for recovery (FR-CAP-011). */
    fun observeDrafts(): Flow<List<Document>> =
        documents.observeDrafts().map { list -> list.map(DocumentEntity::toDomain) }

    fun observeDocument(id: DocumentId): Flow<Document?> =
        documents.observeById(id.value).map { it?.toDomain() }

    fun observePages(id: DocumentId): Flow<List<Page>> =
        pages.observeForDocument(id.value).map { list -> list.map(PageEntity::toDomain) }

    fun observePage(pageId: PageId): Flow<Page?> =
        pages.observeById(pageId.value).map { it?.toDomain() }

    fun observeLiveCount(): Flow<Int> = documents.observeLiveCount()

    fun observeLibraryBytes(): Flow<Long> = documents.observeTotalBytes()

    suspend fun document(id: DocumentId): Document? = withContext(dispatchers.io) {
        documents.byId(id.value)?.toDomain()
    }

    /** How much the library holds, for the diagnostics screen (M1 1.25-02). */
    suspend fun libraryCounts(): LibraryCounts = withContext(dispatchers.io) {
        LibraryCounts(
            documents = documents.countLive(),
            drafts = documents.countDrafts(),
            trashed = documents.countTrashed(),
            pages = pages.countAll(),
            pagesIndexed = search?.indexedPageCount() ?: 0,
        )
    }

    /** True while [id] is a draft: a scan still being taken, which is not a finished document yet (M1 1.23). */
    suspend fun isDraft(id: DocumentId): Boolean = withContext(dispatchers.io) {
        documents.byId(id.value)?.isDraft == true
    }

    suspend fun pages(id: DocumentId): List<Page> = withContext(dispatchers.io) {
        pages.forDocument(id.value).map(PageEntity::toDomain)
    }

    suspend fun page(pageId: PageId): Page? = withContext(dispatchers.io) {
        pages.byId(pageId.value)?.toDomain()
    }

    /**
     * The ids of pages whose text should be read or read again (M1 1.21-03), after [after] in id order: no text yet, text from
     * another engine version, or from a language that is not one of [languages] (when [languages] is not empty). Pages of a
     * trashed document or a draft are left out, and so is any page a person corrected.
     */
    suspend fun pagesNeedingText(
        after: String,
        engineVersion: String,
        languages: List<String>,
        limit: Int,
    ): List<PageId> = withContext(dispatchers.io) {
        pages.needingText(after, engineVersion, languages.isNotEmpty(), languages, limit).map(::PageId)
    }

    /** How many pages [pagesNeedingText] would list in all. */
    suspend fun countPagesNeedingText(engineVersion: String, languages: List<String>): Int =
        withContext(dispatchers.io) { pages.countNeedingText(engineVersion, languages.isNotEmpty(), languages) }

    suspend fun latestDraft(): Document? = withContext(dispatchers.io) {
        documents.latestDraft()?.toDomain()
    }

    /**
     * Every document id the database knows about, **trashed and drafted alike**. The startup
     * reconciliation compares this with the folders on disk to find orphan files (ARD 7.5), so anything
     * with a row must be in here: a folder that is missing from this set is deleted, and a trashed
     * document's folder being deleted is data loss rather than cleanup.
     *
     * The query behind it excluded trashed documents until 1.1-15, which meant this method returned
     * something narrower than this paragraph promised. The two now agree, and `DocumentDao` has no
     * filtered variant for a caller to reach for by mistake.
     */
    suspend fun allDocumentIds(): List<DocumentId> = withContext(dispatchers.io) {
        documents.allIdsIncludingTrashed().map { id -> DocumentId(id) }
    }

    /** Trash entries whose retention has expired; the purge worker uses this (FR-LIB-006). */
    suspend fun expiredTrash(cutoffEpochMillis: Long): List<Document> = withContext(dispatchers.io) {
        documents.trashedBefore(cutoffEpochMillis).map(DocumentEntity::toDomain)
    }

    // ---------------------------------------------------------------- writes

    /**
     * Creates an empty document. The row is written first: a document with no pages is a valid,
     * recoverable state, whereas files without a row are orphans that only the reconciliation task
     * would ever find.
     */
    suspend fun create(
        title: String,
        kind: DocumentKind = DocumentKind.SCAN,
        sourceMode: SourceMode = SourceMode.DOCUMENT,
        docType: DocumentType = DocumentType.UNKNOWN,
        isDraft: Boolean = false,
        id: DocumentId = Ids.document(),
        /** True when [title] was chosen by the person or taken from a file name: automatic naming then leaves it alone. */
        lockTitle: Boolean = false,
    ): Document = withContext(dispatchers.io) {
        val now = now()
        val entity = DocumentEntity(
            id = id.value,
            kind = kind.name,
            title = title,
            docType = docType.id,
            typeConfidence = null,
            pageCount = 0,
            sizeBytes = 0,
            pinned = false,
            color = null,
            sourceMode = sourceMode.id,
            processingState = ProcessingState.IDLE.name,
            createdAt = now,
            updatedAt = now,
            trashedAt = null,
            isDraft = isDraft,
            titleLocked = lockTitle,
        )
        documents.insert(entity)
        fileStore.documentDir(id).mkdirs()
        entity.toDomain()
    }

    /**
     * Makes a PDF document from a PDF the person chose (M3 3.1, FR-CAP-012). The file is kept exactly as it was given and no
     * page is made from it: the viewer reads the file. [pageCount] and [cover] (the first page's picture, for the library card)
     * are written once, here.
     *
     * A document exists only once its file is in place, so a copy that fails takes the row and any partial file back out and
     * returns null.
     */
    suspend fun createPdfDocument(
        title: String,
        source: File,
        pageCount: Int,
        cover: ByteArray?,
        id: DocumentId = Ids.document(),
    ): Document? = withContext(dispatchers.io) {
        create(title = title, kind = DocumentKind.PDF, sourceMode = SourceMode.IMPORT, id = id)
        val original = fileStore.pdfOriginal(id)
        val copied = runCatching { source.inputStream().use { input -> fileStore.writeAtomically(original, input) } }
            .getOrNull()
        if (copied?.isSuccess != true) {
            fileStore.deleteDocument(id)
            documents.delete(id.value)
            return@withContext null
        }
        val coverFile = fileStore.pdfCover(id)
        val coverPath = cover
            ?.takeIf { fileStore.writeAtomically(coverFile, it).isSuccess }
            ?.let { coverFile.absolutePath }
        val size = original.length() + (if (coverPath != null) coverFile.length() else 0L)
        documents.setPdfDetails(id.value, pageCount, size, coverPath, now())
        document(id)
    }

    /** The PDF file of a PDF document, or null when the document is not one or its file is missing. */
    suspend fun pdfFile(id: DocumentId): File? = withContext(dispatchers.io) {
        fileStore.pdfOriginal(id).takeIf { it.isFile }
    }

    /**
     * Brings a PDF document's cover and size up to date after its pages were written over (M3 3.4, FR-SIG-004). [cover] is the JPEG of
     * its first page, or null to keep the cover it has. The page count does not change. Does nothing for a document that is not a PDF.
     */
    suspend fun refreshPdfCover(id: DocumentId, cover: ByteArray?) {
        withContext(dispatchers.io) {
            val current = document(id) ?: return@withContext
            if (current.kind != DocumentKind.PDF) return@withContext
            val coverFile = fileStore.pdfCover(id)
            if (cover != null) fileStore.writeAtomically(coverFile, cover)
            val coverPath = coverFile.absolutePath.takeIf { coverFile.isFile }
            val size = fileStore.pdfOriginal(id).length() + (if (coverPath != null) coverFile.length() else 0L)
            documents.setPdfDetails(id.value, current.pageCount, size, coverPath, now())
        }
    }

    suspend fun rename(id: DocumentId, title: String): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            documents.rename(id.value, title.trim(), now())
            search?.retitle(id.value, title.trim())
        }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_rename", it)) })
    }

    /**
     * Gives a document the name automatic naming chose (FR-AI-003). It writes only while the title is unlocked, and returns
     * false when it did not: the document was renamed by the person, or it is gone.
     */
    suspend fun nameAutomatically(id: DocumentId, title: String): Boolean = withContext(dispatchers.io) {
        runCatching {
            val changed = documents.renameAutomatically(id.value, title.trim(), now()) > 0
            if (changed) search?.retitle(id.value, title.trim())
            changed
        }.getOrDefault(false)
    }

    /** The titles of the live documents other than [id], for the `{counter}` token to step past (FR-AI-003). */
    suspend fun liveTitlesExcept(id: DocumentId): List<String> = withContext(dispatchers.io) {
        documents.liveTitlesExcept(id.value)
    }

    suspend fun setPinned(id: DocumentId, pinned: Boolean): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val current = documents.byId(id.value) ?: return@runCatching
            documents.update(current.copy(pinned = pinned, updatedAt = now()))
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_pin", it)) })
    }

    suspend fun setColor(id: DocumentId, color: DocumentColor?): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val current = documents.byId(id.value) ?: return@runCatching
            documents.update(
                current.copy(color = color?.name, updatedAt = now()),
            )
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_color", it)) })
    }

    /** Records the number and the code read off the paper (M1 1.16-03); either may be null. */
    suspend fun setLabels(id: DocumentId, asn: Long?, barcode: String?, barcodeFormat: String? = null): OsResult<Unit> =
        withContext(dispatchers.io) {
            runCatching {
                val current = documents.byId(id.value) ?: return@runCatching
                // A format is only kept with the code it was read from: without a code there is no symbology to keep (FR-LIB-016).
                val format = if (barcode == null) null else barcodeFormat
                documents.update(current.copy(asn = asn, barcode = barcode, barcodeFormat = format, updatedAt = now()))
            }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_labels", it)) })
        }

    /**
     * Moves pages to the end of another document, with their files (M1 1.16-04, and the document screen's page moves).
     *
     * A page's files live in a folder named for the page inside its document's folder, so the move is a rename of that
     * folder and a rewrite of the paths the rows hold. The recognised text goes with the page: its record's path is
     * rewritten and its search row is given to the new document, so nothing has to be read again. Returns the pages as
     * they are now, in the order given; a page already in [to] is left where it is.
     */
    suspend fun movePages(pageIds: List<PageId>, to: DocumentId): OsResult<List<Page>> = withContext(dispatchers.io) {
        runCatching {
            val touched = linkedSetOf<DocumentId>()
            val moved = ArrayList<Page>()
            val title = documents.byId(to.value)?.title.orEmpty()
            for (pageId in pageIds) {
                val entity = pages.byId(pageId.value) ?: continue
                val from = DocumentId(entity.documentId)
                if (from == to) continue
                val oldDir = fileStore.pageDir(from, pageId)
                val newDir = fileStore.pageDir(to, pageId)
                newDir.parentFile?.mkdirs()
                if (oldDir.exists() && !oldDir.renameTo(newDir)) {
                    oldDir.copyRecursively(newDir, overwrite = true)
                    oldDir.deleteRecursively()
                }
                val oldRoot = oldDir.absolutePath

                fun rebase(path: String?): String? = path?.let {
                    if (it.startsWith(oldRoot)) newDir.absolutePath + it.removePrefix(oldRoot) else it
                }
                val row = entity.copy(
                    documentId = to.value,
                    pageIndex = pages.count(to.value),
                    originalPath = rebase(entity.originalPath) ?: entity.originalPath,
                    renderPath = rebase(entity.renderPath),
                    thumbPath = rebase(entity.thumbPath),
                )
                pages.upsert(row)
                ocrResults?.forPage(pageId.value)?.let { record ->
                    ocrResults.upsert(record.copy(resultPath = rebase(record.resultPath) ?: record.resultPath))
                }
                search?.let { index ->
                    val text = index.indexedTextOf(pageId.value)
                    index.unindexPage(pageId.value)
                    if (text != null) index.addPage(pageId.value, to.value, text, title, now())
                }
                touched += from
                moved += row.toDomain()
            }
            touched.forEach { source ->
                resequence(source)
                refreshCounters(source)
            }
            if (moved.isNotEmpty()) refreshCounters(to)
            moved.toList()
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_move_pages", it)) })
    }

    /**
     * Moves a document to the trash. The files stay on disk until the purge, so restore is instant
     * and undo is a single row update (FR-LIB-006, FR-UX-005).
     */
    suspend fun trash(id: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val now = now()
            documents.setTrashed(id.value, now, now)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_trash", it)) })
    }

    suspend fun restore(id: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching { documents.setTrashed(id.value, null, now()) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_restore", it)) })
    }

    /**
     * Removes a document for good: rows first (so no query can see a document whose files are gone),
     * then the files. A crash between the two leaves orphan files, which the reconciliation sweeps
     * (ARD 7.5).
     */
    suspend fun purge(id: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            documents.delete(id.value)
            search?.unindexDocument(id.value)
            fileStore.deleteDocument(id)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_purge", it)) })
    }

    suspend fun setProcessingState(id: DocumentId, state: ProcessingState): OsResult<Unit> =
        withContext(dispatchers.io) {
            runCatching {
                documents.setProcessingState(id.value, state.name, now())
            }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_state", it)) })
        }

    /** Records the document type a capture mode or the classifier decided (FR-CAP-013..019). */
    suspend fun setDocumentType(
        id: DocumentId,
        docType: DocumentType,
        confidence: Float?,
    ): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val current = documents.byId(id.value) ?: return@runCatching
            documents.update(
                current.copy(
                    docType = docType.id,
                    typeConfidence = confidence,
                    updatedAt = now(),
                ),
            )
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_doc_type", it)) })
    }

    /** Records the capture mode a document was made in; a draft changes it while its first page is still to come. */
    suspend fun setSourceMode(id: DocumentId, mode: SourceMode): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val current = documents.byId(id.value) ?: return@runCatching
            documents.update(current.copy(sourceMode = mode.id, updatedAt = now()))
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_source_mode", it)) })
    }

    suspend fun setDraft(id: DocumentId, isDraft: Boolean): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            documents.setDraft(id.value, isDraft, now())
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_draft", it)) })
    }

    // ---------------------------------------------------------------- organised library (M2 2.1)

    /** The pinned documents the filter lets through, in the order asked for (FR-LIB-002, FR-LIB-003). */
    fun observeLibraryPinned(sort: LibrarySort, filter: LibraryFilter): Flow<List<Document>> =
        documents.observeLibraryPinned(
            scopeAll = filter.isFiltering,
            folderId = filter.folder?.value,
            tagId = filter.tag?.value,
            color = filter.color?.name,
            docType = filter.type?.id,
            ocrStatus = filter.ocr?.name,
            sortKey = sort.key.name,
            descending = sort.descending,
        ).map { list -> list.map(DocumentEntity::toDomain) }

    /**
     * One window of the grid: [limit] unpinned documents from [offset]. The library asks for windows as the person scrolls, so
     * it never holds the whole list (FR-LIB-003, the 1,000-document budget).
     */
    fun observeLibraryWindow(sort: LibrarySort, filter: LibraryFilter, limit: Int, offset: Int): Flow<List<Document>> =
        documents.observeLibraryWindow(
            scopeAll = filter.isFiltering,
            folderId = filter.folder?.value,
            tagId = filter.tag?.value,
            color = filter.color?.name,
            docType = filter.type?.id,
            ocrStatus = filter.ocr?.name,
            sortKey = sort.key.name,
            descending = sort.descending,
            limit = limit,
            offset = offset,
        ).map { list -> list.map(DocumentEntity::toDomain) }

    /** How many unpinned documents the grid holds for [filter], for the header and the end of the windows. */
    fun observeLibraryCount(filter: LibraryFilter): Flow<Int> = documents.observeLibraryCount(
        scopeAll = filter.isFiltering,
        folderId = filter.folder?.value,
        tagId = filter.tag?.value,
        color = filter.color?.name,
        docType = filter.type?.id,
        ocrStatus = filter.ocr?.name,
    )

    /** The organising state of [ids] as it is now, read before a bulk action so that action can be taken back. */
    suspend fun labelsOf(ids: List<DocumentId>): List<DocumentLabels> = withContext(dispatchers.io) {
        documents.labelsOf(ids.map { it.value }).map { row ->
            DocumentLabels(
                id = DocumentId(row.id),
                folder = row.folderId?.let(::FolderId),
                color = row.color?.let { name -> runCatching { DocumentColor.valueOf(name) }.getOrNull() },
                pinned = row.pinned,
            )
        }
    }

    /** Puts [ids] in [folder], or at the top level for null. Organising leaves `updatedAt` alone: that stamp is the content's. */
    suspend fun moveToFolder(ids: List<DocumentId>, folder: FolderId?): OsResult<Unit> = withContext(dispatchers.io) {
        if (ids.isEmpty()) return@withContext OsResult.success(Unit)
        runCatching { documents.setFolder(ids.map { it.value }, folder?.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_move_folder", it)) })
    }

    suspend fun setPinnedAll(ids: List<DocumentId>, pinned: Boolean): OsResult<Unit> = withContext(dispatchers.io) {
        if (ids.isEmpty()) return@withContext OsResult.success(Unit)
        runCatching { documents.setPinnedAll(ids.map { it.value }, pinned) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_pin", it)) })
    }

    suspend fun setColorAll(ids: List<DocumentId>, color: DocumentColor?): OsResult<Unit> = withContext(dispatchers.io) {
        if (ids.isEmpty()) return@withContext OsResult.success(Unit)
        runCatching { documents.setColorAll(ids.map { it.value }, color?.name) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_color", it)) })
    }

    /**
     * Writes back what [labels] recorded: each document's folder, colour and pin as they were. Documents are grouped by value so an
     * undo of a large bulk action is a handful of statements, not one per document.
     */
    suspend fun restoreLabels(labels: List<DocumentLabels>): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            labels.groupBy { it.folder }.forEach { (folder, rows) ->
                documents.setFolder(rows.map { it.id.value }, folder?.value)
            }
            labels.groupBy { it.color }.forEach { (color, rows) ->
                documents.setColorAll(rows.map { it.id.value }, color?.name)
            }
            labels.groupBy { it.pinned }.forEach { (pinned, rows) ->
                documents.setPinnedAll(rows.map { it.id.value }, pinned)
            }
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_restore_labels", it)) })
    }

    /**
     * The documents a search is narrowed to: in one of [folders] when it is not null, and carrying [tag] when that is not null.
     * Callers ask only when at least one of the two is set; a search with neither has no narrowing to do.
     */
    suspend fun documentIdsIn(folders: List<FolderId>?, tag: TagId?): List<DocumentId> = withContext(dispatchers.io) {
        if (folders != null && folders.isEmpty()) return@withContext emptyList()
        documents.idsMatching(
            filterFolder = folders != null,
            folderIds = folders.orEmpty().map { it.value },
            tagId = tag?.value,
        ).map(::DocumentId)
    }

    /** Every document in [folders], trashed ones included: a folder being removed must leave none of them pointing at it. */
    suspend fun idsInFolders(folders: List<FolderId>): List<DocumentId> = withContext(dispatchers.io) {
        if (folders.isEmpty()) emptyList() else documents.idsInFolders(folders.map { it.value }).map(::DocumentId)
    }

    /** The live documents in [folders]: what "delete the folder and trash what is in it" trashes. */
    suspend fun liveIdsInFolders(folders: List<FolderId>): List<DocumentId> = withContext(dispatchers.io) {
        if (folders.isEmpty()) emptyList() else documents.liveIdsInFolders(folders.map { it.value }).map(::DocumentId)
    }

    // ---------------------------------------------------------------- pages

    /**
     * Persists an already-written original as a page. The caller writes the file BEFORE calling
     * this, so the row can never point at a file that does not exist (ARD 7.5).
     */
    suspend fun addPage(
        documentId: DocumentId,
        originalPath: String,
        originalHash: String,
        engineVersion: String,
        recipe: Recipe = Recipe(),
        width: Int = 0,
        height: Int = 0,
        pageId: PageId = Ids.page(),
    ): Page = withContext(dispatchers.io) {
        val index = pages.count(documentId.value)
        val entity = PageEntity(
            id = pageId.value,
            documentId = documentId.value,
            pageIndex = index,
            originalPath = originalPath,
            recipeJson = RecipeCodec.encode(recipe),
            recipeVersion = recipe.recipeVersion,
            engineVersion = engineVersion,
            renderPath = null,
            thumbPath = null,
            width = width,
            height = height,
            originalHash = originalHash,
        )
        pages.upsert(entity)
        refreshCounters(documentId)
        entity.toDomain()
    }

    /** Writes [jpeg] as a new page's original and adds the page at the end of [documentId] (M1 1.18-02: a stitched page). */
    suspend fun addPageFromBytes(documentId: DocumentId, jpeg: ByteArray, width: Int, height: Int): OsResult<Page> =
        withContext(dispatchers.io) {
            runCatching {
                val pageId = Ids.page()
                val target = fileStore.originalFile(documentId, pageId)
                val hash = fileStore.writeAtomically(target, jpeg).getOrThrow()
                addPage(
                    documentId, target.absolutePath, hash, EngineVersions.CAPTURE_ONLY,
                    width = width, height = height, pageId = pageId,
                )
            }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_add_page", it)) })
        }

    suspend fun deletePage(pageId: PageId): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val entity = pages.byId(pageId.value) ?: return@runCatching
            pages.delete(pageId.value)
            search?.unindexPage(pageId.value)
            fileStore.deletePage(DocumentId(entity.documentId), pageId)
            resequence(DocumentId(entity.documentId))
            refreshCounters(DocumentId(entity.documentId))
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_delete_page", it)) })
    }

    /**
     * Deletes several pages in one go. Returns the removed pages so the caller can offer a single
     * undo that restores all of them (FR-UX-005).
     */
    suspend fun deletePages(pageIds: List<PageId>): OsResult<List<Page>> = withContext(dispatchers.io) {
        runCatching {
            val removed = pageIds.mapNotNull { id ->
                pages.byId(id.value)?.let { entity ->
                    pages.delete(id.value)
                    entity
                }
            }
            removed.map { DocumentId(it.documentId) }.distinct().forEach { documentId ->
                resequence(documentId)
                refreshCounters(documentId)
            }
            removed.map(PageEntity::toDomain)
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_delete_pages", it)) })
    }

    /**
     * Re-inserts a page at its old index, which is what the undo of a page deletion needs. The file
     * is still on disk (the trash model keeps it until a purge), so only the row comes back.
     */
    suspend fun reinsertPage(page: Page): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val documentId = page.documentId
            val target = page.index.coerceAtLeast(0)
            pages.forDocument(documentId.value)
                .filter { it.pageIndex >= target }
                .sortedByDescending { it.pageIndex }
                .forEach { existing -> pages.setIndex(existing.id, existing.pageIndex + 1) }
            pages.upsert(
                PageEntity(
                    id = page.id.value,
                    documentId = documentId.value,
                    pageIndex = target,
                    originalPath = page.originalPath,
                    recipeJson = RecipeCodec.encode(page.recipe),
                    recipeVersion = page.recipe.recipeVersion,
                    engineVersion = page.engineVersion,
                    renderPath = page.renderPath,
                    thumbPath = page.thumbPath,
                    width = page.width,
                    height = page.height,
                    originalHash = fileStore.hashOf(File(page.originalPath)),
                ),
            )
            refreshCounters(documentId)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_restore_page", it)) })
    }

    /** Duplicates a page, including its original file, so the copy is independently editable. */
    suspend fun duplicatePage(pageId: PageId): OsResult<Page> = withContext(dispatchers.io) {
        runCatching {
            val source = pages.byId(pageId.value) ?: throw java.io.FileNotFoundException(pageId.value)
            val documentId = DocumentId(source.documentId)
            val newId = Ids.page()
            val sourceFile = File(source.originalPath)
            val extension = sourceFile.extension.ifEmpty { "jpg" }
            val target = fileStore.originalFile(documentId, newId, extension)
            target.parentFile?.mkdirs()
            sourceFile.copyTo(target, overwrite = true)

            val insertAt = source.pageIndex + 1
            // Make room, then insert: the unique (documentId, pageIndex) index would reject an
            // insert that reuses the source index.
            pages.forDocument(documentId.value)
                .filter { it.pageIndex >= insertAt }
                .sortedByDescending { it.pageIndex }
                .forEach { existing -> pages.setIndex(existing.id, existing.pageIndex + 1) }

            val copy = source.copy(
                id = newId.value,
                pageIndex = insertAt,
                originalPath = target.absolutePath,
                renderPath = null,
                thumbPath = null,
            )
            pages.upsert(copy)
            refreshCounters(documentId)
            copy.toDomain()
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_duplicate_page", it)) })
    }

    suspend fun reorderPages(documentId: DocumentId, orderedIds: List<PageId>): OsResult<Unit> =
        withContext(dispatchers.io) {
            runCatching { pages.reorder(documentId.value, orderedIds.map { it.value }) }
                .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_reorder", it)) })
        }

    suspend fun updateRecipe(pageId: PageId, recipe: Recipe): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            pages.setRecipe(pageId.value, RecipeCodec.encode(recipe), recipe.recipeVersion)
            pages.byId(pageId.value)?.let { refreshCounters(DocumentId(it.documentId)) }
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_recipe", it)) })
    }

    suspend fun setRender(pageId: PageId, path: String, width: Int, height: Int, engineVersion: String) {
        withContext(dispatchers.io) { pages.setRender(pageId.value, path, width, height, engineVersion) }
    }

    /** Records what the capture-time quality check found; resets any earlier dismissal (FR-CAP-008). */
    suspend fun setQuality(pageId: PageId, flags: Int) {
        withContext(dispatchers.io) { pages.setQuality(pageId.value, flags) }
    }

    /** The user said a flagged page is fine, so it is not offered for retake again. */
    suspend fun dismissQuality(pageId: PageId) {
        withContext(dispatchers.io) { pages.dismissQuality(pageId.value) }
    }

    /** Writes [jpeg] as the page's thumbnail file and points the page at it (FR-LIB, M1 1.4-15). */
    suspend fun writeThumbnail(pageId: PageId, jpeg: ByteArray): String? = withContext(dispatchers.io) {
        val page = pages.byId(pageId.value) ?: return@withContext null
        val file = fileStore.thumbFile(DocumentId(page.documentId), pageId)
        fileStore.writeAtomically(file, jpeg).getOrNull() ?: return@withContext null
        pages.setThumbnail(pageId.value, file.absolutePath)
        // The library card shows the first page's thumbnail, so the document's cover follows it.
        refreshCounters(DocumentId(page.documentId))
        file.absolutePath
    }

    suspend fun setThumbnail(pageId: PageId, path: String) {
        withContext(dispatchers.io) { pages.setThumbnail(pageId.value, path) }
    }

    // ---------------------------------------------------------------- versions

    /**
     * Takes a version snapshot of a document manifest before a destructive operation (FR-PDF-008).
     * The snapshot is JSON in v1.0; PDF snapshots arrive with the PDF toolkit.
     */
    suspend fun snapshot(documentId: DocumentId, reason: String): OsResult<String> =
        withContext(dispatchers.io) {
            runCatching {
                val versionId = Ids.version()
                val manifest = buildString {
                    append("{\"documentId\":\"").append(documentId.value).append("\",")
                    append("\"reason\":\"").append(reason).append("\",")
                    append("\"pages\":[")
                    pages.forDocument(documentId.value).forEachIndexed { index, page ->
                        if (index > 0) append(',')
                        append("{\"id\":\"").append(page.id).append("\",")
                        append("\"index\":").append(page.pageIndex).append(',')
                        append("\"originalPath\":\"")
                            .append(page.originalPath.replace("\\", "\\\\"))
                            .append("\",")
                        append("\"recipeVersion\":").append(page.recipeVersion).append(',')
                        append("\"engineVersion\":\"").append(page.engineVersion).append("\"}")
                    }
                    append("]}")
                }
                val target = fileStore.versionFile(documentId, versionId)
                fileStore.writeText(target, manifest).getOrThrow()
                versions.insert(
                    VersionEntity(
                        id = versionId.value,
                        documentId = documentId.value,
                        path = target.absolutePath,
                        reason = reason,
                        createdAt = now(),
                    ),
                )
                versionId.value
            }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_snapshot", it)) })
        }

    suspend fun versions(documentId: DocumentId) = withContext(dispatchers.io) {
        versions.forDocument(documentId.value)
    }

    // ---------------------------------------------------------------- PDF documents (phase 3.5)

    /** Where a PDF tool writes its result before [replacePdfFile] adopts it; beside the document's original, so the rename stays on one volume. */
    fun pdfWorkFile(documentId: DocumentId): File = fileStore.pdfWorkFile(documentId)

    /**
     * Makes a PDF document from a tool's result at [source] (phase 3.5). The result is stored as the document's original through
     * [createPdfDocument], which the viewer also uses, so a tool and the viewer read the same file. The scratch copy is removed
     * once the library has its own.
     */
    suspend fun createToolDocument(title: String, source: File, pageCount: Int): OsResult<Document> =
        withContext(dispatchers.io) {
            val created = createPdfDocument(title = title, source = source, pageCount = pageCount, cover = null)
                ?: return@withContext OsResult.failure<Document>(OsError.Failed("error_pdf_create"))
            source.delete()
            OsResult.success(created)
        }

    /**
     * Keeps a copy of the PDF file as it is now, before a change to it (FR-PDF-008). The copy is listed with the document's other
     * versions, so a change can be taken back by hand.
     */
    suspend fun snapshotPdf(documentId: DocumentId, reason: String): OsResult<String> = withContext(dispatchers.io) {
        val source = fileStore.pdfOriginal(documentId)
        if (!source.isFile) return@withContext OsResult.failure<String>(OsError.NotFound)
        val versionId = Ids.version()
        val target = fileStore.pdfVersionFile(documentId, versionId)
        if (!fileStore.adoptPdf(source, target, keepSource = true).isSuccess) {
            return@withContext OsResult.failure<String>(OsError.Failed("error_snapshot"))
        }
        versions.insert(
            VersionEntity(
                id = versionId.value,
                documentId = documentId.value,
                path = target.absolutePath,
                reason = reason,
                createdAt = now(),
            ),
        )
        OsResult.success(versionId.value)
    }

    /** Replaces a PDF document's file with [source], which is moved into place, and records its new page count and size. */
    suspend fun replacePdfFile(documentId: DocumentId, source: File, pageCount: Int): OsResult<Unit> =
        withContext(dispatchers.io) {
            val adopted = fileStore.adoptPdf(source, fileStore.pdfOriginal(documentId), keepSource = false)
            if (!adopted.isSuccess) return@withContext OsResult.failure<Unit>(OsError.Failed("error_pdf_replace"))
            documents.setPdfCounts(documentId.value, pageCount, adopted.getOrThrow(), now())
            OsResult.success(Unit)
        }

    /** Records a PDF document's page count and its file's current size, after its file was changed in place. */
    suspend fun refreshPdfCounts(documentId: DocumentId, pageCount: Int): OsResult<Unit> = withContext(dispatchers.io) {
        val file = fileStore.pdfOriginal(documentId)
        if (!file.isFile) return@withContext OsResult.failure<Unit>(OsError.NotFound)
        documents.setPdfCounts(documentId.value, pageCount, file.length(), now())
        OsResult.success(Unit)
    }

    /**
     * A working copy of a PDF document's file, to be edited (FR-VWR-014), in the work-file place a PDF tool's result also goes. It is
     * replaced into the document with [replacePdfFile] or removed with [discardEditCopy]. Null when the document has no PDF file.
     */
    suspend fun editCopy(documentId: DocumentId): File? = withContext(dispatchers.io) {
        val source = fileStore.pdfOriginal(documentId)
        if (!source.isFile) return@withContext null
        val copy = fileStore.pdfWorkFile(documentId)
        if (fileStore.adoptPdf(source, copy, keepSource = true).isSuccess) copy else null
    }

    /** Removes a working copy that will not be used. The original is untouched. */
    suspend fun discardEditCopy(copy: File) = withContext(dispatchers.io) { copy.delete() }

    // ---------------------------------------------------------------- helpers

    /** Rewrites page indices to a dense 0..n-1 sequence after a deletion. */
    private suspend fun resequence(documentId: DocumentId) {
        val remaining = pages.forDocument(documentId.value)
        val alreadyDense = remaining.withIndex().all { (position, page) -> page.pageIndex == position }
        if (!alreadyDense) pages.reorder(documentId.value, remaining.map { it.id })
    }

    private suspend fun refreshCounters(documentId: DocumentId) {
        val size = fileStore.documentSize(documentId)
        documents.refreshCounters(
            id = documentId.value,
            sizeBytes = size,
            updatedAt = now(),
        )
    }
}

// ---------------------------------------------------------------- mapping

internal fun DocumentEntity.toDomain(): Document = Document(
    id = DocumentId(id),
    kind = runCatching { DocumentKind.valueOf(kind) }.getOrDefault(DocumentKind.SCAN),
    title = title,
    docType = DocumentType.fromId(docType),
    typeConfidence = typeConfidence,
    pageCount = pageCount,
    sizeBytes = sizeBytes,
    pinned = pinned,
    color = color?.let { name -> runCatching { DocumentColor.valueOf(name) }.getOrNull() },
    sourceMode = SourceMode.fromId(sourceMode),
    processingState = runCatching { ProcessingState.valueOf(processingState) }
        .getOrDefault(ProcessingState.IDLE),
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
    trashedAt = trashedAt?.let(Instant::fromEpochMilliseconds),
    coverThumbPath = coverThumb,
    asn = asn,
    barcode = barcode,
    titleLocked = titleLocked,
    folder = folderId?.let(::FolderId),
    sensitive = sensitive,
    barcodeFormat = barcodeFormat,
)

internal fun PageEntity.toDomain(): Page = Page(
    id = PageId(id),
    documentId = DocumentId(documentId),
    index = pageIndex,
    originalPath = originalPath,
    recipe = RecipeCodec.decode(recipeJson),
    engineVersion = engineVersion,
    renderPath = renderPath,
    thumbPath = thumbPath,
    width = width,
    height = height,
    qualityFlags = qualityFlags,
    qualityDismissed = qualityDismissed,
)
