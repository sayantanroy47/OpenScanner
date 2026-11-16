// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.database.BarcodeScanDao
import app.openscanner.core.database.BarcodeScanEntity
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.DocumentFieldsDao
import app.openscanner.core.database.DocumentFieldsEntity
import app.openscanner.core.database.DocumentLabelRow
import app.openscanner.core.database.DocumentTagEntity
import app.openscanner.core.database.DocumentTypeCountRow
import app.openscanner.core.database.EgressEntryDao
import app.openscanner.core.database.EgressEntryEntity
import app.openscanner.core.database.ExportPresetDao
import app.openscanner.core.database.ExportPresetEntity
import app.openscanner.core.database.ExtractedFieldDao
import app.openscanner.core.database.ExtractedFieldEntity
import app.openscanner.core.database.FolderDao
import app.openscanner.core.database.FolderEntity
import app.openscanner.core.database.FolderRow
import app.openscanner.core.database.LibraryStampRow
import app.openscanner.core.database.MonthCountRow
import app.openscanner.core.database.OcrResultDao
import app.openscanner.core.database.OcrResultEntity
import app.openscanner.core.database.PageDao
import app.openscanner.core.database.PageEntity
import app.openscanner.core.database.PageOcrTextRow
import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.database.TagDao
import app.openscanner.core.database.TagEntity
import app.openscanner.core.database.TagRow
import app.openscanner.core.database.UnindexedRow
import app.openscanner.core.database.VersionDao
import app.openscanner.core.database.VersionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * The document, page and version tables in memory, with no SQLite (M1 plan 1.1-24).
 *
 * ## Why this exists rather than a real database
 *
 * Before this, every test that wanted a [app.openscanner.core.data.document.DocumentRepository] had one
 * option: run on a device. `sqlite-bundled` ships no host-JVM native library, so under Robolectric
 * opening the database fails with `UnsatisfiedLinkError: no sqliteJni in java.library.path` — a fact
 * 1.1-15 confirmed twice, once from a failure and once from the artifact itself. A device is the right
 * answer for a test about **SQL or migrations**, which is why the 1.1-13 lane exists. It is the wrong
 * answer for a test about what the layers *above* SQLite decide, and those could not be written at all
 * until this existed.
 *
 * ## What it is and is not
 *
 * It keeps the rows rather than recording calls, because the repository above it makes decisions —
 * "delete the pages, resequence the survivors, then put the removed page back at its old index" — and a
 * call recorder would happily confirm a sequence the real schema rejects. So it enforces the two
 * constraints `Entities.kt` declares:
 *
 * - `page` carries a unique `(documentId, pageIndex)` index, so an upsert or a `setIndex` that would
 *   collide **throws**. This is the constraint that matters: the obvious way to restore a deleted page
 *   is a single upsert at its old index, which collides the moment any later page survived, and on a
 *   device it surfaces as a bare `SQLiteConstraintException` from somewhere else entirely.
 * - `page`'s foreign key to `document` is `onDelete = CASCADE`, so deleting a document deletes its pages.
 *
 * It does **not** model query ordering as a contract and does not model transactions. The SQL statements
 * themselves — including `allIdsIncludingTrashed`, which was a data-loss bug — are the device lane's
 * business, and a fake asserting them would only be asserting itself.
 *
 * ## Why three DAOs rather than one class
 *
 * `DocumentDao` and `PageDao` both declare `delete(id: String)` and `observeById(id: String)` with
 * different return types, and `PageDao` and `VersionDao` both declare `forDocument(String)`. **Kotlin
 * cannot express a class that implements both** — it reports `CONFLICTING_OVERLOADS` and, less
 * helpfully, `Return type … is not a subtype of …`. So this is one fixture with one set of tables and
 * three faces, which is also the honest shape: `DocumentRepository` takes three DAOs, and a test wires
 * up `documents`, `pages` and `versions` just as production does.
 *
 * ## The one rule for using it
 *
 * Every write calls [publish], this fake's stand-in for Room's invalidation tracker — without it the
 * `observe…` flows would never re-emit and a test could assert on a stale list. Seeding goes through
 * [seedDocument] and [seedPage] rather than the repository, because a test's arrange step should not
 * have to exercise the code under test, and `DocumentRepository.create` creates a directory on disk as
 * a side effect.
 */
class FakeDocumentStore {
    private val documentRows = LinkedHashMap<String, DocumentEntity>()
    private val pageRows = LinkedHashMap<String, PageEntity>()
    private val versionEntities = LinkedHashMap<String, VersionEntity>()
    private val barcodeScanRows = LinkedHashMap<String, BarcodeScanEntity>()
    private val searchRows = ArrayList<IndexedRow>()
    private val egressRows = ArrayList<EgressEntryEntity>()
    private val ocrRows = LinkedHashMap<String, OcrResultEntity>()
    private val presetRows = LinkedHashMap<String, ExportPresetEntity>()
    private val presetsFlow = MutableStateFlow<List<ExportPresetEntity>>(emptyList())

    private companion object {
        const val EXCERPT = 96
    }

    private data class IndexedRow(val pageId: String, val documentId: String, val text: String, val title: String)
    private val barcodeScansFlow = MutableStateFlow<List<BarcodeScanEntity>>(emptyList())

    private val documentsFlow = MutableStateFlow<List<DocumentEntity>>(emptyList())
    private val pagesFlow = MutableStateFlow<List<PageEntity>>(emptyList())

    /** The `document` table. */
    val documents: DocumentDao = FakeDocumentDao()

    /** The `page` table. */
    val pages: PageDao = FakePageDao()

    /** The `version` table. */
    val versions: VersionDao = FakeVersionDao()

    /** The search index: the rows `OcrStore` and `DocumentRepository` write, readable by a test. */
    val search: SearchDao = FakeSearchDao()

    /** The `ocr_result` table. */
    val ocrResults: OcrResultDao = FakeOcrResultDao()

    /** The rows of the fake search index, as `(pageId, documentId, text, title)`, in insertion order. */
    val indexedRows: List<List<String>> get() = searchRows.map { listOf(it.pageId, it.documentId, it.text, it.title) }

    /** The `barcode_scan` table. */
    val barcodeScans: BarcodeScanDao = FakeBarcodeScanDao()

    /** The `export_preset` table. */
    val exportPresets: ExportPresetDao = FakeExportPresetDao()

    /** The `document_fields` table. */
    val documentFields: DocumentFieldsDao = FakeDocumentFieldsDao()

    /** The `extracted_field` table (M1 2.3-02). */
    val extractedFields: ExtractedFieldDao = FakeExtractedFieldDao()

