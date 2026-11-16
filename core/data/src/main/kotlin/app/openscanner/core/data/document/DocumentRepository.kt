// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.common.sha256Hex
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.files.isThumbName
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.data.versions.RetentionPolicy
import app.openscanner.core.data.versions.RoomVersionStore
import app.openscanner.core.data.versions.VersionFiles
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.OcrResultDao
import app.openscanner.core.database.OcrResultEntity
import app.openscanner.core.database.PageDao
import app.openscanner.core.database.PageEntity
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.VersionDao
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
import app.openscanner.core.model.NameSortKey
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeCodec
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import app.openscanner.core.model.VersionId
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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
    /**
     * The retention policy every version snapshot applies: the person's "Keep versions" choice in the app. Null keeps the
     * default ten versions, as a test that is not about versions does not need to say more.
     */
    private val retentionPolicy: (suspend () -> RetentionPolicy)? = null,
) {
    // ---------------------------------------------------------------- reads

    fun observeRecent(limit: Int = 100): Flow<List<Document>> =
        documents.observeRecent(limit).map { list -> list.map(DocumentEntity::toDomain) }.flowOn(dispatchers.default)

    /**
     * Every live document. The rows are mapped on the default dispatcher: this flow is collected by screens that
     * recompute on every library change, and mapping the whole list on the main thread would stall them.
     */
    fun observeLive(): Flow<List<Document>> =
        documents.observeLive()
            .map { list -> list.map(DocumentEntity::toDomain) }
            .flowOn(dispatchers.default)

    /**
     * The trash as a person sees it. A document whose pages all went into another one by a merge is trashed only so the merge can be
     * undone; with nothing in it there is nothing to restore, so it is not listed (and [DocumentActions.purgeExpired] removes it).
     */
    fun observeTrash(): Flow<List<Document>> =
        documents.observeTrash()
            .map { list -> list.map(DocumentEntity::toDomain).filter { it.pageCount > 0 } }
            // Mapped off the main thread, as observeLive is: the library collects this for its Trash count.
            .flowOn(dispatchers.default)

    /** Unfinished capture sessions, offered for recovery (FR-CAP-011). A discarded one is in Trash and not listed here. */
    fun observeDrafts(): Flow<List<Document>> =
        documents.observeDrafts().map { list -> list.map(DocumentEntity::toDomain) }

    /** The discarded camera sessions in Trash (drafts that were trashed), so Trash can call them scans (Milestone R D3). */
    fun observeTrashedDraftIds(): Flow<Set<DocumentId>> =
        documents.observeTrashedDraftIds().map { ids -> ids.map(::DocumentId).toSet() }

    fun observeDocument(id: DocumentId): Flow<Document?> =
        documents.observeById(id.value).map { it?.toDomain() }

    /** The live scan taken with the camera that changed most recently (not a PDF, not an import), or null when there is none. */
    fun observeNewestCameraScan(): Flow<Document?> =
        documents.observeNewestCameraScan().map { it?.toDomain() }

    fun observePages(id: DocumentId): Flow<List<Page>> =
        pages.observeForDocument(id.value).map { list -> list.map(PageEntity::toDomain) }.flowOn(dispatchers.default)

    fun observePage(pageId: PageId): Flow<Page?> =
        pages.observeById(pageId.value).map { it?.toDomain() }

    fun observeLiveCount(): Flow<Int> = documents.observeLiveCount()

    /**
     * Emits once per change to the live library that moves its count or its newest change time (R09b-013), without mapping any row.
     * A first-line write does not move it (it leaves `updatedAt` alone); a screen that shows first lines must observe the rows.
     */
    fun observeLibraryChanges(): Flow<Unit> = documents.observeLibraryStamp().distinctUntilChanged().map { }

    /** How many live documents were created in each month, keyed `yyyy-MM` in the device's time zone, counted by the database. */
    fun observeCountByMonth(): Flow<Map<String, Int>> =
        documents.observeCountByMonth().map { rows -> rows.associate { it.month to it.count } }

    /**
     * The live documents a text-free question selects (R14b-C02), filtered and limited by the database rather than by reading the whole
     * library: [scope] (null for every document), [folders] (null for any folder), [tag], [docType] (the stored type id), [pinnedOnly], and
     * the creation time from [fromMillis] (inclusive) to [untilMillis] (exclusive). Ordered pinned first, newest change first.
     *
     * [scope] and [folders] are bound one value per id; a list past [MAX_BOUND_IDS] is filtered in memory after a query without it, so
     * SQLite's bound-value limit is never reached.
     */
    suspend fun liveMatching(
        scope: Collection<String>?,
        folders: Collection<String>?,
        tag: String?,
        docType: String?,
        pinnedOnly: Boolean,
        fromMillis: Long?,
        untilMillis: Long?,
        limit: Int,
    ): List<Document> = withContext(dispatchers.io) {
        if (scope?.isEmpty() == true || folders?.isEmpty() == true || limit <= 0) return@withContext emptyList()
        val bindScope = scope != null && scope.size <= MAX_BOUND_IDS
        val bindFolders = folders != null && folders.size <= MAX_BOUND_IDS
        val inMemory = (scope != null && !bindScope) || (folders != null && !bindFolders)
        val rows = documents.liveMatching(
            scoped = bindScope,
            scopeIds = if (bindScope) scope.orEmpty().toList() else emptyList(),
            filterFolder = bindFolders,
            folderIds = if (bindFolders) folders.orEmpty().toList() else emptyList(),
            tagId = tag,
            docType = docType,
            pinnedOnly = pinnedOnly,
            fromMillis = fromMillis,
            untilMillis = untilMillis,
            limit = if (inMemory) Int.MAX_VALUE else limit,
        )
        val kept = if (!inMemory) {
            rows
        } else {
            val scopeSet = scope?.toSet()
            val folderSet = folders?.toSet()
            rows.filter { (scopeSet == null || it.id in scopeSet) && (folderSet == null || it.folderId in folderSet) }.take(limit)
        }
        kept.map(DocumentEntity::toDomain)
    }

    /** How many live documents [liveMatching] would list with the same filters and no limit, counted by the database. */
    suspend fun countLiveMatching(
        scope: Collection<String>?,
        folders: Collection<String>?,
        tag: String?,
        docType: String?,
        pinnedOnly: Boolean,
        fromMillis: Long?,
        untilMillis: Long?,
    ): Int = withContext(dispatchers.io) {
        if (scope?.isEmpty() == true || folders?.isEmpty() == true) return@withContext 0
        if ((scope != null && scope.size > MAX_BOUND_IDS) || (folders != null && folders.size > MAX_BOUND_IDS)) {
            return@withContext liveMatching(scope, folders, tag, docType, pinnedOnly, fromMillis, untilMillis, Int.MAX_VALUE).size
        }
        documents.countLiveMatching(
            scoped = scope != null,
            scopeIds = scope.orEmpty().toList(),
            filterFolder = folders != null,
            folderIds = folders.orEmpty().toList(),
            tagId = tag,
            docType = docType,
            pinnedOnly = pinnedOnly,
            fromMillis = fromMillis,
            untilMillis = untilMillis,
        )
    }

    /** How many documents [observeTrash] lists, counted by the database rather than by reading every trashed row (A9b-X04). */
    fun observeTrashCount(): Flow<Int> = documents.observeTrashedCount()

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

    /**
     * How many of [id]'s pages have no recorded reading at all (no text record, blank pages included as read). The document screen
     * says "Searchable" only when this is zero (A8-013). Zero when no recognised-text store is wired, as in a test that is not about it.
     */
    suspend fun pagesWithoutReading(id: DocumentId): Int = withContext(dispatchers.io) {
        val results = ocrResults ?: return@withContext 0
        pages.forDocument(id.value).count { results.forPage(it.id) == null }
    }

    /**
     * When each of [id]'s pages was taken, in epoch milliseconds, by page id. A page made before the time was kept is not in the map,
     * and the evidence seal then uses its file's time and says so (A8-010).
     */
    suspend fun capturedAtOf(id: DocumentId): Map<String, Long> = withContext(dispatchers.io) {
        pages.forDocument(id.value).mapNotNull { entity -> entity.capturedAt?.let { entity.id to it } }.toMap()
    }

    /**
     * Repairs a page whose row names files that are not there (A14-005). A page move writes the row first and renames the folder last,
     * so a death between the two leaves a row whose original is missing while the folder sits under the document the page came from.
     * For each such row this finds the page's folder by its id under another document, moves it into the row's document, and rebases the
     * row's paths to it, one row write at a time, with the folder put back if the row cannot be written. A row whose files are in place is
     * not touched. Returns how many pages were repaired; each one is logged.
     */
    suspend fun repairPageFolders(): Int = withContext(dispatchers.io) {
        var repaired = 0
        // Every page in one read (R14a-024), not one query per document: this runs at each launch.
        for ((documentValue, documentPages) in pages.all().groupBy { it.documentId }) {
            val documentId = DocumentId(documentValue)
            for (entity in documentPages) {
                if (File(entity.originalPath).isFile) continue
                val target = fileStore.pageDir(documentId, PageId(entity.id))
                val originalName = File(entity.originalPath).name
                val found = fileStore.documentDirectories()
                    .map { File(File(it, "pages"), entity.id) }
                    .firstOrNull { it.absolutePath != target.absolutePath && File(it, originalName).isFile }
                    ?: continue
                val fixed = try {
                    repairPageFolder(entity, found, target)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    OsLog.w(TAG, "page folder repair failed (${failure::class.simpleName})")
                    false
                }
                if (fixed) repaired++
            }
        }
        repaired
    }

    private suspend fun repairPageFolder(entity: PageEntity, found: File, target: File): Boolean {
        fun rebase(path: String): String =
            if (path.startsWith(found.absolutePath)) target.absolutePath + path.removePrefix(found.absolutePath) else path
        val record = ocrResults?.forPage(entity.id)
        val row = entity.copy(
            originalPath = rebase(entity.originalPath),
            renderPath = entity.renderPath?.let(::rebase),
            thumbPath = entity.thumbPath?.let(::rebase),
        )
        pages.upsert(row)
        if (!moveFolder(found, target)) {
            withContext(NonCancellable) { pages.upsert(entity) }
            return false
        }
        record?.let { ocrResults?.upsert(it.copy(resultPath = rebase(it.resultPath))) }
        OsLog.w(TAG, "a page's folder was moved back to its document (A14-005)")
        return true
    }

    /** Moves [from] to [to] when nothing is at [to]: a rename, or a copy and delete when the rename cannot be done. False when nothing moved. */
    private fun moveFolder(from: File, to: File): Boolean {
        if (to.exists()) return false
        to.parentFile?.mkdirs()
        if (from.renameTo(to)) return true
        val copied = catchingUnlessCancelled { from.copyRecursively(to, overwrite = false) }.getOrDefault(false)
        if (!copied) {
            to.deleteRecursively()
            return false
        }
        from.deleteRecursively()
        return true
    }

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
        /** The label of the app the pages were shared in from, or null for a document made here (Milestone R, R.5). */
        sourceApp: String? = null,
        /** The SHA-256 of the one file the document is imported from, so importing it again warns (A9-D01); null otherwise. */
        contentSha256: String? = null,
        /** For a PDF copy of a scan (A14-007): the scan and the version of it the copy is built from. Written with the row. */
        pdfCopyOf: PdfCopyLink? = null,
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
            sourceApp = sourceApp,
            contentSha256 = contentSha256,
            pdfCopyOf = pdfCopyOf?.scan?.value,
            pdfCopySourceAt = pdfCopyOf?.scanUpdatedAt?.toEpochMilliseconds(),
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
        /** The label of the app the file was shared in from, or null (Milestone R, R.5). */
        sourceApp: String? = null,
        /** The SHA-256 of [source] when it is a file the person imported (A9-D01); null for a tool's result. */
        contentSha256: String? = null,
        /** For a PDF copy of a scan (A14-007): the scan it was made from. */
        pdfCopyOf: PdfCopyLink? = null,
        /**
         * True when [title] is a name the person chose (a file name that reads as one), so automatic naming leaves it alone (A9-D02). False
         * keeps the title open to a name read from the PDF's text, as for a camera's `scan_0012.pdf`.
         */
        lockTitle: Boolean = false,
    ): Document? = withContext(dispatchers.io) {
        create(
            title = title,
            kind = DocumentKind.PDF,
            sourceMode = SourceMode.IMPORT,
            id = id,
            lockTitle = lockTitle,
            sourceApp = sourceApp,
            contentSha256 = contentSha256,
            pdfCopyOf = pdfCopyOf,
        )
        val original = fileStore.pdfOriginal(id)
        // The row is already written, so a copy that fails or is cancelled takes it back with its partial file. That cleanup runs
        // non-cancellable: under a cancel it would stop at its first suspension and leave a PDF row with no file in the library.
        val copied = try {
            source.inputStream().use { input -> fileStore.writeAtomically(original, input) }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { removeDocumentRow(id) }
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (copied?.isSuccess != true) {
            withContext(NonCancellable) { removeDocumentRow(id) }
            return@withContext null
        }
        val coverFile = fileStore.pdfCover(id)
        val coverPath = cover
            ?.takeIf { fileStore.writeAtomically(coverFile, it).isSuccess }
            ?.let { coverFile.absolutePath }
        val size = original.length() + (if (coverPath != null) coverFile.length() else 0L)
        documents.setPdfDetails(id.value, pageCount, size, coverPath, now())
        indexPdfTitle(id, title)
        document(id)
    }

    /**
     * Puts a PDF document's title in the search index, as one row under [pdfIndexId]. The index is otherwise one row per scan page,
     * and a PDF document has no page rows, so a PDF could not be found by its name at all. A rename updates the row with the rest
     * (`retitle`), and the row goes with the document's other rows when it is deleted.
     */
    private suspend fun indexPdfTitle(id: DocumentId, title: String) {
        val index = search ?: return
        index.unindexPage(pdfIndexId(id))
        index.addPage(pageId = pdfIndexId(id), documentId = id.value, text = "", title = title.trim(), updatedAt = now())
    }

    /** Gives every PDF document made before PDF titles were indexed its row; run at startup, it finds nothing to do after the first. */
    suspend fun indexPdfTitles(): Int = withContext(dispatchers.io) {
        val index = search ?: return@withContext 0
        var added = 0
        documents.observeLive().first().filter { it.kind == DocumentKind.PDF.name }.forEach { row ->
            if (index.hasPage(pdfIndexId(DocumentId(row.id))) == 0) {
                indexPdfTitle(DocumentId(row.id), row.title)
                added++
            }
        }
        added
    }

    // ---------------------------------------------------------------- a PDF document's own text (A9-D02, X7-013)

    /**
     * Indexes page [index] of PDF document [id] with [text], the page's own text (or its OCR), so a search finds words inside the PDF.
     * Page 1 shares the document's title row ([pdfIndexId]), which a PDF always has; a later page has a row of its own while it has
     * text, and none when it has none. Rows carry the title, as a scan's pages do, so a rename reaches them.
     */
    suspend fun indexPdfPage(id: DocumentId, index: Int, text: String) {
        withContext(dispatchers.io) {
            val searchIndex = search ?: return@withContext
            val title = documents.byId(id.value)?.title?.trim() ?: return@withContext
            val pageId = pdfPageIndexId(id, index)
            if (index > 0 && text.isBlank()) {
                searchIndex.unindexPage(pageId)
            } else {
                searchIndex.reindexPage(pageId = pageId, documentId = id.value, text = text, title = title, updatedAt = now())
            }
        }
    }

    /** Removes the rows of pages [from] (at least 1) until [until] of PDF document [id]: the pages a rewritten file no longer has. */
    suspend fun unindexPdfPages(id: DocumentId, from: Int, until: Int) {
        withContext(dispatchers.io) {
            val searchIndex = search ?: return@withContext
            for (index in maxOf(from, 1) until until) searchIndex.unindexPage(pdfPageIndexId(id, index))
        }
    }

    /**
     * What the text index last recorded about PDF document [id]'s file (A9-D02), as the text [setPdfTextMark] wrote, or null when it
     * has recorded nothing. Kept in a small file beside the PDF, so no schema change is needed and it goes with the document.
     */
    suspend fun pdfTextMark(id: DocumentId): String? = withContext(dispatchers.io) {
        catchingUnlessCancelled { pdfTextMarkFile(id).takeIf { it.isFile }?.readText() }.getOrNull()
    }

    /** Records [mark] for PDF document [id] (see [pdfTextMark]); null forgets it, so the text is read again. */
    suspend fun setPdfTextMark(id: DocumentId, mark: String?) {
        withContext(dispatchers.io) {
            val file = pdfTextMarkFile(id)
            if (mark == null) {
                file.delete()
            } else if (file.parentFile?.isDirectory == true) {
                fileStore.writeAtomically(file, mark.toByteArray(Charsets.UTF_8))
            }
        }
    }

    /**
     * True when PDF document [id] has its row in the search index, or when there is no index to have one in. False after the index
     * lost it (a restore that brought the files back but not the index), so its text is read again.
     */
    suspend fun isPdfIndexed(id: DocumentId): Boolean = withContext(dispatchers.io) {
        val searchIndex = search ?: return@withContext true
        searchIndex.hasPage(pdfIndexId(id)) > 0
    }

    /** The live PDF documents, for the background work that reads their text. Not for a screen: it reads every live row. */
    suspend fun livePdfDocuments(): List<Document> = withContext(dispatchers.io) {
        documents.observeLive().first().filter { it.kind == DocumentKind.PDF.name }.map { it.toDomain() }
    }

    /**
     * Removes the live PDF documents that have no file: a row is written before its file is copied, so a process death during the copy
     * leaves a row that cannot be opened. Only rows created before [createdBeforeMillis] are looked at, so an import that is running now
     * is never touched. Returns how many were removed; their names are not logged.
     */
    suspend fun removeUnfinishedPdfs(createdBeforeMillis: Long): Int = withContext(dispatchers.io) {
        var removed = 0
        for (document in livePdfDocuments()) {
            if (document.createdAt.toEpochMilliseconds() >= createdBeforeMillis) continue
            if (fileStore.pdfOriginal(document.id).isFile) continue
            if (purge(document.id).isSuccess) removed++
        }
        removed
    }

    /** Takes a document's row and its folder back out: what a PDF import that did not get its file leaves behind. */
    private suspend fun removeDocumentRow(id: DocumentId) {
        fileStore.deleteDocument(id)
        documents.delete(id.value)
    }

    private fun pdfTextMarkFile(id: DocumentId): File = File(fileStore.documentDir(id), PDF_TEXT_MARK)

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
        catchingUnlessCancelled {
            documents.rename(id.value, title.trim(), NameSortKey.of(title.trim()), now())
            search?.retitle(id.value, title.trim())
        }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_rename", it)) })
    }

    /**
     * Gives a document the name automatic naming chose (FR-AI-003). It writes only while the title is unlocked, and returns
     * false when it did not: the document was renamed by the person, or it is gone.
     */
    suspend fun nameAutomatically(id: DocumentId, title: String): Boolean = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            val changed = documents.renameAutomatically(id.value, title.trim(), NameSortKey.of(title.trim()), now()) > 0
            if (changed) search?.retitle(id.value, title.trim())
            changed
        }.getOrDefault(false)
    }

    /** The titles of the live documents other than [id], for the `{counter}` token to step past (FR-AI-003). */
    suspend fun liveTitlesExcept(id: DocumentId): List<String> = withContext(dispatchers.io) {
        documents.liveTitlesExcept(id.value)
    }

    suspend fun setPinned(id: DocumentId, pinned: Boolean): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setPinned(id.value, pinned) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_pin", it)) })
    }

    /** Sets when a document was made, for an import of files that carry their own dates (M7 7.3, FR-LIB-018). */
    suspend fun setCreatedAt(id: DocumentId, createdAtMillis: Long): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setCreatedAt(id.value, createdAtMillis) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_document_dates", it)) })
    }

    suspend fun setColor(id: DocumentId, color: DocumentColor?): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setColor(id.value, color?.name) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_color", it)) })
    }

    /** Records the number and the code read off the paper (M1 1.16-03); either may be null. */
    suspend fun setLabels(id: DocumentId, asn: Long?, barcode: String?, barcodeFormat: String? = null): OsResult<Unit> =
        withContext(dispatchers.io) {
            catchingUnlessCancelled {
                // A format is only kept with the code it was read from: without a code there is no symbology to keep (FR-LIB-016).
                val format = if (barcode == null) null else barcodeFormat
                documents.setLabels(id.value, asn, barcode, format, now())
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
        val done = ArrayList<MovedPage>()
        runCatching {
            val touched = linkedSetOf<DocumentId>()
            val moved = ArrayList<Page>()
            val title = documents.byId(to.value)?.title.orEmpty()
            for (pageId in pageIds) {
                val entity = pages.byId(pageId.value) ?: continue
                val from = DocumentId(entity.documentId)
                if (from == to) continue
                val step = movePage(entity, from, to)
                done += step
                search?.let { index ->
                    index.unindexPage(pageId.value)
                    step.indexedText?.let { text -> index.addPage(pageId.value, to.value, text, title, now()) }
                }
                touched += from
                moved += step.row.toDomain()
            }
            touched.forEach { source ->
                resequence(source)
                refreshCounters(source)
                refreshFirstLine(source)
            }
            if (moved.isNotEmpty()) {
                refreshCounters(to)
                refreshFirstLine(to)
            }
            moved.toList()
        }.fold(
            { OsResult.success(it) },
            { failure ->
                // All or nothing: the pages already moved by this call go back, so a failure part-way leaves every page where it
                // was and the caller's "could not move" is the whole truth, with nothing half-done to undo.
                withContext(NonCancellable) {
                    done.asReversed().forEach { step -> moveBack(step) }
                    if (done.isNotEmpty()) {
                        val sources = done.map { DocumentId(it.entity.documentId) }.distinct()
                        catchingUnlessCancelled { (sources + to).forEach { refreshCounters(it) } }
                    }
                }
                if (failure is CancellationException) throw failure
                OsResult.failure(OsError.Failed("error_move_pages", failure))
            },
        )
    }

    /**
     * Moves one page's row, its recognised-text record and its folder into [to]. The rows are written first and the folder is
     * renamed last; a rename that fails puts the rows back where the files still are, so the row never names a folder the files
     * are not in after an error. (A death between the two is the one window left: the row then names the new folder.)
     */
    private suspend fun movePage(entity: PageEntity, from: DocumentId, to: DocumentId): MovedPage {
        val pageId = PageId(entity.id)
        val oldDir = fileStore.pageDir(from, pageId)
        val newDir = fileStore.pageDir(to, pageId)
        val oldRoot = oldDir.absolutePath

        fun rebase(path: String?): String? = path?.let {
            if (it.startsWith(oldRoot)) newDir.absolutePath + it.removePrefix(oldRoot) else it
        }
        val record = ocrResults?.forPage(pageId.value)
        val indexedText = search?.indexedTextOf(pageId.value)
        val row = pages.moveToEnd(
            entity.copy(
                documentId = to.value,
                originalPath = rebase(entity.originalPath) ?: entity.originalPath,
                renderPath = rebase(entity.renderPath),
                thumbPath = rebase(entity.thumbPath),
            ),
        )
        try {
            record?.let { ocrResults?.upsert(it.copy(resultPath = rebase(it.resultPath) ?: it.resultPath)) }
            if (oldDir.exists()) {
                newDir.parentFile?.mkdirs()
                if (!oldDir.renameTo(newDir)) {
                    try {
                        oldDir.copyRecursively(newDir, overwrite = true)
                    } catch (copyFailed: Exception) {
                        // The old folder is whole; a half-made copy is removed so the page has one folder.
                        newDir.deleteRecursively()
                        throw copyFailed
                    }
                    oldDir.deleteRecursively()
                }
            }
        } catch (failed: Exception) {
            withContext(NonCancellable) {
                pages.upsert(entity)
                record?.let { ocrResults?.upsert(it) }
            }
            throw failed
        }
        return MovedPage(entity, row, record, oldDir, newDir, indexedText)
    }

    /** Takes back one [movePage], for a move that failed part-way. Each part is tried on its own, so one failing does not stop the rest. */
    private suspend fun moveBack(step: MovedPage) {
        catchingUnlessCancelled {
            if (step.newDir.exists() && !step.newDir.renameTo(step.oldDir)) {
                step.newDir.copyRecursively(step.oldDir, overwrite = true)
                step.newDir.deleteRecursively()
            }
        }.onFailure { OsLog.w(TAG, "move back of a page's files failed (${it::class.simpleName})") }
        catchingUnlessCancelled {
            pages.upsert(step.entity)
            step.record?.let { ocrResults?.upsert(it) }
            val index = search
            if (index != null && step.indexedText != null) {
                val sourceTitle = documents.byId(step.entity.documentId)?.title.orEmpty()
                index.unindexPage(step.entity.id)
                index.addPage(step.entity.id, step.entity.documentId, step.indexedText, sourceTitle, now())
            }
        }.onFailure { OsLog.w(TAG, "move back of a page's row failed (${it::class.simpleName})") }
    }

    /** What one page's move changed, so a move that fails later can be taken back. */
    private class MovedPage(
        val entity: PageEntity,
        val row: PageEntity,
        val record: OcrResultEntity?,
        val oldDir: File,
        val newDir: File,
        val indexedText: String?,
    )

    /**
     * Moves a document to the trash. The files stay on disk until the purge, so restore is instant
     * and undo is a single row update (FR-LIB-006, FR-UX-005).
     */
    suspend fun trash(id: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            val now = now()
            documents.setTrashed(id.value, now, now)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_trash", it)) })
    }

    suspend fun restore(id: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setTrashed(id.value, null, now()) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_restore", it)) })
    }

    /**
     * Removes a document for good: rows first (so no query can see a document whose files are gone),
     * then the files. A crash between the two leaves orphan files, which the reconciliation sweeps
     * (ARD 7.5).
     *
     * [deleteExports] also removes the document's cached exports, which live outside its folder and would otherwise stay readable
     * in the cache after the document is gone. It is off by default because a caller that has just handed an export to another
     * app (a scan returned to its caller) must not delete the file that app is still reading.
     */
    suspend fun purge(id: DocumentId, deleteExports: Boolean = false): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            documents.delete(id.value)
            search?.unindexDocument(id.value)
            fileStore.deleteDocument(id)
            if (deleteExports) fileStore.deleteExportsOf(id)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_purge", it)) })
    }

    suspend fun setProcessingState(id: DocumentId, state: ProcessingState): OsResult<Unit> =
        withContext(dispatchers.io) {
            catchingUnlessCancelled {
                documents.setProcessingState(id.value, state.name, now())
            }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_state", it)) })
        }

    /** Records the document type a capture mode or the classifier decided (FR-CAP-013..019). */
    suspend fun setDocumentType(
        id: DocumentId,
        docType: DocumentType,
        confidence: Float?,
    ): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setDocumentType(id.value, docType.id, confidence, now()) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_doc_type", it)) })
    }

    /** Records the capture mode a document was made in; a draft changes it while its first page is still to come. */
    suspend fun setSourceMode(id: DocumentId, mode: SourceMode): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setSourceMode(id.value, mode.id, now()) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_source_mode", it)) })
    }

    suspend fun setDraft(id: DocumentId, isDraft: Boolean): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            documents.setDraft(id.value, isDraft, now())
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_draft", it)) })
    }

    // ---------------------------------------------------------------- organised library (M2 2.1)

    /** The pinned documents the filter lets through, in the order asked for (FR-LIB-002, FR-LIB-003). */
    fun observeLibraryPinned(sort: LibrarySort, filter: LibraryFilter): Flow<List<Document>> {
        // Without an OCR filter the query that leaves out the OCR clause is used: it is not re-run on every page and OCR write.
        val rows = if (filter.ocr == null) {
            documents.observeLibraryPinnedAnyOcr(
                scopeAll = filter.isFiltering,
                folderId = filter.folder?.value,
                tagId = filter.tag?.value,
                color = filter.color?.name,
                docType = filter.type?.id,
                sortKey = sort.key.name,
                descending = sort.descending,
            )
        } else {
            documents.observeLibraryPinned(
                scopeAll = filter.isFiltering,
                folderId = filter.folder?.value,
                tagId = filter.tag?.value,
                color = filter.color?.name,
                docType = filter.type?.id,
                ocrStatus = filter.ocr?.name,
                sortKey = sort.key.name,
                descending = sort.descending,
            )
        }
        // A write that changes no listed row still re-runs the query; an unchanged result is not passed on to the grid. The rows are
        // mapped off the main thread, as observeLive is.
        return rows.distinctUntilChanged().map { list -> list.map(DocumentEntity::toDomain) }.flowOn(dispatchers.default)
    }

    /**
     * One window of the grid: [limit] unpinned documents from [offset]. The library asks for windows as the person scrolls, so
     * it never holds the whole list (FR-LIB-003, the 1,000-document budget).
     */
    fun observeLibraryWindow(sort: LibrarySort, filter: LibraryFilter, limit: Int, offset: Int): Flow<List<Document>> {
        val rows = if (filter.ocr == null) {
            documents.observeLibraryWindowAnyOcr(
                scopeAll = filter.isFiltering,
                folderId = filter.folder?.value,
                tagId = filter.tag?.value,
                color = filter.color?.name,
                docType = filter.type?.id,
                sortKey = sort.key.name,
                descending = sort.descending,
                limit = limit,
                offset = offset,
            )
        } else {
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
            )
        }
        return rows.distinctUntilChanged().map { list -> list.map(DocumentEntity::toDomain) }.flowOn(dispatchers.default)
    }

    /**
     * How many live documents carry each type (Milestone R, R.5): the library's type chips show these counts. A type the library
     * has none of is absent, so a chip for it is not offered.
     */
    fun observeTypeCounts(): Flow<Map<DocumentType, Int>> = documents.observeTypeCounts().map { rows -> typeCountsOf(rows) }

    /**
     * Fills in the first line of up to [batch] live documents that have recognised text but no first line yet (Milestone R, R.5).
     * The library calls it when it opens and again until it returns 0, so a library read before this build gets its lines in
     * batches, not all at once. Returns how many documents it looked at.
     */
    suspend fun backfillFirstLines(batch: Int = FIRST_LINE_BATCH): Int = withContext(dispatchers.io) {
        val ids = documents.idsNeedingFirstLine(batch)
        ids.forEach { id -> documents.setFirstLine(id, firstLineOfDocument(documents, id).orEmpty()) }
        ids.size
    }

    /** How many unpinned documents the grid holds for [filter], for the header and the end of the windows. */
    fun observeLibraryCount(filter: LibraryFilter): Flow<Int> {
        val count = if (filter.ocr == null) {
            documents.observeLibraryCountAnyOcr(
                scopeAll = filter.isFiltering,
                folderId = filter.folder?.value,
                tagId = filter.tag?.value,
                color = filter.color?.name,
                docType = filter.type?.id,
            )
        } else {
            documents.observeLibraryCount(
                scopeAll = filter.isFiltering,
                folderId = filter.folder?.value,
                tagId = filter.tag?.value,
                color = filter.color?.name,
                docType = filter.type?.id,
                ocrStatus = filter.ocr?.name,
            )
        }
        return count.distinctUntilChanged()
    }

    /** The organising state of [ids] as it is now, read before a bulk action so that action can be taken back. */
    suspend fun labelsOf(ids: List<DocumentId>): List<DocumentLabels> = withContext(dispatchers.io) {
        documents.labelsOf(ids.map { it.value }).map { row ->
            DocumentLabels(
                id = DocumentId(row.id),
                folder = row.folderId?.let(::FolderId),
                color = row.color?.let { name -> catchingUnlessCancelled { DocumentColor.valueOf(name) }.getOrNull() },
                pinned = row.pinned,
            )
        }
    }

    /** Puts [ids] in [folder], or at the top level for null. Organising leaves `updatedAt` alone: that stamp is the content's. */
    suspend fun moveToFolder(ids: List<DocumentId>, folder: FolderId?): OsResult<Unit> = withContext(dispatchers.io) {
        if (ids.isEmpty()) return@withContext OsResult.success(Unit)
        catchingUnlessCancelled { documents.setFolder(ids.map { it.value }, folder?.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_move_folder", it)) })
    }

    suspend fun setPinnedAll(ids: List<DocumentId>, pinned: Boolean): OsResult<Unit> = withContext(dispatchers.io) {
        if (ids.isEmpty()) return@withContext OsResult.success(Unit)
        catchingUnlessCancelled { documents.setPinnedAll(ids.map { it.value }, pinned) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_pin", it)) })
    }

    suspend fun setColorAll(ids: List<DocumentId>, color: DocumentColor?): OsResult<Unit> = withContext(dispatchers.io) {
        if (ids.isEmpty()) return@withContext OsResult.success(Unit)
        catchingUnlessCancelled { documents.setColorAll(ids.map { it.value }, color?.name) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_color", it)) })
    }

    /**
     * Writes back what [labels] recorded: each document's folder, colour and pin as they were. Documents are grouped by value so an
     * undo of a large bulk action is a handful of statements, not one per document.
     */
    suspend fun restoreLabels(labels: List<DocumentLabels>): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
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
        /** When the page was taken, epoch milliseconds: the capture's own time, or an import's photo time. Null means now (A8-010). */
        capturedAt: Long? = null,
    ): Page = withContext(dispatchers.io) {
        val entity = PageEntity(
            id = pageId.value,
            documentId = documentId.value,
            // The index is chosen inside the insert's transaction (insertAtEnd), so two adds at once cannot take the same one.
            pageIndex = 0,
            originalPath = originalPath,
            recipeJson = RecipeCodec.encode(recipe),
            recipeVersion = recipe.recipeVersion,
            engineVersion = engineVersion,
            renderPath = null,
            thumbPath = null,
            width = width,
            height = height,
            originalHash = originalHash,
            capturedAt = capturedAt ?: now(),
        )
        // An insert, not an upsert: a clash must fail the add, not turn into an update of nothing that loses the page.
        val placed = pages.insertAtEnd(entity)
        // The row is written and is the page: a failed counter refresh leaves the counts a little behind, which the next refresh
        // corrects, and it is not reported as a failed capture (a retake would then add the same picture again).
        // The new original is the only file this adds, so its size is added rather than the whole folder walked again.
        catchingUnlessCancelled { refreshCounters(documentId, sizeDelta = File(originalPath).length()) }
            .onFailure { OsLog.w(TAG, "page counters not refreshed (${it::class.simpleName})") }
        placed.toDomain()
    }

    /** Writes [jpeg] as a new page's original and adds the page at the end of [documentId] (M1 1.18-02: a stitched page). */
    suspend fun addPageFromBytes(documentId: DocumentId, jpeg: ByteArray, width: Int, height: Int): OsResult<Page> =
        withContext(dispatchers.io) {
            catchingUnlessCancelled {
                val pageId = Ids.page()
                val target = fileStore.originalFile(documentId, pageId)
                try {
                    val hash = fileStore.writeAtomically(target, jpeg).getOrThrow()
                    addPage(
                        documentId, target.absolutePath, hash, EngineVersions.CAPTURE_ONLY,
                        width = width, height = height, pageId = pageId,
                    )
                } catch (failed: Exception) {
                    withContext(NonCancellable) { removeFilesOfUnlistedPage(documentId, pageId) }
                    throw failed
                }
            }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_add_page", it)) })
        }

    suspend fun deletePage(pageId: PageId): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            val entity = pages.byId(pageId.value) ?: return@catchingUnlessCancelled
            pages.delete(pageId.value)
            search?.unindexPage(pageId.value)
            // A version that lists the page (the snapshot a page delete takes first) keeps its files for a restore.
            if (pageId.value !in manifestPageIds(DocumentId(entity.documentId))) {
                fileStore.deletePage(DocumentId(entity.documentId), pageId)
            }
            resequence(DocumentId(entity.documentId))
            refreshCounters(DocumentId(entity.documentId))
            // The first line is the first page's text: deleting the first page must not leave the deleted page's line on the card.
            refreshFirstLine(DocumentId(entity.documentId))
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_delete_page", it)) })
    }

    /**
     * Deletes several pages in one go. Returns the removed pages so the caller can offer a single
     * undo that restores all of them (FR-UX-005).
     */
    suspend fun deletePages(pageIds: List<PageId>): OsResult<List<Page>> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            // The words leave the index with the page, or Find would still return a page that is no longer in its document. The
            // page's `ocr.json` keeps them, and putting the page back indexes them again; if the delete below fails, the index
            // backfill reads the surviving pages back in.
            pageIds.forEach { id -> search?.unindexPage(id.value) }
            // One transaction (R14a-007): all the rows go or none do, so the undo list below is always what was removed.
            val order = pageIds.withIndex().associate { (index, id) -> id.value to index }
            val removed = pages.deleteAll(pageIds.map { it.value }.distinct()).sortedBy { order[it.id] ?: Int.MAX_VALUE }
            removed.map { DocumentId(it.documentId) }.distinct().forEach { documentId ->
                resequence(documentId)
                refreshCounters(documentId)
                refreshFirstLine(documentId)
            }
            removed.map(PageEntity::toDomain)
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_delete_pages", it)) })
    }

    /**
     * Deletes the files of a page whose row is already gone: what Delete forever and the 30-day purge do to a page in Trash
     * (Milestone R D3). Does nothing while the page has a row, so a page put back in the meantime keeps its files.
     */
    suspend fun deletePageFiles(documentId: DocumentId, pageId: PageId) = withContext(dispatchers.io) {
        if (pages.byId(pageId.value) == null) {
            search?.unindexPage(pageId.value)
            // A version of the document that still lists the page keeps its files, so restoring that version brings the page back
            // with its picture; the startup sweep removes them once no version names the page.
            if (pageId.value !in manifestPageIds(documentId)) fileStore.deletePage(documentId, pageId)
        }
    }

    /**
     * Deletes the page folders inside [documentId]'s folder that nothing points at any more: no page row, no version of the
     * document, and no id in [keep] (the pages in Trash, whose files wait there for Put back). A folder changed in the last few
     * minutes is left alone, because a capture writes its file a moment before its row. Run by the startup reconciliation (ARD 7.5);
     * returns how many folders went.
     */
    suspend fun sweepOrphanPages(documentId: DocumentId, keep: Set<String>): Int = withContext(dispatchers.io) {
        val folders = fileStore.pageDirectories(documentId)
        if (folders.isEmpty()) return@withContext 0
        val rows = pages.forDocument(documentId.value).mapTo(HashSet()) { it.id }
        val named = manifestPageIds(documentId)
        val cutoff = now() - ORPHAN_PAGE_GRACE_MILLIS
        folders.count { dir ->
            val orphan = dir.name !in rows && dir.name !in keep && dir.name !in named && dir.lastModified() < cutoff &&
                // Read again just before the delete: a page moved in from another document since the rows were read has its row.
                pages.byId(dir.name) == null
            if (orphan) {
                search?.unindexPage(dir.name)
                fileStore.deletePage(documentId, PageId(dir.name))
            }
            orphan
        }
    }

    /** The ids of the pages the document's kept versions list: their files must stay while a version can bring them back. */
    private fun manifestPageIds(documentId: DocumentId): Set<String> =
        fileStore.versionManifests(documentId).flatMapTo(HashSet()) { file ->
            catchingUnlessCancelled {
                Json.parseToJsonElement(file.readText()).jsonObject["pages"]?.jsonArray
                    ?.map { element -> element.jsonObject.text("id") }
            }.getOrNull().orEmpty()
        }

    /**
     * Re-inserts a page at its old index, which is what the undo of a page deletion and Put back from Trash need. The file
     * is still on disk (the trash model keeps it until a purge), so only the row comes back, with its quality check and its
     * recognised text.
     */
    suspend fun reinsertPage(page: Page): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            val documentId = page.documentId
            // insertAt shifts the later pages and writes the row in one transaction, clamps an index past the end to the end, and
            // throws on a page id that has a row elsewhere rather than taking that row over.
            pages.insertAt(
                PageEntity(
                    id = page.id.value,
                    documentId = documentId.value,
                    pageIndex = page.index.coerceAtLeast(0),
                    originalPath = page.originalPath,
                    recipeJson = RecipeCodec.encode(page.recipe),
                    recipeVersion = page.recipe.recipeVersion,
                    engineVersion = page.engineVersion,
                    renderPath = page.renderPath,
                    thumbPath = page.thumbPath,
                    width = page.width,
                    height = page.height,
                    originalHash = fileStore.hashOf(File(page.originalPath)),
                    qualityFlags = page.qualityFlags,
                    qualityDismissed = page.qualityDismissed,
                ),
            )
            restoreRecognition(documentId, page.id)
            refreshCounters(documentId)
            refreshFirstLine(documentId)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_restore_page", it)) })
    }

    /**
     * Writes a page's recognised text back when the page returns: its record row and its words in the search index, both read
     * from its `ocr.json`. That file was kept while the page was out, and it holds the person's corrections and the flag that
     * stops the next OCR pass overwriting them, so a corrected page comes back corrected. A page with no file was never read,
     * and there is nothing to restore.
     */
    private suspend fun restoreRecognition(documentId: DocumentId, pageId: PageId) {
        val file = fileStore.ocrFile(documentId, pageId)
        val result = catchingUnlessCancelled { file.readText() }.getOrNull()?.let { OcrDocumentCodec.decode(it) } ?: return
        ocrResults?.upsert(
            OcrResultEntity(
                pageId = pageId.value,
                engine = result.engine,
                engineVersion = result.engineVersion,
                lang = result.languageTag,
                resultPath = file.absolutePath,
                meanConfidence = result.meanConfidence,
                userEdited = result.userEdited,
                createdAt = now(),
            ),
        )
        search?.let { index ->
            val text = OcrText.of(result)
            val title = documents.byId(documentId.value)?.title.orEmpty()
            index.unindexPage(pageId.value)
            // Indexed whenever there is text or a title, as the OCR path does: a title alone still finds the page.
            if (text.isNotBlank() || title.isNotBlank()) index.addPage(pageId.value, documentId.value, text, title, now())
        }
    }

    /** Works the document's first line out of its pages' text again, after pages came or went (Milestone R, R.5). */
    private suspend fun refreshFirstLine(documentId: DocumentId) {
        documents.setFirstLine(documentId.value, firstLineOfDocument(documents, documentId.value).orEmpty())
    }

    /** Duplicates a page, including its original file, so the copy is independently editable. */
    suspend fun duplicatePage(pageId: PageId): OsResult<Page> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            val source = pages.byId(pageId.value) ?: throw java.io.FileNotFoundException(pageId.value)
            val documentId = DocumentId(source.documentId)
            val newId = Ids.page()
            val sourceFile = File(source.originalPath)
            val extension = sourceFile.extension.ifEmpty { "jpg" }
            val target = fileStore.originalFile(documentId, newId, extension)
            try {
                target.parentFile?.mkdirs()
                sourceFile.copyTo(target, overwrite = true)

                // Made room for and inserted in one transaction: the unique (documentId, pageIndex) index would reject an insert
                // that reuses the source index, and a death between the two must not leave a gap.
                val copy = pages.insertAt(
                    source.copy(
                        id = newId.value,
                        pageIndex = source.pageIndex + 1,
                        originalPath = target.absolutePath,
                        renderPath = null,
                        thumbPath = null,
                    ),
                )
                refreshCounters(documentId, sizeDelta = target.length())
                copy.toDomain()
            } catch (failed: Exception) {
                // A copy that failed part-way is not left in the document's folder for the sweep to find later.
                withContext(NonCancellable) { removeFilesOfUnlistedPage(documentId, newId) }
                throw failed
            }
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_duplicate_page", it)) })
    }

    suspend fun reorderPages(documentId: DocumentId, orderedIds: List<PageId>): OsResult<Unit> =
        withContext(dispatchers.io) {
            catchingUnlessCancelled {
                pages.reorder(documentId.value, orderedIds.map { it.value })
                // The first line is read from the first page, so a page moved to the front changes the card's line.
                refreshFirstLine(documentId)
            }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_reorder", it)) })
        }

    /**
     * Writes a page's recipe. [touch] stamps the document as changed now, which is right for an edit the person made; the pipeline
     * passes false for a recipe it settles on its own (an orientation it read), so a re-run does not move an old document to the
     * top of the library as if it had just been edited.
     */
    suspend fun updateRecipe(pageId: PageId, recipe: Recipe, touch: Boolean = true): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled {
            // A recipe this build cannot read is not written over: it would read as empty here, and the crop, turn and filter
            // a newer build saved would be lost. The page still shows; the edit is refused.
            val stored = pages.byId(pageId.value)
            if (stored != null && RecipeCodec.decodeOrNull(stored.recipeJson) == null) {
                throw IllegalStateException("The stored recipe of ${pageId.value} cannot be read by this build")
            }
            pages.setRecipe(pageId.value, RecipeCodec.encode(recipe), recipe.recipeVersion)
            // A recipe is a row, not a file: nothing on disk changed, so the size is kept and the folder is not walked again.
            if (touch && stored != null) refreshCounters(DocumentId(stored.documentId), sizeDelta = 0L)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_recipe", it)) })
    }

    /**
     * Writes several pages' recipes (a look applied to all pages) and refreshes each document's counters once, not once per page.
     * Stops at the first failure, which it returns; the recipes written before it stay written, as with one [updateRecipe] each.
     */
    suspend fun updateRecipes(changes: List<Pair<PageId, Recipe>>, touch: Boolean = true): OsResult<Unit> =
        withContext(dispatchers.io) {
            catchingUnlessCancelled {
                val touched = linkedSetOf<DocumentId>()
                changes.forEach { (pageId, recipe) ->
                    val stored = pages.byId(pageId.value)
                    if (stored != null && RecipeCodec.decodeOrNull(stored.recipeJson) == null) {
                        throw IllegalStateException("The stored recipe of ${pageId.value} cannot be read by this build")
                    }
                    pages.setRecipe(pageId.value, RecipeCodec.encode(recipe), recipe.recipeVersion)
                    if (stored != null) touched += DocumentId(stored.documentId)
                }
                if (touch) touched.forEach { refreshCounters(it, sizeDelta = 0L) }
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

    /**
     * Writes [jpeg] as the page's thumbnail file and points the page at it (FR-LIB, M1 1.4-15). The write, the pointer and the sweep of
     * the older thumbnails run one at a time: two writers of one page (the capture's check and the pipeline) would otherwise let one
     * sweep delete the file the other has just pointed the page at, which leaves a page with a thumbnail that is not there.
     */
    suspend fun writeThumbnail(pageId: PageId, jpeg: ByteArray): String? = withContext(dispatchers.io) {
        thumbnailWrites.withLock {
            val page = pages.byId(pageId.value) ?: return@withLock null
            // Named by its content, so a changed page gets a new path and every screen showing the old one loads the new picture.
            val revision = java.util.zip.CRC32().apply { update(jpeg) }.value.toString(HEX_RADIX)
            val file = fileStore.thumbFile(DocumentId(page.documentId), pageId, revision)
            fileStore.writeAtomically(file, jpeg).getOrNull() ?: return@withLock null
            // A purge that landed during the write leaves no row to point at the file, and the write made the folder again
            // (R14a-014): it is removed now, not left until the next start.
            if (documents.byId(page.documentId) == null) {
                fileStore.deleteDocument(DocumentId(page.documentId))
                return@withLock null
            }
            pages.setThumbnail(pageId.value, file.absolutePath)
            val freed = file.parentFile?.listFiles()?.filter { it != file && isThumbName(it.name) }
                ?.sumOf { old -> old.length().takeIf { old.delete() } ?: 0L } ?: 0L
            // The library card shows the first page's thumbnail, so the document's cover follows it. A thumbnail is a cache, not a
            // change the person made, so the document's time is kept, and the size moves by the files written and removed.
            refreshCounters(DocumentId(page.documentId), sizeDelta = file.length() - freed, touch = false)
            file.absolutePath
        }
    }

    /** Serialises [writeThumbnail]; one repository serves the whole app, and a thumbnail is a few kilobytes, so one slot is enough. */
    private val thumbnailWrites = Mutex()

    /** Serialises [transformRecipe], so a change read and written back by it is never overwritten by another read-then-write. */
    private val recipeLock = Mutex()

    /**
     * Changes a page's stored recipe with [change]: the recipe is read and written back under one lock, so a turn, a filter or a crop
     * written a moment earlier is kept and not replaced by a copy read before it. A recipe this build cannot read is refused, as in
     * [updateRecipe]. [touch] is [updateRecipe]'s: false writes the recipe without moving the document's change time, for a
     * correction the app makes on its own (an upright turn for the text reader, R03a-014).
     */
    suspend fun transformRecipe(pageId: PageId, touch: Boolean = true, change: (Recipe) -> Recipe): OsResult<Unit> =
        withContext(dispatchers.io) {
            recipeLock.withLock {
                val stored = catchingUnlessCancelled { pages.byId(pageId.value) }
                    .getOrElse { return@withLock OsResult.failure(OsError.Failed("error_recipe", it)) }
                    ?: return@withLock OsResult.failure(OsError.NotFound)
                val current = RecipeCodec.decodeOrNull(stored.recipeJson)
                    ?: return@withLock OsResult.failure(OsError.Failed("error_recipe"))
                updateRecipe(pageId, change(current), touch)
            }
        }

    suspend fun setThumbnail(pageId: PageId, path: String) {
        withContext(dispatchers.io) { pages.setThumbnail(pageId.value, path) }
    }

    // ---------------------------------------------------------------- versions

    /**
     * The one versioning service (FR-LIB-012, phase 5.5). A PDF's file and a scan document's page list are both snapshotted and restored
     * through it, and the History screen reads it.
     */
    val documentVersions: DocumentVersions = DocumentVersions(RoomVersionStore(versions, dispatchers), RepositoryVersionFiles()).also {
        // Every snapshot applies the person's retention choice, read at the time of the snapshot (FR-LIB-012).
        it.retentionSource = retentionPolicy ?: suspend { RetentionPolicy.DEFAULT }
    }

    /**
     * Keeps the scan document's page list before a destructive page operation (FR-PDF-008). Delegates to [documentVersions], so the
     * snapshot is listed with every other version and restores through the same path.
     */
    suspend fun snapshot(documentId: DocumentId, reason: String): OsResult<String> =
        documentVersions.snapshotManifest(documentId.value, reason)
            ?.let { OsResult.success(it) }
            ?: OsResult.failure(OsError.Failed("error_snapshot"))

    /** The page list of a scan document as the JSON a snapshot keeps: each page's id, index, file, recipe and size. */
    suspend fun manifestJson(documentId: DocumentId): String = withContext(dispatchers.io) {
        val rows = pages(documentId)
        buildJsonObject {
            put("documentId", documentId.value)
            put(
                "pages",
                buildJsonArray {
                    rows.forEach { page ->
                        add(
                            buildJsonObject {
                                put("id", page.id.value)
                                put("index", page.index)
                                put("originalPath", page.originalPath)
                                put("recipe", RecipeCodec.encode(page.recipe))
                                put("engineVersion", page.engineVersion)
                                put("renderPath", page.renderPath)
                                put("thumbPath", page.thumbPath)
                                put("width", page.width)
                                put("height", page.height)
                                put("qualityFlags", page.qualityFlags)
                                put("qualityDismissed", page.qualityDismissed)
                            },
                        )
                    }
                },
            )
        }.toString()
    }

    /**
     * Makes [manifest] the page list again: pages added since are removed, pages that were removed come back from the manifest, each
     * page's recipe is restored, and the order is the manifest's. False when the manifest cannot be read or a page change fails.
     */
    suspend fun applyManifest(documentId: DocumentId, manifest: String): Boolean {
        val wanted = catchingUnlessCancelled {
            Json.parseToJsonElement(manifest).jsonObject.getValue("pages").jsonArray.map { element ->
                val row = element.jsonObject
                Page(
                    id = PageId(row.text("id")),
                    documentId = documentId,
                    index = row.getValue("index").jsonPrimitive.int,
                    originalPath = row.text("originalPath"),
                    recipe = RecipeCodec.decode(row.text("recipe")),
                    engineVersion = row.text("engineVersion"),
                    renderPath = row["renderPath"]?.jsonPrimitive?.contentOrNull,
                    thumbPath = row["thumbPath"]?.jsonPrimitive?.contentOrNull,
                    width = row.getValue("width").jsonPrimitive.int,
                    height = row.getValue("height").jsonPrimitive.int,
                    qualityFlags = row.getValue("qualityFlags").jsonPrimitive.int,
                    qualityDismissed = row.getValue("qualityDismissed").jsonPrimitive.boolean,
                )
            }
        }.getOrNull() ?: return false
        val current = pages(documentId)
        // A page the manifest names can come back only while its picture is still on disk and its id is not a page of another
        // document now (a page moved away since): re-inserting it would bring back a page with no picture, or take the other
        // document's page. Such a page is left out of the restore; the rest of the version comes back.
        val restorable = wanted.filter { page ->
            current.any { it.id == page.id } || withContext(dispatchers.io) {
                File(page.originalPath).isFile && pages.byId(page.id.value) == null
            }
        }
        val keep = restorable.map { it.id }.toSet()
        val added = current.map { it.id }.filter { it !in keep }
        if (added.isNotEmpty() && !deletePages(added.map { PageId(it.value) }).isSuccess) return false
        val ordered = restorable.sortedBy { it.index }
        for (page in ordered) {
            val present = current.any { it.id == page.id }
            val changed = if (present) updateRecipe(page.id, page.recipe) else reinsertPage(page)
            if (!changed.isSuccess) return false
        }
        return reorderPages(documentId, ordered.map { it.id }).isSuccess
    }

    /** The version files of this repository's documents, for [documentVersions]. */
    private inner class RepositoryVersionFiles : VersionFiles {
        override fun versionFile(documentId: String, versionId: String, kind: String): File = when (kind) {
            DocumentVersions.KIND_MANIFEST -> fileStore.versionFile(DocumentId(documentId), VersionId(versionId))
            else -> fileStore.pdfVersionFile(DocumentId(documentId), VersionId(versionId))
        }

        override fun currentFile(documentId: String): File? =
            fileStore.pdfOriginal(DocumentId(documentId)).takeIf { it.isFile }

        override fun workFile(documentId: String): File = fileStore.pdfWorkFile(DocumentId(documentId))

        override suspend fun copy(documentId: String, target: File): Boolean = withContext(dispatchers.io) {
            fileStore.adoptPdf(fileStore.pdfOriginal(DocumentId(documentId)), target, keepSource = true).isSuccess
        }

        override suspend fun adopt(documentId: String, source: File, pageCount: Int): Boolean =
            replacePdfFile(DocumentId(documentId), source, pageCount).isSuccess

        override suspend fun currentManifest(documentId: String): String? =
            manifestJson(DocumentId(documentId))

        override suspend fun applyManifest(documentId: String, manifest: String): Boolean =
            this@DocumentRepository.applyManifest(DocumentId(documentId), manifest)

        override suspend fun writeText(target: File, text: String): Boolean = withContext(dispatchers.io) {
            catchingUnlessCancelled { fileStore.writeText(target, text).getOrThrow() }.isSuccess
        }

        override suspend fun readText(file: File): String? = withContext(dispatchers.io) {
            catchingUnlessCancelled { file.readText() }.getOrNull()
        }

        override suspend fun remove(path: String): Unit = withContext(dispatchers.io) {
            File(path).delete()
        }
    }

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    // ---------------------------------------------------------------- PDF documents (phase 3.5)

    /** Where a PDF tool writes its result before [replacePdfFile] adopts it; beside the document's original, so the rename stays on one volume. */
    fun pdfWorkFile(documentId: DocumentId): File = fileStore.pdfWorkFile(documentId)

    /**
     * Makes a PDF document from a tool's result at [source] (phase 3.5). The result is stored as the document's original through
     * [createPdfDocument], which the viewer also uses, so a tool and the viewer read the same file. The scratch copy is removed
     * once the library has its own.
     */
    suspend fun createToolDocument(
        title: String,
        source: File,
        pageCount: Int,
        /** The id the new document takes. A caller that may repeat the publish (a resumed recipe run) gives a derived id. */
        id: DocumentId = Ids.document(),
        /**
         * For the PDF copy of a scan that the PDF tools work on (A14-007): the scan and the version of it [source] was built from. The
         * link is written with the row, so a copy is never left unlinked to be made again on the next tap.
         */
        pdfCopyOf: PdfCopyLink? = null,
    ): OsResult<Document> =
        withContext(dispatchers.io) {
            val created = createPdfDocument(
                title = title,
                source = source,
                pageCount = pageCount,
                cover = null,
                id = id,
                pdfCopyOf = pdfCopyOf,
            )
                ?: return@withContext OsResult.failure<Document>(OsError.Failed("error_pdf_create"))
            source.delete()
            OsResult.success(created)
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

    // ---------------------------------------------------------------- PDF copies of scans (schema 29, A14-007)

    /**
     * The PDF copy the PDF tools made from [scan], or null when there is none in the library (none was made, or it is in Trash). With
     * several (a copy put back from Trash) the most recently changed one. [PdfCopy.isCurrent] says whether the scan has changed since
     * the copy was built: a current copy is reused as it is, a stale one is built again with [refreshPdfCopy].
     */
    suspend fun pdfCopyOf(scan: DocumentId): PdfCopy? = withContext(dispatchers.io) {
        val scanRow = documents.byId(scan.value) ?: return@withContext null
        val copy = documents.pdfCopiesOf(scan.value).firstOrNull() ?: return@withContext null
        // A copy made before its source time was recorded (none today) is treated as stale: building it again is safe, reusing a
        // copy of an older scan is not.
        val builtFrom = copy.pdfCopySourceAt
        PdfCopy(
            document = copy.toDomain(),
            builtFromScanAt = builtFrom?.let(Instant::fromEpochMilliseconds),
            isCurrent = builtFrom != null && scanRow.updatedAt <= builtFrom,
        )
    }

    /**
     * Writes a fresh build of a scan's PDF copy over [copy] (A14-007): [source] becomes its file, as [replacePdfFile] does, and the copy
     * is recorded as built from the scan as it was at [link]`.scanUpdatedAt`. The caller snapshots the copy first ([snapshot]) when it
     * wants the old build kept as a version, so a person's edits on the copy are never lost without a version to go back to.
     */
    suspend fun refreshPdfCopy(copy: DocumentId, source: File, pageCount: Int, link: PdfCopyLink): OsResult<Unit> =
        withContext(dispatchers.io) {
            val replaced = replacePdfFile(copy, source, pageCount)
            if (!replaced.isSuccess) return@withContext replaced
            catchingUnlessCancelled { documents.setPdfCopyOf(copy.value, link.scan.value, link.scanUpdatedAt.toEpochMilliseconds()) }
                .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_pdf_copy_link", it)) })
        }

    /** Unlinks [copy] from its scan: it stays a PDF of its own, and the tools make a new copy next time. */
    suspend fun unlinkPdfCopy(copy: DocumentId): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setPdfCopyOf(copy.value, null, null) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_pdf_copy_link", it)) })
    }

    // ---------------------------------------------------------------- export size (schema 29, A10-104)

    /**
     * Records the size of the export just built for [id], for the Files app's size column (A10-104). The next change to the document's
     * content clears it again, so a size is never shown for content that is no longer there. Never fails the export that calls it.
     */
    suspend fun setExportSize(id: DocumentId, bytes: Long) {
        withContext(dispatchers.io) {
            catchingUnlessCancelled { documents.setExportSize(id.value, bytes.takeIf { it >= 0 }) }
                .onFailure { OsLog.w(TAG, "export size not recorded: ${it.javaClass.simpleName}") }
        }
    }

    // ---------------------------------------------------------------- import duplicates (schema 29, A9-D01)

    /**
     * The library documents already imported from files with these contents (A9-D01), keyed by hash: the live documents (not in Trash,
     * not drafts) whose recorded import hash is one of [files]' hashes.
     *
     * A PDF imported before hashes were kept has none recorded. Such a PDF is hashed here, once, and only when one of [files] has its
     * exact size, so the check reads a file of the library only when it could be the same file; the hash is then stored, and the next
     * check needs no read. Runs on the IO dispatcher and streams each file.
     */
    suspend fun alreadyImported(files: List<ImportedFile>): Map<String, Document> = withContext(dispatchers.io) {
        if (files.isEmpty()) return@withContext emptyMap()
        val sizes = files.mapTo(HashSet()) { it.file.length() }
        for (id in documents.unhashedPdfImports()) {
            val file = fileStore.pdfOriginal(DocumentId(id))
            val length = file.length()
            if (length <= 0L || length !in sizes) continue
            val hash = catchingUnlessCancelled { file.sha256Hex() }.getOrNull() ?: continue
            catchingUnlessCancelled { documents.setContentHash(id, hash) }
        }
        val found = LinkedHashMap<String, Document>()
        files.map { it.sha256 }.distinct().chunked(HASH_LOOKUP_CHUNK).forEach { chunk ->
            documents.withContentHashes(chunk)
                .sortedByDescending { it.updatedAt }
                .forEach { row -> row.contentSha256?.let { hash -> found.putIfAbsent(hash, row.toDomain()) } }
        }
        found
    }

    /** Records [sha256] as the hash of the file [id] was imported from (A9-D01). */
    suspend fun setContentHash(id: DocumentId, sha256: String): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { documents.setContentHash(id.value, sha256) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_content_hash", it)) })
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Removes a new page's folder when no row names that page: what a write that failed part-way leaves behind. A page that has a row
     * keeps its files, because the row is what the person can see and a row without its picture is worse than a stray folder.
     */
    private suspend fun removeFilesOfUnlistedPage(documentId: DocumentId, pageId: PageId) {
        if (pages.byId(pageId.value) == null) fileStore.deletePage(documentId, pageId)
    }

    /** Rewrites page indices to a dense 0..n-1 sequence after a deletion. */
    private suspend fun resequence(documentId: DocumentId) {
        val remaining = pages.forDocument(documentId.value)
        val alreadyDense = remaining.withIndex().all { (position, page) -> page.pageIndex == position }
        if (!alreadyDense) pages.reorder(documentId.value, remaining.map { it.id })
    }

    /**
     * Recounts a document's pages and cover and records its size. With [sizeDelta] the size moves by that many bytes from what the
     * row holds, for a write that knows what it added; without it the folder is walked, for a change (a delete, a move) whose
     * bytes are not known here. [touch] false keeps the document's time, for a cache write that is not a change to the content.
     */
    private suspend fun refreshCounters(documentId: DocumentId, sizeDelta: Long? = null, touch: Boolean = true) {
        documents.refreshCountersWith(
            id = documentId.value,
            sizeBytes = if (sizeDelta == null) fileStore.documentSize(documentId) else null,
            sizeDelta = sizeDelta ?: 0L,
            updatedAt = if (touch) now() else null,
        )
    }
}

// ---------------------------------------------------------------- mapping

internal fun DocumentEntity.toDomain(): Document = Document(
    id = DocumentId(id),
    kind = catchingUnlessCancelled { DocumentKind.valueOf(kind) }.getOrDefault(DocumentKind.SCAN),
    title = title,
    docType = DocumentType.fromId(docType),
    typeConfidence = typeConfidence,
    pageCount = pageCount,
    sizeBytes = sizeBytes,
    pinned = pinned,
    color = color?.let { name -> catchingUnlessCancelled { DocumentColor.valueOf(name) }.getOrNull() },
    sourceMode = SourceMode.fromId(sourceMode),
    processingState = catchingUnlessCancelled { ProcessingState.valueOf(processingState) }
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
    // An empty first line is "read, and no line in it", which the card treats as none.
    firstLine = firstLine?.takeIf { it.isNotEmpty() },
    sourceApp = sourceApp,
    pdfCopyOf = pdfCopyOf?.let(::DocumentId),
    exportSizeBytes = exportSizeBytes,
)

/** Which scan a PDF copy is made from, and the scan's `updatedAt` the copy is built from (A14-007). */
data class PdfCopyLink(val scan: DocumentId, val scanUpdatedAt: Instant)

/**
 * A scan's PDF copy, as [DocumentRepository.pdfCopyOf] finds it: the copy, the version of the scan it was built from, and whether the
 * scan is unchanged since (then the copy is reused as it is).
 */
data class PdfCopy(val document: Document, val builtFromScanAt: Instant?, val isCurrent: Boolean)

/** A file about to be imported, as the duplicate check needs it: its SHA-256 (lower-case hex) and the staged copy (A9-D01). */
data class ImportedFile(val sha256: String, val file: File)

/** How many hashes one duplicate lookup binds; well under SQLite's limit on bound values. */
private const val HASH_LOOKUP_CHUNK = 400

/** The most ids [DocumentRepository.liveMatching] binds into one statement; well under SQLite's bound-value limit. */
private const val MAX_BOUND_IDS = 900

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

/** A thumbnail's content checksum is written in hexadecimal in its file name. */
private const val HEX_RADIX = 16

/** The search index row that stands for a whole PDF document (see [DocumentRepository.indexPdfTitles]): not a page id. */
fun pdfIndexId(id: DocumentId): String = "$PDF_INDEX_PREFIX${id.value}"

/** True when a search hit's page id is one of a PDF document's rows (its title row or a page's text) rather than a scan's page. */
fun isPdfIndexId(pageId: String): Boolean = pageId.startsWith(PDF_INDEX_PREFIX)

/**
 * The search row of page [index] (from 0) of PDF document [id] (A9-D02): page 1 is the document's title row, [pdfIndexId], so a PDF
 * keeps one row for its name whatever its pages hold; a later page is `pdf:<id>#<index>`.
 */
fun pdfPageIndexId(id: DocumentId, index: Int): String = if (index <= 0) pdfIndexId(id) else "${pdfIndexId(id)}$PDF_PAGE_MARK$index"

/** The PDF document a [isPdfIndexId] row belongs to. */
fun pdfIndexDocument(pageId: String): DocumentId = DocumentId(pageId.removePrefix(PDF_INDEX_PREFIX).substringBefore(PDF_PAGE_MARK))

/** The page (from 0) a [isPdfIndexId] row holds: 0 for the title row, which holds page 1. */
fun pdfIndexPage(pageId: String): Int = pageId.substringAfter(PDF_PAGE_MARK, "0").toIntOrNull()?.coerceAtLeast(0) ?: 0

private const val PDF_INDEX_PREFIX = "pdf:"

/** Between a PDF's id and a page's index in a page row's id; not a character a document id holds. */
private const val PDF_PAGE_MARK = '#'

/** The file beside a PDF document's original that records what its text index holds (A9-D02). */
private const val PDF_TEXT_MARK = "text-index.txt"

private const val TAG = "DocumentRepository"

/** How long a page folder with no row is left alone by the sweep: a capture writes its file a moment before its row. */
private const val ORPHAN_PAGE_GRACE_MILLIS = 10L * 60 * 1000