    private val extractedRows = mutableMapOf<String, MutableList<ExtractedFieldEntity>>()
    private val extractedFlow = MutableStateFlow<Map<String, List<ExtractedFieldEntity>>>(emptyMap())

    /** The `egress_entry` table. */
    val egressEntries: EgressEntryDao = FakeEgressEntryDao()

    // ---------------------------------------------------------------- seeding and inspection

    /** Puts a document row in without going through the repository. */
    fun seedDocument(document: DocumentEntity): FakeDocumentStore = apply {
        documentRows[document.id] = document
        publish()
    }

    /** Puts a page row in directly. [PageEntity.pageIndex] must be free within its document. */
    fun seedPage(page: PageEntity): FakeDocumentStore = apply {
        requireFreeIndex(page.documentId, page.pageIndex, exceptId = null)
        pageRows[page.id] = page
        publish()
    }

    /** One document's pages in index order, for an assertion about what survived an operation. */
    fun pagesOf(documentId: String): List<PageEntity> =
        pageRows.values.filter { it.documentId == documentId }.sortedBy { it.pageIndex }

    /** One document's row, for an assertion about what was written. */
    fun documentRow(id: String): DocumentEntity? = documentRows[id]

    /** Every version row, for an assertion about the snapshot taken before a destructive action. */
    fun versionRows(): List<VersionEntity> = versionEntities.values.toList()

    // ---------------------------------------------------------------- failure injection

    /**
     * The writes [failOn] can make fail. Each name is the DAO method it stands for, so a test reads as the call it breaks.
     */
    enum class FakeWrite { SET_DRAFT, SET_TRASHED, DELETE_DOCUMENT, UPSERT_PAGE, SET_PAGE_INDEX, DELETE_PAGE }

    private val failingWrites = mutableSetOf<FakeWrite>()

    /**
     * Makes [writes] throw from now on, the way a full disk or a locked database refuses a write: the call throws and the row is
     * left as it was. A test uses this to reach the error path a caller takes when a write it needs is refused (an undo that
     * cannot put a page back, a trash that did not happen). [clearFailures] lets the writes succeed again.
     */
    fun failOn(vararg writes: FakeWrite): FakeDocumentStore = apply { failingWrites += writes }

    /** Lets every write succeed again. */
    fun clearFailures(): FakeDocumentStore = apply { failingWrites.clear() }

    private fun checkWrite(write: FakeWrite) {
        check(write !in failingWrites) {
            "$write was refused. The fake was told to fail it (failOn), as a full disk or a locked database would refuse it."
        }
    }

    // ---------------------------------------------------------------- shared internals

    /**
     * The unique `(documentId, pageIndex)` index from `Entities.kt`.
     *
     * [exceptId] is the row being moved, which must not conflict with itself.
     */
    private fun requireFreeIndex(documentId: String, index: Int, exceptId: String?) {
        val clash = pageRows.values.firstOrNull {
            it.documentId == documentId && it.pageIndex == index && it.id != exceptId
        }
        check(clash == null) {
            "Page index $index in document '$documentId' is already held by page '${clash?.id}'. The " +
                "real schema has a unique (documentId, pageIndex) index, so this write would fail with " +
                "a SQLiteConstraintException. A move or an undo has to make room first."
        }
    }

    private fun publish() {
        documentsFlow.update { documentRows.values.toList() }
        pagesFlow.update { pageRows.values.toList() }
        revision.update { it + 1 }
    }

    // ---------------------------------------------------------------- organising tables (M2 2.1)

    private val folderRows = LinkedHashMap<String, FolderEntity>()
    private val tagRows = LinkedHashMap<String, TagEntity>()
    private val linkRows = LinkedHashMap<Pair<String, String>, DocumentTagEntity>()

    /** Bumped by every write, so the organising flows (which read several tables) re-emit when any of them changes. */
    private val revision = MutableStateFlow(0)

    /** The `folder` table. */
    val folders: FolderDao = FakeFolderDao()

    /** The `tag` and `document_tag` tables. */
    val tags: TagDao = FakeTagDao()

    /** The library's rows, as the SQL in `DocumentDao.observeLibrary*` selects them: live, not a draft, pinned or not. */
    private fun libraryRows(
        scopeAll: Boolean,
        folderId: String?,
        tagId: String?,
        color: String?,
        docType: String?,
        ocrStatus: String?,
        pinned: Boolean,
    ): List<DocumentEntity> = documentRows.values.filter { d ->
        d.trashedAt == null && !d.isDraft && d.pinned == pinned &&
            (scopeAll || d.folderId == folderId) &&
            (tagId == null || linkRows.containsKey(d.id to tagId)) &&
            (color == null || d.color == color) &&
            (docType == null || d.docType == docType) &&
            ocrMatches(d, ocrStatus)
    }

    /**
     * The OCR filter, as `LibraryFilterSql` states it: DONE when every page has an OCR record, PENDING when not and the pipeline
     * is queued or working, NONE when not and nothing is reading the document. A document with no pages is never DONE.
     */
    private fun ocrMatches(document: DocumentEntity, status: String?): Boolean {
        if (status == null) return true
        val pages = pageRows.values.filter { it.documentId == document.id }
        val done = pages.isNotEmpty() && pages.all { ocrRows.containsKey(it.id) }
        val busy = document.processingState == "QUEUED" || document.processingState == "PROCESSING"
        return when (status) {
            "DONE" -> done
            "PENDING" -> !done && busy
            "NONE" -> !done && !busy
            else -> true
        }
    }

    /**
     * The `ORDER BY` of `LibraryOrder.CLAUSE`: the key and its direction, then the newest change, then the id.
     *
     * Names compare by the stored sort key, then the title, as the real statement does (schema 29). The fake sorts in memory, which is
     * fine for the sizes a host test uses; the cost of the real statement is measured on the device.
     */
    private fun libraryOrder(sortKey: String, descending: Boolean): Comparator<DocumentEntity> {
        val primary: Comparator<DocumentEntity> = when (sortKey) {
            "NAME" -> compareBy<DocumentEntity> { it.sortTitle }.thenBy { it.title }
            "CREATED" -> compareBy { it.createdAt }
            "SIZE" -> compareBy { it.sizeBytes }
            "PAGES" -> compareBy { it.pageCount }
            else -> compareBy { it.updatedAt }
        }
        val ordered = if (descending) primary.reversed() else primary
        return ordered.thenByDescending { it.updatedAt }.thenBy { it.id }
    }

    /** The live documents directly in a folder, as the folder tile's count reads them. */
    private fun liveCount(folderId: String): Int =
        documentRows.values.count { it.trashedAt == null && !it.isDraft && it.folderId == folderId }

    private fun folderRow(row: FolderEntity): FolderRow = FolderRow(
        id = row.id,
        parentId = row.parentId,
        name = row.name,
        color = row.color,
        createdAt = row.createdAt,
        updatedAt = row.updatedAt,
        documentCount = liveCount(row.id),
    )

    private fun tagRow(row: TagEntity): TagRow = TagRow(
        id = row.id,
        name = row.name,
        documentCount = linkRows.keys.count { (document, tag) ->
            tag == row.id && documentRows[document]?.let { it.trashedAt == null && !it.isDraft } == true
        },
    )

    /** Removes a document's tag links, as the cascading foreign key does when the document goes. */
    private fun cascadeDocument(id: String) {
        linkRows.keys.removeAll { it.first == id }
    }

    /**
     * `ORDER BY pinned DESC, updatedAt DESC`, from `DocumentDao.observeRecent`.
     *
     * The library's ordering is the one query whose result a test reads as a list rather than looking
     * one row up, so it is the one piece of ordering worth reproducing.
     */
    private val libraryOrder: Comparator<DocumentEntity> =
        compareByDescending<DocumentEntity> { it.pinned }.thenByDescending { it.updatedAt }

    private inner class FakeDocumentDao : DocumentDao {
        override fun observeLive(): Flow<List<DocumentEntity>> = documentsFlow.map { all ->
            all.filter { it.trashedAt == null && !it.isDraft }.sortedWith(libraryOrder)
        }

        override fun observeRecent(limit: Int): Flow<List<DocumentEntity>> = documentsFlow.map { all ->
            all.filter { it.trashedAt == null && !it.isDraft }.sortedWith(libraryOrder).take(limit)
        }

        override fun observeTrash(): Flow<List<DocumentEntity>> = documentsFlow.map { all ->
            all.filter { it.trashedAt != null }.sortedByDescending { it.trashedAt }
        }

        override fun observeDrafts(): Flow<List<DocumentEntity>> = documentsFlow.map { all ->
            all.filter { it.isDraft && it.trashedAt == null }.sortedByDescending { it.updatedAt }
        }

        override fun observeTrashedDraftIds(): Flow<List<String>> = documentsFlow.map { all ->
            all.filter { it.isDraft && it.trashedAt != null }.map { it.id }
        }

        override fun observeById(id: String): Flow<DocumentEntity?> = documentsFlow.map { all ->
            all.firstOrNull { it.id == id }
        }

        override fun observeNewestCameraScan(): Flow<DocumentEntity?> = documentsFlow.map { all ->
            all.filter { it.trashedAt == null && !it.isDraft && it.kind == "SCAN" && it.sourceMode != "import" }
                .maxByOrNull { it.updatedAt }
        }

        override fun observeLiveCount(): Flow<Int> = observeLive().map { it.size }

        override fun observeTrashedCount(): Flow<Int> = documentsFlow.map { all ->
            all.count { it.trashedAt != null && it.pageCount > 0 }
        }

        // The desk's first line and type counts (Milestone R, R.5). This fake keeps no page text, so no document needs a
        // first line read from it; a test that wants one sets it with [setFirstLine].
        override suspend fun setFirstLine(id: String, firstLine: String) {
            val row = documentRows[id] ?: return
            documentRows[id] = row.copy(firstLine = firstLine)
            publish()
        }

        override suspend fun pageTexts(documentId: String): List<String> = emptyList()

        override suspend fun pageTextsFrom(documentId: String, limit: Int, offset: Int): List<PageOcrTextRow> = emptyList()

        override suspend fun idsNeedingFirstLine(limit: Int): List<String> = emptyList()

        override fun observeTypeCounts(): Flow<List<DocumentTypeCountRow>> = documentsFlow.map { all ->
            all.filter { it.trashedAt == null && !it.isDraft }
                .groupingBy { it.docType }
                .eachCount()
                .map { (type, count) -> DocumentTypeCountRow(docType = type, count = count) }
        }

        override suspend fun countLive(): Int = documentsFlow.value.count { it.trashedAt == null && !it.isDraft }

        // The search's narrow reads (X7-019), with the SQL's live rule.
        override suspend fun liveIds(): List<String> =
            documentsFlow.value.filter { it.trashedAt == null && !it.isDraft }.map { it.id }

        override suspend fun liveByIds(ids: List<String>): List<DocumentEntity> =
            documentsFlow.value.filter { it.id in ids && it.trashedAt == null && !it.isDraft }

        override suspend fun countDrafts(): Int = documentsFlow.value.count { it.isDraft }

        override suspend fun countTrashed(): Int = documentsFlow.value.count { it.trashedAt != null }

        override fun observeTotalBytes(): Flow<Long> = documentsFlow.map { all -> all.sumOf { it.sizeBytes } }

        override suspend fun byId(id: String): DocumentEntity? = documentRows[id]

        override suspend fun latestDraft(): DocumentEntity? =
            documentRows.values.filter { it.isDraft && it.trashedAt == null }.maxByOrNull { it.updatedAt }

        /** `trashedAt < cutoff` in SQL, so a document trashed exactly at the cutoff is **not** expired. */
        override suspend fun trashedBefore(cutoff: Long): List<DocumentEntity> =
            documentRows.values.filter { row ->
                // The local is required: `trashedAt` is a public property declared in another module, so
                // Kotlin will not smart-cast it across the `!= null` check.
                val trashedAt = row.trashedAt
                trashedAt != null && trashedAt < cutoff
            }

        override suspend fun upsert(document: DocumentEntity) {
            documentRows[document.id] = document
            publish()
        }

        override suspend fun insert(document: DocumentEntity) {
            check(documentRows.putIfAbsent(document.id, document) == null) {
                "A document with id '${document.id}' already exists. The real table's primary key " +
                    "rejects this insert, and a fake that allowed it would hide the mistake."
            }
            publish()
        }

        override suspend fun update(document: DocumentEntity) {
            check(documentRows.containsKey(document.id)) {
                "No document with id '${document.id}' to update. A fake that inserted it here would " +
                    "hide a repository writing an update for a row that does not exist."
            }
            documentRows[document.id] = document
            publish()
        }

        override suspend fun rename(id: String, title: String, sortTitle: String, updatedAt: Long) {
            documentRows[id]?.let { documentRows[id] = it.copy(title = title, updatedAt = updatedAt, titleLocked = true).keyed(sortTitle) }
            publish()
        }

        override suspend fun renameAutomatically(id: String, title: String, sortTitle: String, updatedAt: Long): Int {
            val current = documentRows[id]?.takeIf { !it.titleLocked } ?: return 0
            documentRows[id] = current.copy(title = title, updatedAt = updatedAt).keyed(sortTitle)
            publish()
            return 1
        }

        override suspend fun liveTitlesExcept(id: String): List<String> =
            documentRows.values.filter { it.id != id && it.trashedAt == null }.map { it.title }

        override suspend fun setTrashed(id: String, trashedAt: Long?, updatedAt: Long) {
            checkWrite(FakeWrite.SET_TRASHED)
            documentRows[id]?.let { documentRows[id] = it.copy(trashedAt = trashedAt, updatedAt = updatedAt) }
            publish()
        }

        override suspend fun setProcessingState(id: String, state: String, updatedAt: Long) {
            documentRows[id]?.let {
                documentRows[id] = it.copy(processingState = state, updatedAt = updatedAt)
            }
            publish()
        }

        override suspend fun setDraft(id: String, isDraft: Boolean, updatedAt: Long) {
            checkWrite(FakeWrite.SET_DRAFT)
            documentRows[id]?.let { documentRows[id] = it.copy(isDraft = isDraft, updatedAt = updatedAt) }
            publish()
        }

        /**
         * The correlated subquery from the real statement: `pageCount` is **counted**, not stored as
         * handed in. A fake that kept the passed value would let a repository send a stale count and
         * still pass, which is the half of this statement that is easy to get wrong.
         */
        override suspend fun refreshCounters(id: String, sizeBytes: Long, updatedAt: Long) {
            val counted = pageRows.values.count { it.documentId == id }
            val cover = pageRows.values.filter { it.documentId == id }.minByOrNull { it.pageIndex }?.thumbPath
            documentRows[id]?.let {
                // A PDF document has no page rows: its count and cover are the ones it was imported with.
                val pdf = it.kind == "PDF"
                documentRows[id] = it.copy(
                    pageCount = if (pdf) it.pageCount else counted,
                    sizeBytes = sizeBytes,
                    coverThumb = if (pdf) it.coverThumb else cover,
                    // A change that moves the time clears the last export's size, as the real statement does (schema 29).
                    exportSizeBytes = if (it.updatedAt == updatedAt) it.exportSizeBytes else null,
                    updatedAt = updatedAt,
                )
            }
            publish()
        }

        override suspend fun setPdfDetails(id: String, pageCount: Int, sizeBytes: Long, coverThumb: String?, updatedAt: Long) {
            documentRows[id]?.let {
                documentRows[id] = it.copy(
                    pageCount = pageCount,
                    sizeBytes = sizeBytes,
                    coverThumb = coverThumb,
                    exportSizeBytes = null,
                    updatedAt = updatedAt,
                )
            }
            publish()
        }

        override suspend fun setCreatedAt(id: String, createdAt: Long) {
            documentRows[id]?.let { documentRows[id] = it.copy(createdAt = createdAt) }
            publish()
        }

        override suspend fun setPdfCounts(id: String, pageCount: Int, sizeBytes: Long, updatedAt: Long) {
            documentRows[id]?.let {
                documentRows[id] = it.copy(pageCount = pageCount, sizeBytes = sizeBytes, exportSizeBytes = null, updatedAt = updatedAt)
            }
            publish()
        }

        override suspend fun pdfCopiesOf(scanId: String): List<DocumentEntity> = documentRows.values
            .filter { it.pdfCopyOf == scanId && it.trashedAt == null && !it.isDraft }
            .sortedWith(compareByDescending<DocumentEntity> { it.updatedAt }.thenBy { it.id })

        override suspend fun setPdfCopyOf(id: String, scanId: String?, sourceAt: Long?) {
            check(scanId == null || documentRows.containsKey(scanId)) { "No document '$scanId': the real foreign key refuses the link." }
            documentRows[id]?.let { documentRows[id] = it.copy(pdfCopyOf = scanId, pdfCopySourceAt = sourceAt) }
            publish()
        }

        override suspend fun withContentHashes(hashes: List<String>): List<DocumentEntity> =
            documentRows.values.filter { it.contentSha256 in hashes && it.trashedAt == null && !it.isDraft }

        override suspend fun setContentHash(id: String, sha256: String) {
            documentRows[id]?.let { documentRows[id] = it.copy(contentSha256 = sha256) }
            publish()
        }

        override suspend fun unhashedPdfImports(): List<String> = documentRows.values
            .filter { it.kind == "PDF" && it.sourceMode == "import" && it.contentSha256 == null && it.trashedAt == null && !it.isDraft }
            .map { it.id }

        override suspend fun setExportSize(id: String, bytes: Long?) {
            documentRows[id]?.let { documentRows[id] = it.copy(exportSizeBytes = bytes) }
            publish()
        }

        /**
         * The real foreign keys: `onDelete = CASCADE` takes a document's pages with it, and `pdfCopyOf` is SET NULL, so a PDF copy of
         * the document stays, unlinked (schema 29).
         */
        override suspend fun delete(id: String) {
            checkWrite(FakeWrite.DELETE_DOCUMENT)
            documentRows.remove(id)
            documentRows.values.filter { it.pdfCopyOf == id }.forEach { copy ->
                documentRows[copy.id] = copy.copy(pdfCopyOf = null)
            }
            pageRows.entries.removeIf { it.value.documentId == id }
            cascadeDocument(id)
            publish()
        }

        override suspend fun allIdsIncludingTrashed(): List<String> = documentRows.keys.toList()

        override fun observeLibraryPinned(
            scopeAll: Boolean,
            folderId: String?,
            tagId: String?,
            color: String?,
            docType: String?,
            ocrStatus: String?,
            sortKey: String,
            descending: Boolean,
        ): Flow<List<DocumentEntity>> = revision.map {
            libraryRows(scopeAll, folderId, tagId, color, docType, ocrStatus, pinned = true)
                .sortedWith(libraryOrder(sortKey, descending))
        }

        override fun observeLibraryWindow(
            scopeAll: Boolean,
            folderId: String?,
            tagId: String?,
            color: String?,
            docType: String?,
            ocrStatus: String?,
            sortKey: String,
            descending: Boolean,
            limit: Int,
            offset: Int,
        ): Flow<List<DocumentEntity>> = revision.map {
            libraryRows(scopeAll, folderId, tagId, color, docType, ocrStatus, pinned = false)
                .sortedWith(libraryOrder(sortKey, descending))
                .drop(offset)
                .take(limit)
        }

        override fun observeLibraryCount(
            scopeAll: Boolean,
            folderId: String?,
            tagId: String?,
            color: String?,
            docType: String?,
            ocrStatus: String?,
        ): Flow<Int> = revision.map {
            libraryRows(scopeAll, folderId, tagId, color, docType, ocrStatus, pinned = false).size
        }

        override fun observeLibraryPinnedAnyOcr(
            scopeAll: Boolean,
            folderId: String?,
            tagId: String?,
            color: String?,
            docType: String?,
            sortKey: String,
            descending: Boolean,
        ): Flow<List<DocumentEntity>> =
            observeLibraryPinned(scopeAll, folderId, tagId, color, docType, null, sortKey, descending)

        override fun observeLibraryWindowAnyOcr(
            scopeAll: Boolean,
            folderId: String?,
            tagId: String?,
            color: String?,
            docType: String?,
            sortKey: String,
            descending: Boolean,
            limit: Int,
            offset: Int,
        ): Flow<List<DocumentEntity>> =
            observeLibraryWindow(scopeAll, folderId, tagId, color, docType, null, sortKey, descending, limit, offset)

        override fun observeLibraryCountAnyOcr(
            scopeAll: Boolean,
            folderId: String?,
            tagId: String?,
            color: String?,
            docType: String?,
        ): Flow<Int> = observeLibraryCount(scopeAll, folderId, tagId, color, docType, null)

        override suspend fun labelsOf(ids: List<String>): List<DocumentLabelRow> = ids.mapNotNull { id ->
            documentRows[id]?.let { DocumentLabelRow(it.id, it.folderId, it.color, it.pinned) }
        }

        /** Organising does not touch `updatedAt`; the real statement sets only `folderId`. */
        override suspend fun setFolder(ids: List<String>, folderId: String?) {
            ids.forEach { id -> documentRows[id]?.let { documentRows[id] = it.copy(folderId = folderId) } }
            publish()
        }

        override suspend fun clearFolder(folderId: String) {
            documentRows.replaceAll { _, row -> if (row.folderId == folderId) row.copy(folderId = null) else row }
            publish()
        }

        override suspend fun idsInFolders(folderIds: List<String>): List<String> =
            documentRows.values.filter { it.folderId in folderIds }.map { it.id }

        override suspend fun liveIdsInFolders(folderIds: List<String>): List<String> =
            documentRows.values.filter { it.folderId in folderIds && it.trashedAt == null && !it.isDraft }.map { it.id }

        override suspend fun setPinnedAll(ids: List<String>, pinned: Boolean) {
            ids.forEach { id -> documentRows[id]?.let { documentRows[id] = it.copy(pinned = pinned) } }
            publish()
        }

        override suspend fun setColorAll(ids: List<String>, color: String?) {
            ids.forEach { id -> documentRows[id]?.let { documentRows[id] = it.copy(color = color) } }
            publish()
        }

        // One column each, as the real statements are: the copy read by the caller is not written back whole.
        override suspend fun setPinned(id: String, pinned: Boolean) {
            documentRows[id]?.let { documentRows[id] = it.copy(pinned = pinned) }
            publish()
        }

        override suspend fun setColor(id: String, color: String?) {
            documentRows[id]?.let { documentRows[id] = it.copy(color = color) }
            publish()
        }

        override suspend fun setLabels(id: String, asn: Long?, barcode: String?, barcodeFormat: String?, updatedAt: Long) {
            documentRows[id]?.let {
                documentRows[id] = it.copy(asn = asn, barcode = barcode, barcodeFormat = barcodeFormat, updatedAt = updatedAt)
            }
            publish()
        }

        override suspend fun setDocumentType(id: String, docType: String, confidence: Float?, updatedAt: Long) {
            documentRows[id]?.let {
                documentRows[id] = it.copy(docType = docType, typeConfidence = confidence, updatedAt = updatedAt)
            }
            publish()
        }

        override suspend fun setSourceMode(id: String, sourceMode: String, updatedAt: Long) {
            documentRows[id]?.let { documentRows[id] = it.copy(sourceMode = sourceMode, updatedAt = updatedAt) }
            publish()
        }

        override suspend fun idsMatching(filterFolder: Boolean, folderIds: List<String>, tagId: String?): List<String> =
            documentRows.values.filter { d ->
                (!filterFolder || d.folderId in folderIds) && (tagId == null || linkRows.containsKey(d.id to tagId))
            }.map { it.id }

        /** The text-free filters of `liveMatching`, as its SQL states them: the creation time's end is exclusive. */
        private fun liveMatchingRows(
            scoped: Boolean,
            scopeIds: List<String>,
            filterFolder: Boolean,
            folderIds: List<String>,
            tagId: String?,
            docType: String?,
            pinnedOnly: Boolean,
            fromMillis: Long?,
            untilMillis: Long?,
        ): List<DocumentEntity> = documentRows.values.filter { d ->
            d.trashedAt == null && !d.isDraft &&
                (!scoped || d.id in scopeIds) &&
                (!filterFolder || d.folderId in folderIds) &&
                (tagId == null || linkRows.containsKey(d.id to tagId)) &&
                (docType == null || d.docType == docType) &&
                (!pinnedOnly || d.pinned) &&
                (fromMillis == null || d.createdAt >= fromMillis) &&
                (untilMillis == null || d.createdAt < untilMillis)
        }.sortedWith(libraryOrder)

        override suspend fun liveMatching(
            scoped: Boolean,
            scopeIds: List<String>,
            filterFolder: Boolean,
            folderIds: List<String>,
            tagId: String?,
            docType: String?,
            pinnedOnly: Boolean,
            fromMillis: Long?,
            untilMillis: Long?,
            limit: Int,
        ): List<DocumentEntity> =
            liveMatchingRows(scoped, scopeIds, filterFolder, folderIds, tagId, docType, pinnedOnly, fromMillis, untilMillis).take(limit)

        override suspend fun countLiveMatching(
            scoped: Boolean,
            scopeIds: List<String>,
            filterFolder: Boolean,
            folderIds: List<String>,
            tagId: String?,
            docType: String?,
            pinnedOnly: Boolean,
            fromMillis: Long?,
            untilMillis: Long?,
        ): Int = liveMatchingRows(scoped, scopeIds, filterFolder, folderIds, tagId, docType, pinnedOnly, fromMillis, untilMillis).size

        override fun observeLibraryStamp(): Flow<LibraryStampRow> = documentsFlow.map { all ->
            val live = all.filter { it.trashedAt == null && !it.isDraft }
            LibraryStampRow(count = live.size, latest = live.maxOfOrNull { it.updatedAt } ?: 0L)
        }

        /** Months in the JVM's default zone, which a host test treats as the device's. */
        override fun observeCountByMonth(): Flow<List<MonthCountRow>> = documentsFlow.map { all ->
            val zone = java.time.ZoneId.systemDefault()
            all.filter { it.trashedAt == null && !it.isDraft }
                .groupingBy {
                    java.time.Instant.ofEpochMilli(it.createdAt).atZone(zone).let { t -> "%04d-%02d".format(t.year, t.monthValue) }
                }
                .eachCount()
                .map { (month, count) -> MonthCountRow(month = month, count = count) }
                .sortedByDescending { it.month }
        }
    }

    private inner class FakeFolderDao : FolderDao {
        private fun sorted(rows: Collection<FolderEntity>): List<FolderRow> = rows
            .sortedWith(compareBy<FolderEntity> { it.sortKey }.thenBy { it.name }.thenBy { it.id })
            .map(::folderRow)

        override fun observeChildren(parentId: String?): Flow<List<FolderRow>> = revision.map {
            sorted(folderRows.values.filter { it.parentId == parentId })
        }

        override fun observeAll(): Flow<List<FolderRow>> = revision.map { sorted(folderRows.values) }

        override suspend fun byId(id: String): FolderEntity? = folderRows[id]

        override suspend fun children(parentId: String?): List<FolderEntity> =
            folderRows.values.filter { it.parentId == parentId }

        override suspend fun all(): List<FolderEntity> = folderRows.values.toList()

        override suspend fun insert(folder: FolderEntity) {
            check(folderRows.putIfAbsent(folder.id, folder) == null) {
                "A folder with id '${folder.id}' already exists. The real primary key rejects this insert."
            }
            publish()
        }

        override suspend fun update(folder: FolderEntity) {
            check(folderRows.containsKey(folder.id)) { "No folder with id '${folder.id}' to update." }
            folderRows[folder.id] = folder
            publish()
        }

        override suspend fun setParent(id: String, parentId: String?) {
            folderRows[id]?.let { folderRows[id] = it.copy(parentId = parentId) }
            publish()
        }

        override suspend fun rename(id: String, name: String, sortKey: String, now: Long): Int {
            val row = folderRows[id] ?: return 0
            folderRows[id] = row.copy(name = name, updatedAt = now).apply { this.sortKey = sortKey }
            publish()
            return 1
        }

        override suspend fun setColor(id: String, color: String?, now: Long): Int {
            val row = folderRows[id] ?: return 0
            folderRows[id] = row.copy(color = color, updatedAt = now).apply { this.sortKey = row.sortKey }
            publish()
            return 1
        }

        /** The real foreign key is `ON DELETE CASCADE`, so a folder's subfolders go with it, recursively. */
        override suspend fun delete(id: String) {
            folderRows.remove(id)
            folderRows.values.filter { it.parentId == id }.map { it.id }.forEach { delete(it) }
            publish()
        }

        override suspend fun count(): Int = folderRows.size
    }

    private inner class FakeTagDao : TagDao {
        private fun sortedTags(rows: Collection<TagEntity>): List<TagRow> = rows
            .sortedWith(compareBy<TagEntity> { it.sortKey }.thenBy { it.name }.thenBy { it.id })
            .map(::tagRow)

        override fun observeAll(): Flow<List<TagRow>> = revision.map { sortedTags(tagRows.values) }

        override fun observeOfDocument(documentId: String): Flow<List<TagRow>> = revision.map {
            sortedTags(tagRows.values.filter { linkRows.containsKey(documentId to it.id) })
        }

        override suspend fun byId(id: String): TagEntity? = tagRows[id]

        override suspend fun withSortKey(sortKey: String): List<TagEntity> =
            tagRows.values.filter { it.sortKey == sortKey }.sortedWith(compareBy<TagEntity> { it.name }.thenBy { it.id })

        /** The real `name` index is unique, so a second insert of a name the table holds throws. */
        override suspend fun insert(tag: TagEntity) {
            check(tagRows.values.none { it.name.equals(tag.name, ignoreCase = true) }) {
                "A tag named '${tag.name}' already exists. The real unique index rejects this insert."
            }
            check(tagRows.putIfAbsent(tag.id, tag) == null) { "A tag with id '${tag.id}' already exists." }
            publish()
        }

        override suspend fun rename(id: String, name: String, sortKey: String) {
            tagRows[id]?.let { tagRows[id] = it.copy(name = name).apply { this.sortKey = sortKey } }
            publish()
        }

        override suspend fun delete(id: String) {
            tagRows.remove(id)
            linkRows.keys.removeAll { it.second == id }
            publish()
        }

        /** `INSERT OR IGNORE`: a pair that is already there is left alone. */
        override suspend fun link(links: List<DocumentTagEntity>) {
            links.forEach { link ->
                check(documentRows.containsKey(link.documentId)) { "No document '${link.documentId}' to tag." }
                check(tagRows.containsKey(link.tagId)) { "No tag '${link.tagId}' to apply." }
                linkRows.putIfAbsent(link.documentId to link.tagId, link)
            }
            publish()
        }

        override suspend fun unlink(documentId: String, tagId: String) {
            linkRows.remove(documentId to tagId)
            publish()
        }

        override suspend fun linksOf(documentIds: List<String>): List<DocumentTagEntity> =
            linkRows.values.filter { it.documentId in documentIds }

        override suspend fun linksOfTag(tagId: String): List<DocumentTagEntity> =
            linkRows.values.filter { it.tagId == tagId }

        override suspend fun existingDocumentIds(ids: List<String>): List<String> = ids.filter { it in documentRows }

        override suspend fun count(): Int = tagRows.size
    }

    private inner class FakePageDao : PageDao {
        override fun observeForDocument(documentId: String): Flow<List<PageEntity>> =
            pagesFlow.map { all -> all.filter { it.documentId == documentId }.sortedBy { it.pageIndex } }

        override suspend fun forDocument(documentId: String): List<PageEntity> =
            pagesOf(documentId)

        override suspend fun byId(id: String): PageEntity? = pageRows[id]

        private fun needing(engineVersion: String, checkLanguage: Boolean, languages: List<String>): List<String> =
            pageRows.values.filter { page ->
                val document = documentRows[page.documentId]
                if (document == null || document.trashedAt != null || document.isDraft) return@filter false
                val row = ocrRows[page.id] ?: return@filter true
                !row.userEdited && (row.engineVersion != engineVersion || (checkLanguage && row.lang !in languages))
            }.map { it.id }.sorted()

        override suspend fun needingText(
            after: String,
            engineVersion: String,
            checkLanguage: Boolean,
            languages: List<String>,
            limit: Int,
        ): List<String> = needing(engineVersion, checkLanguage, languages).filter { it > after }.take(limit)

        override suspend fun countNeedingText(
            engineVersion: String,
            checkLanguage: Boolean,
            languages: List<String>,
        ): Int = needing(engineVersion, checkLanguage, languages).size

        override fun observeById(id: String): Flow<PageEntity?> =
            pagesFlow.map { all -> all.firstOrNull { it.id == id } }

        override suspend fun countAll(): Int = pagesFlow.value.size

        override suspend fun count(documentId: String): Int =
            pageRows.values.count { it.documentId == documentId }

        override suspend fun firstPage(documentId: String): PageEntity? =
            pagesOf(documentId).firstOrNull()

        override suspend fun firstPages(documentIds: List<String>): List<PageEntity> =
            pageRows.values.filter { it.documentId in documentIds }
                .groupBy { it.documentId }
                .map { (_, rows) -> rows.minBy { it.pageIndex } }

        override suspend fun upsert(page: PageEntity) {
            checkWrite(FakeWrite.UPSERT_PAGE)
            requireFreeIndex(page.documentId, page.pageIndex, exceptId = page.id)
            pageRows[page.id] = page
            publish()
        }

        override suspend fun upsertAll(pages: List<PageEntity>) {
            pages.forEach { upsert(it) }
        }

        override suspend fun insert(page: PageEntity) {
            require(page.id !in pageRows) { "Page id '${page.id}' already exists" }
            requireFreeIndex(page.documentId, page.pageIndex, exceptId = page.id)
            pageRows[page.id] = page
            publish()
        }

        override suspend fun nextIndex(documentId: String): Int =
            pageRows.values.filter { it.documentId == documentId }.maxOfOrNull { it.pageIndex }?.plus(1) ?: 0

        override suspend fun delete(id: String) {
            checkWrite(FakeWrite.DELETE_PAGE)
            pageRows.remove(id)
            publish()
        }

        override suspend fun deleteForDocument(documentId: String) {
            pageRows.entries.removeIf { it.value.documentId == documentId }
            publish()
        }

        override suspend fun pagesWithIds(ids: List<String>): List<PageEntity> =
            pageRows.values.filter { it.id in ids }.sortedWith(compareBy<PageEntity> { it.documentId }.thenBy { it.pageIndex })

        /** The failure a [FakeWrite.DELETE_PAGE] injects refuses the whole statement, as the real one is one `DELETE ... IN`. */
        override suspend fun deleteWithIds(ids: List<String>) {
            checkWrite(FakeWrite.DELETE_PAGE)
            ids.forEach { pageRows.remove(it) }
            publish()
        }

        override suspend fun all(): List<PageEntity> = pageRows.values.toList()

        override suspend fun setIndex(id: String, index: Int) {
            checkWrite(FakeWrite.SET_PAGE_INDEX)
            val page = pageRows[id] ?: error("No page with id '$id' to re-index.")
            requireFreeIndex(page.documentId, index, exceptId = id)
            pageRows[id] = page.copy(pageIndex = index)
            publish()
        }

        override suspend fun setRecipe(id: String, recipeJson: String, version: Int) {
            val page = pageRows[id] ?: error("No page with id '$id' to write a recipe to.")
            pageRows[id] = page.copy(recipeJson = recipeJson, recipeVersion = version)
            publish()
        }

        override suspend fun setRender(
            id: String,
            path: String,
            width: Int,
            height: Int,
            engineVersion: String,
        ) {
            val page = pageRows[id] ?: error("No page with id '$id' to write a render to.")
            pageRows[id] = page.copy(
                renderPath = path,
                width = width,
                height = height,
                engineVersion = engineVersion,
            )
            publish()
        }

        override suspend fun setQuality(id: String, flags: Int) {
            val page = pageRows[id] ?: error("No page with id '$id' to write a quality result to.")
            pageRows[id] = page.copy(qualityFlags = flags, qualityDismissed = false)
            publish()
        }

        override suspend fun dismissQuality(id: String) {
            val page = pageRows[id] ?: error("No page with id '$id' to dismiss a quality result on.")
            pageRows[id] = page.copy(qualityDismissed = true)
            publish()
        }

        override suspend fun setThumbnail(id: String, path: String) {
            val page = pageRows[id] ?: error("No page with id '$id' to write a thumbnail to.")
            pageRows[id] = page.copy(thumbPath = path)
            publish()
        }

        // `reorder` is deliberately **not** overridden. The interface's two-pass default is the
        // statement the device lane runs, and the negative indices it parks rows on sidestep the unique
        // index this fake enforces — reimplementing it here would test a copy, not the shipped code.
    }

    private inner class FakeVersionDao : VersionDao {
        override suspend fun forDocument(documentId: String): List<VersionEntity> =
            versionEntities.values.filter { it.documentId == documentId }.sortedByDescending { it.createdAt }

        override suspend fun get(id: String): VersionEntity? = versionEntities[id]

        override suspend fun all(): List<VersionEntity> = versionEntities.values.sortedBy { it.createdAt }

        override suspend fun totalBytes(): Long = versionEntities.values.sumOf { it.sizeBytes }

        override suspend fun documentIds(): List<String> = versionEntities.values.map { it.documentId }.distinct()

        override suspend fun insert(version: VersionEntity) {
            versionEntities[version.id] = version
        }

        override suspend fun delete(id: String) {
            versionEntities.remove(id)
        }
    }

    private inner class FakeExportPresetDao : ExportPresetDao {
        override fun observeAll(): Flow<List<ExportPresetEntity>> = presetsFlow

        override suspend fun upsert(preset: ExportPresetEntity) {
            // The real table has a unique index on the name; a fake that let a duplicate in would hide the bug it guards.
            check(presetRows.values.none { it.name == preset.name && it.id != preset.id }) { "duplicate preset name" }
            presetRows[preset.id] = preset
            val order = compareByDescending<ExportPresetEntity> { it.isBuiltIn }.thenBy { it.name }
            presetsFlow.value = presetRows.values.sortedWith(order)
        }

        override suspend fun deleteUserPreset(id: String) {
            if (presetRows[id]?.isBuiltIn == false) presetRows.remove(id)
            presetsFlow.value = presetRows.values.toList()
        }
    }

    private val fieldRows = mutableMapOf<String, DocumentFieldsEntity>()
    private val fieldsFlow = MutableStateFlow<Map<String, DocumentFieldsEntity>>(emptyMap())

    private inner class FakeDocumentFieldsDao : DocumentFieldsDao {
        override fun observe(documentId: String): Flow<DocumentFieldsEntity?> = fieldsFlow.map { it[documentId] }

        override suspend fun get(documentId: String): DocumentFieldsEntity? = fieldRows[documentId]

        override suspend fun upsert(row: DocumentFieldsEntity) {
            fieldRows[row.documentId] = row
            fieldsFlow.value = fieldRows.toMap()
        }

        override suspend fun delete(documentId: String) {
            fieldRows.remove(documentId)
            fieldsFlow.value = fieldRows.toMap()
        }
    }

    private inner class FakeExtractedFieldDao : ExtractedFieldDao {
        override fun observe(documentId: String): Flow<List<ExtractedFieldEntity>> =
            extractedFlow.map { it[documentId].orEmpty().sortedBy { row -> row.field } }

        override suspend fun get(documentId: String): List<ExtractedFieldEntity> =
            extractedRows[documentId].orEmpty().sortedBy { it.field }

        override suspend fun deleteFor(documentId: String) {
            extractedRows.remove(documentId)
            extractedFlow.value = extractedRows.toMap()
        }

        override suspend fun insertAll(rows: List<ExtractedFieldEntity>) {
            rows.forEach { row ->
                val list = extractedRows.getOrPut(row.documentId) { mutableListOf() }
                require(list.none { it.field == row.field }) { "document ${row.documentId} already has ${row.field}" }
                list.add(row)
            }
            extractedFlow.value = extractedRows.toMap()
        }

        override suspend fun setValue(documentId: String, field: String, value: String, confidence: Float) {
            val list = extractedRows[documentId] ?: return
            val index = list.indexOfFirst { it.field == field }
            if (index < 0) return
            list[index] = list[index].copy(value = value, confidence = confidence)
            extractedFlow.value = extractedRows.toMap()
        }
    }

    private inner class FakeBarcodeScanDao : BarcodeScanDao {
        private fun publishScans() {
            barcodeScansFlow.value = barcodeScanRows.values.sortedByDescending { it.scannedAt }
        }

        override fun observeRecent(limit: Int): Flow<List<BarcodeScanEntity>> =
            barcodeScansFlow.map { it.take(limit) }

        override suspend fun latest(): BarcodeScanEntity? = barcodeScanRows.values.maxByOrNull { it.scannedAt }

        override suspend fun all(): List<BarcodeScanEntity> = barcodeScanRows.values.toList()

        override suspend fun upsert(scan: BarcodeScanEntity) {
            barcodeScanRows[scan.id] = scan
            publishScans()
        }

        override suspend fun delete(id: String) {
            barcodeScanRows.remove(id)
            publishScans()
        }

        override suspend fun clear() {
            barcodeScanRows.clear()
            publishScans()
        }

        override suspend fun count(): Int = barcodeScanRows.size

        override suspend fun trimTo(keep: Int) {
            val surplus = barcodeScanRows.values.sortedByDescending { it.scannedAt }.drop(keep)
            surplus.forEach { barcodeScanRows.remove(it.id) }
            publishScans()
        }
    }

    private inner class FakeSearchDao : SearchDao {
        override suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) {
            searchRows += IndexedRow(pageId, documentId, text, title)
        }

        override suspend fun retitle(documentId: String, title: String) {
            searchRows.replaceAll { if (it.documentId == documentId) it.copy(title = title) else it }
        }

        override suspend fun unindexPage(pageId: String) {
            searchRows.removeAll { it.pageId == pageId }
        }

        override suspend fun unindexDocument(documentId: String) {
            searchRows.removeAll { it.documentId == documentId }
        }

        override suspend fun searchWords(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<SearchHitRow> = error("The fake index does not rank; a test about ranking runs on the device")

        override suspend fun searchSubstring(
            match: String,
            needle: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = error("The fake index has no trigrams; a test about substrings runs on the device")

        override suspend fun scanShort(
            query: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> =
            searchRows.asReversed().take(scanned)
                .filter { !filtered || it.documentId in docIds }
                .filter { it.text.contains(query, ignoreCase = true) || it.title.contains(query, ignoreCase = true) }
                .take(limit)
                .map {
                    val inTitle = it.title.contains(query, ignoreCase = true)
                    ScanHitRow(it.pageId, it.documentId, it.title, it.text.take(EXCERPT), inTitle, 0L)
                }

        // The spelled queries behind the two defaults: the fake folds case itself, so the first spelling is the query.
        override suspend fun searchSubstringSpelled(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
            v1: String,
            v2: String,
            v3: String,
            v4: String,
        ): List<ScanHitRow> = searchSubstring(match, v1, limit, filtered, docIds)

        override suspend fun scanShortSpelled(
            v1: String,
            v2: String,
            v3: String,
            v4: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = scanShort(v1, scanned, limit, filtered, docIds)

        override suspend fun indexedPageCount(): Int = searchRows.size

        override suspend fun indexedDocumentCount(): Int = searchRows.map { it.documentId }.toSet().size

        override suspend fun clear() {
            searchRows.clear()
        }

        override suspend fun indexedTextOf(pageId: String): String? =
            searchRows.firstOrNull { it.pageId == pageId }?.text

        override suspend fun hasPage(pageId: String): Int = searchRows.count { it.pageId == pageId }

        override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> = ocrRows.values
            .filter { it.pageId > after && searchRows.none { row -> row.pageId == it.pageId } }
            .sortedBy { it.pageId }
            .take(limit)
            .mapNotNull { result ->
                val page = pageRows[result.pageId] ?: return@mapNotNull null
                val title = documentRows[page.documentId]?.title.orEmpty()
                UnindexedRow(result.pageId, page.documentId, title, result.resultPath)
            }

        override suspend fun rebuildWords() = Unit

        override suspend fun rebuildSubstrings() = Unit
    }

    private inner class FakeOcrResultDao : OcrResultDao {
        override suspend fun forPage(pageId: String): OcrResultEntity? = ocrRows[pageId]

        override fun observeForPage(pageId: String): Flow<OcrResultEntity?> = MutableStateFlow(ocrRows[pageId])

        /** Publishes, so the library's OCR filter re-reads: a page's record changes which documents the filter lets through. */
        override suspend fun upsert(result: OcrResultEntity) {
            ocrRows[result.pageId] = result
            publish()
        }

        override suspend fun deleteForPage(pageId: String) {
            ocrRows.remove(pageId)
            publish()
        }
    }

    private inner class FakeEgressEntryDao : EgressEntryDao {
        private var nextId = 1L

        override suspend fun insert(entry: EgressEntryEntity) {
            egressRows += entry.copy(id = nextId++)
        }

        override suspend fun recent(limit: Int): List<EgressEntryEntity> =
            egressRows
                .sortedWith(compareByDescending<EgressEntryEntity> { it.at }.thenByDescending { it.id })
                .take(limit)

        override suspend fun countOf(outcome: String): Int = egressRows.count { it.outcome == outcome }

        override suspend fun clear() {
            egressRows.clear()
        }

        override suspend fun trimTo(keep: Int) {
            val surplus = recent(Int.MAX_VALUE).drop(keep).map { it.id }.toSet()
            egressRows.removeAll { it.id in surplus }
        }
    }
}

/** [this] with the sort key a rename query writes beside the title (schema 29); a copy already computed the same one from the title. */
private fun DocumentEntity.keyed(sortTitle: String): DocumentEntity = apply { this.sortTitle = sortTitle }
