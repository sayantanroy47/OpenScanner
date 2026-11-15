// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Document access (ARD 7.2, 9: the UI observes Room, so there is no event bus).
 *
 * Every query the library, the document screen and the trash need lives here; nothing outside
 * core:data writes to these tables (ADR-0014).
 */
@Dao
interface DocumentDao {
    @Query("SELECT * FROM document WHERE trashedAt IS NULL AND isDraft = 0 ORDER BY pinned DESC, updatedAt DESC")
    fun observeLive(): Flow<List<DocumentEntity>>

    @Query(
        "SELECT * FROM document WHERE trashedAt IS NULL AND isDraft = 0 " +
            "ORDER BY pinned DESC, updatedAt DESC LIMIT :limit",
    )
    fun observeRecent(limit: Int): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM document WHERE trashedAt IS NOT NULL ORDER BY trashedAt DESC")
    fun observeTrash(): Flow<List<DocumentEntity>>

    /**
     * Unfinished capture sessions, offered for recovery on the next launch (FR-CAP-011). A discarded session is a draft in
     * Trash (Milestone R D3), so it is not offered again until it is put back.
     */
    @Query("SELECT * FROM document WHERE isDraft = 1 AND trashedAt IS NULL ORDER BY updatedAt DESC")
    fun observeDrafts(): Flow<List<DocumentEntity>>

    /** The ids of the discarded camera sessions in Trash: drafts that were trashed, which Trash lists as scans, not documents. */
    @Query("SELECT id FROM document WHERE isDraft = 1 AND trashedAt IS NOT NULL")
    fun observeTrashedDraftIds(): Flow<List<String>>

    @Query("SELECT * FROM document WHERE id = :id")
    fun observeById(id: String): Flow<DocumentEntity?>

    /**
     * The live scan most recently changed that was taken with the camera: not a PDF, not an import (`sourceMode` is stored as
     * `SourceMode.id`, so an import is `'import'`). Null when there is none.
     */
    @Query(
        "SELECT * FROM document WHERE trashedAt IS NULL AND isDraft = 0 AND kind = 'SCAN' AND sourceMode <> 'import' " +
            "ORDER BY updatedAt DESC LIMIT 1",
    )
    fun observeNewestCameraScan(): Flow<DocumentEntity?>

    @Query("SELECT * FROM document WHERE id = :id")
    suspend fun byId(id: String): DocumentEntity?

    @Query("SELECT * FROM document WHERE isDraft = 1 AND trashedAt IS NULL ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestDraft(): DocumentEntity?

    @Query("SELECT * FROM document WHERE trashedAt IS NOT NULL AND trashedAt < :cutoff")
    suspend fun trashedBefore(cutoff: Long): List<DocumentEntity>

    @Query("SELECT COUNT(*) FROM document WHERE trashedAt IS NULL AND isDraft = 0")
    fun observeLiveCount(): Flow<Int>

    /**
     * The ids of the live documents, and nothing else (X7-019): what a search needs to tell whether a hit's document is live, without
     * reading every row of the library for each query.
     */
    @Query("SELECT id FROM document WHERE trashedAt IS NULL AND isDraft = 0")
    suspend fun liveIds(): List<String>

    /** The live documents among [ids] (X7-019): the few a search's hits name. The caller keeps [ids] under SQLite's bound-value limit. */
    @Query("SELECT * FROM document WHERE id IN (:ids) AND trashedAt IS NULL AND isDraft = 0")
    suspend fun liveByIds(ids: List<String>): List<DocumentEntity>

    /**
     * The live documents that meet the filters a question can decide without reading any text, newest-pinned first as [observeLive]
     * orders them, at most [limit] of them (R14b item 2). The filters are the ones NaturalSearch and the smart folders use:
     * [scoped] with [scopeIds] (the documents a search was given), [filterFolder] with [folderIds], [tagId], [docType] (the stored id),
     * [pinnedOnly], and the creation time between [fromMillis] (inclusive) and [untilMillis] (exclusive), each null or false for "any".
     * [scopeIds] and [folderIds] are kept under SQLite's bound-value limit by the caller, as the other id lists are.
     */
    @Query(
        """
        SELECT d.* FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0
          AND (:scoped = 0 OR d.id IN (:scopeIds))
          AND (:filterFolder = 0 OR d.folderId IN (:folderIds))
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:docType IS NULL OR d.docType = :docType)
          AND (:pinnedOnly = 0 OR d.pinned = 1)
          AND (:fromMillis IS NULL OR d.createdAt >= :fromMillis)
          AND (:untilMillis IS NULL OR d.createdAt < :untilMillis)
        ORDER BY d.pinned DESC, d.updatedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun liveMatching(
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
    ): List<DocumentEntity>

    /** How many live documents [liveMatching] would list with the same filters, counted by the database (R14b item 2). */
    @Query(
        """
        SELECT COUNT(*) FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0
          AND (:scoped = 0 OR d.id IN (:scopeIds))
          AND (:filterFolder = 0 OR d.folderId IN (:folderIds))
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:docType IS NULL OR d.docType = :docType)
          AND (:pinnedOnly = 0 OR d.pinned = 1)
          AND (:fromMillis IS NULL OR d.createdAt >= :fromMillis)
          AND (:untilMillis IS NULL OR d.createdAt < :untilMillis)
        """,
    )
    suspend fun countLiveMatching(
        scoped: Boolean,
        scopeIds: List<String>,
        filterFolder: Boolean,
        folderIds: List<String>,
        tagId: String?,
        docType: String?,
        pinnedOnly: Boolean,
        fromMillis: Long?,
        untilMillis: Long?,
    ): Int

    /**
     * A change signal for the library that maps no rows (R09b-013): the live count and the newest change time. It re-runs whenever
     * the `document` table changes, and emits two numbers, not every document. A title, a pin or a move moves [LibraryStampRow.latest];
     * a first-line write does not (it leaves `updatedAt` alone, by design), so a consumer that needs that must read the rows.
     */
    @Query("SELECT COUNT(*) AS count, COALESCE(MAX(updatedAt), 0) AS latest FROM document WHERE trashedAt IS NULL AND isDraft = 0")
    fun observeLibraryStamp(): Flow<LibraryStampRow>

    /**
     * How many live documents were created in each calendar month (`yyyy-MM`, in the device's time zone, as SQLite's `localtime` sees it),
     * for the search screen's month tiles (R09b-013). One row per month that has documents, so the tiles read a few rows, not the library.
     */
    @Query(
        "SELECT strftime('%Y-%m', createdAt / 1000, 'unixepoch', 'localtime') AS month, COUNT(*) AS count FROM document " +
            "WHERE trashedAt IS NULL AND isDraft = 0 GROUP BY month ORDER BY month DESC",
    )
    fun observeCountByMonth(): Flow<List<MonthCountRow>>

    /** How many live documents there are in each state, for the diagnostics screen (M1 1.25-02). */
    @Query("SELECT COUNT(*) FROM document WHERE trashedAt IS NULL AND isDraft = 0")
    suspend fun countLive(): Int

    @Query("SELECT COUNT(*) FROM document WHERE isDraft = 1")
    suspend fun countDrafts(): Int

    @Query("SELECT COUNT(*) FROM document WHERE trashedAt IS NOT NULL")
    suspend fun countTrashed(): Int

    /** The trashed documents [observeTrash] lists: a document with no pages left (a merge's leftover) is not listed, so it is not counted. */
    @Query("SELECT COUNT(*) FROM document WHERE trashedAt IS NOT NULL AND pageCount > 0")
    fun observeTrashedCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM document")
    fun observeTotalBytes(): Flow<Long>

    @Upsert
    suspend fun upsert(document: DocumentEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(document: DocumentEntity)

    @Update
    suspend fun update(document: DocumentEntity)

    /**
     * A rename by the person: the title is theirs from now on, so automatic naming leaves it alone (M1 2.3-04). [sortTitle] is
     * `NameSortKey.of(title)` (schema 29): the Name sort reads it, so it is written with the title.
     */
    @Query("UPDATE document SET title = :title, sortTitle = :sortTitle, updatedAt = :updatedAt, titleLocked = 1 WHERE id = :id")
    suspend fun rename(id: String, title: String, sortTitle: String, updatedAt: Long)

    /**
     * The automatic name. It writes only while the title is unlocked, so a rename that lands in the meantime is never
     * overwritten; returns the rows changed, which is 0 when the document was locked.
     */
    @Query(
        "UPDATE document SET title = :title, sortTitle = :sortTitle, updatedAt = :updatedAt WHERE id = :id AND titleLocked = 0",
    )
    suspend fun renameAutomatically(id: String, title: String, sortTitle: String, updatedAt: Long): Int

    /** The titles of the live documents other than [id], which the `{counter}` token steps past. */
    @Query("SELECT title FROM document WHERE id != :id AND trashedAt IS NULL")
    suspend fun liveTitlesExcept(id: String): List<String>

    @Query("UPDATE document SET trashedAt = :trashedAt, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setTrashed(id: String, trashedAt: Long?, updatedAt: Long)

    @Query("UPDATE document SET processingState = :state, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setProcessingState(id: String, state: String, updatedAt: Long)

    @Query("UPDATE document SET isDraft = :isDraft, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setDraft(id: String, isDraft: Boolean, updatedAt: Long)

    /**
     * Recounts a scan from its pages. A PDF document has no page rows: its count and cover were written when it was imported
     * ([setPdfDetails]), and a recount from pages would wipe them, so the kind decides which counts are the pages'.
     *
     * A write that moves the document's time is a change to its content, so the size of its last export no longer holds and is
     * cleared (schema 29); a cache write that keeps the time keeps it. In SQLite the right-hand `updatedAt` is the row's old value.
     */
    @Query(
        """
        UPDATE document SET
            pageCount = CASE WHEN kind = 'PDF' THEN pageCount
                ELSE (SELECT COUNT(*) FROM page WHERE page.documentId = document.id) END,
            sizeBytes = :sizeBytes,
            coverThumb = CASE WHEN kind = 'PDF' THEN coverThumb ELSE (
                SELECT thumbPath FROM page WHERE page.documentId = document.id ORDER BY pageIndex ASC LIMIT 1
            ) END,
            exportSizeBytes = CASE WHEN updatedAt = :updatedAt THEN exportSizeBytes ELSE NULL END,
            updatedAt = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun refreshCounters(id: String, sizeBytes: Long, updatedAt: Long)

    /**
     * [refreshCounters] with the row's own size and time filled in where they are not given: a null [sizeBytes] adds [sizeDelta]
     * to the size the row holds, so a page add does not walk the whole folder, and a null [updatedAt] keeps the row's time, so a
     * cache write (a thumbnail, a pipeline turn) does not move the document to the top as if the person had changed it. One
     * transaction, so a content write in between is not reverted to the older time.
     */
    @Transaction
    suspend fun refreshCountersWith(id: String, sizeBytes: Long?, sizeDelta: Long, updatedAt: Long?) {
        val row = byId(id) ?: return
        refreshCounters(
            id = id,
            sizeBytes = sizeBytes ?: (row.sizeBytes + sizeDelta).coerceAtLeast(0L),
            updatedAt = updatedAt ?: row.updatedAt,
        )
    }

    /**
     * Sets a PDF document's page count and file size (phase 3.5). A PDF document has no page rows, so [refreshCounters] would
     * count it as empty; its counts come from its file instead.
     */
    @Query(
        "UPDATE document SET pageCount = :pageCount, sizeBytes = :sizeBytes, exportSizeBytes = NULL, updatedAt = :updatedAt " +
            "WHERE id = :id",
    )
    suspend fun setPdfCounts(id: String, pageCount: Int, sizeBytes: Long, updatedAt: Long)

    /** A PDF document's page count, size and cover, written once when it is imported (M3 3.1, FR-CAP-012). */
    @Query(
        "UPDATE document SET pageCount = :pageCount, sizeBytes = :sizeBytes, coverThumb = :coverThumb, " +
            "exportSizeBytes = NULL, updatedAt = :updatedAt WHERE id = :id",
    )
    suspend fun setPdfDetails(id: String, pageCount: Int, sizeBytes: Long, coverThumb: String?, updatedAt: Long)

    /** Sets when a document was made and leaves its last-changed time alone: an import of files that carry their own dates (M7 7.3). */
    @Query("UPDATE document SET createdAt = :createdAt WHERE id = :id")
    suspend fun setCreatedAt(id: String, createdAt: Long)

    @Query("DELETE FROM document WHERE id = :id")
    suspend fun delete(id: String)

    /**
     * The ids of every document row, **including trashed ones**, for the startup reconciliation (ARD 7.5).
     *
     * The `trashedAt IS NULL` filter that used to be here was a data-loss bug. `CapturePersistence`
     * reconciles by deleting any document folder whose row has vanished, so a document that is merely in
     * the trash looked identical to one that had been deleted — and its files were removed while its row
     * still pointed at them. A restore then produced a document with no pages, and the trash's whole
     * purpose is that "delete" is reversible for its retention window.
     *
     * The name says what it returns, because the difference between this and a "live documents" query is
     * exactly the thing that is easy to get wrong, and the previous name hid it. A caller that wants the
     * library's list wants `observeRecent`, not this.
     *
     * There is deliberately no filtered variant here. A query that returns "ids to keep" and excludes
     * trashed documents has no correct caller, so leaving one available would only invite the same bug
     * back.
     */
    @Query("SELECT id FROM document")
    suspend fun allIdsIncludingTrashed(): List<String>

    // ------------------------------------------------------------ the organised library (M2 2.1)

    /**
     * The library's filter, shared by the pinned row, the grid and the count so they can never disagree about what is in the
     * library. Parameters: `scopeAll` (filters are on, so the folder is ignored), `folderId` (null is the top level), `tagId`,
     * `color` and `docType`, each null for "any".
     */
    @Query(
        """
        SELECT d.* FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0 AND d.pinned = 1
          AND (:scopeAll = 1 OR d.folderId IS :folderId)
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:color IS NULL OR d.color = :color)
          AND (:docType IS NULL OR d.docType = :docType)
          ${LibraryFilterSql.OCR_CLAUSE}
        ORDER BY ${LibraryOrder.CLAUSE}
        """,
    )
    fun observeLibraryPinned(
        scopeAll: Boolean,
        folderId: String?,
        tagId: String?,
        color: String?,
        docType: String?,
        ocrStatus: String?,
        sortKey: String,
        descending: Boolean,
    ): Flow<List<DocumentEntity>>

    /**
     * One window of the library's grid: the unpinned documents the filter lets through, in the order asked for, starting at
     * [offset]. The library asks for a window at a time rather than the whole list (phase 2.1's performance budget), so a
     * 1,000-document library costs one page of rows per scroll step, not all of them at once.
     */
    @Query(
        """
        SELECT d.* FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0 AND d.pinned = 0
          AND (:scopeAll = 1 OR d.folderId IS :folderId)
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:color IS NULL OR d.color = :color)
          AND (:docType IS NULL OR d.docType = :docType)
          ${LibraryFilterSql.OCR_CLAUSE}
        ORDER BY ${LibraryOrder.CLAUSE}
        LIMIT :limit OFFSET :offset
        """,
    )
    fun observeLibraryWindow(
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
    ): Flow<List<DocumentEntity>>

    /**
     * [observeLibraryPinned] with no OCR filter. The OCR clause names `page` and `ocr_result`, so a query that carries it is re-run
     * on every page and OCR write; without a filter there is nothing to read from those tables, and this variant observes only
     * `document` and `document_tag`.
     */
    @Query(
        """
        SELECT d.* FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0 AND d.pinned = 1
          AND (:scopeAll = 1 OR d.folderId IS :folderId)
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:color IS NULL OR d.color = :color)
          AND (:docType IS NULL OR d.docType = :docType)
        ORDER BY ${LibraryOrder.CLAUSE}
        """,
    )
    fun observeLibraryPinnedAnyOcr(
        scopeAll: Boolean,
        folderId: String?,
        tagId: String?,
        color: String?,
        docType: String?,
        sortKey: String,
        descending: Boolean,
    ): Flow<List<DocumentEntity>>

    /** [observeLibraryWindow] with no OCR filter, for the reason [observeLibraryPinnedAnyOcr] gives. */
    @Query(
        """
        SELECT d.* FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0 AND d.pinned = 0
          AND (:scopeAll = 1 OR d.folderId IS :folderId)
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:color IS NULL OR d.color = :color)
          AND (:docType IS NULL OR d.docType = :docType)
        ORDER BY ${LibraryOrder.CLAUSE}
        LIMIT :limit OFFSET :offset
        """,
    )
    fun observeLibraryWindowAnyOcr(
        scopeAll: Boolean,
        folderId: String?,
        tagId: String?,
        color: String?,
        docType: String?,
        sortKey: String,
        descending: Boolean,
        limit: Int,
        offset: Int,
    ): Flow<List<DocumentEntity>>

    /** [observeLibraryCount] with no OCR filter, for the reason [observeLibraryPinnedAnyOcr] gives. */
    @Query(
        """
        SELECT COUNT(*) FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0 AND d.pinned = 0
          AND (:scopeAll = 1 OR d.folderId IS :folderId)
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:color IS NULL OR d.color = :color)
          AND (:docType IS NULL OR d.docType = :docType)
        """,
    )
    fun observeLibraryCountAnyOcr(
        scopeAll: Boolean,
        folderId: String?,
        tagId: String?,
        color: String?,
        docType: String?,
    ): Flow<Int>

    /** How many unpinned documents the grid would list in all, so the header can say "214 documents" and the window knows its end. */
    @Query(
        """
        SELECT COUNT(*) FROM document d
        WHERE d.trashedAt IS NULL AND d.isDraft = 0 AND d.pinned = 0
          AND (:scopeAll = 1 OR d.folderId IS :folderId)
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
          AND (:color IS NULL OR d.color = :color)
          AND (:docType IS NULL OR d.docType = :docType)
          ${LibraryFilterSql.OCR_CLAUSE}
        """,
    )
    fun observeLibraryCount(
        scopeAll: Boolean,
        folderId: String?,
        tagId: String?,
        color: String?,
        docType: String?,
        ocrStatus: String?,
    ): Flow<Int>

    /** The organising state of each of these documents, read before a bulk action so the action can be taken back. */
    @Query("SELECT id AS id, folderId AS folderId, color AS color, pinned AS pinned FROM document WHERE id IN (:ids)")
    suspend fun labelsOf(ids: List<String>): List<DocumentLabelRow>

    /** Puts these documents in a folder, or at the top level for null. Organising does not touch `updatedAt`: that stamp is the content's. */
    @Query("UPDATE document SET folderId = :folderId WHERE id IN (:ids)")
    suspend fun setFolder(ids: List<String>, folderId: String?)

    /** Clears the folder of every document in [folderId]: a folder is being removed. */
    @Query("UPDATE document SET folderId = NULL WHERE folderId = :folderId")
    suspend fun clearFolder(folderId: String)

    /**
     * The ids of the documents a search can be narrowed to (FR-LIB-007): in one of [folderIds] when [filterFolder] is set, and
     * carrying [tagId] when it is not null. The search reads these into its own query rather than joining on every match.
     */
    @Query(
        """
        SELECT d.id FROM document d
        WHERE (:filterFolder = 0 OR d.folderId IN (:folderIds))
          AND (:tagId IS NULL OR d.id IN (SELECT dt.documentId FROM document_tag dt WHERE dt.tagId = :tagId))
        """,
    )
    suspend fun idsMatching(filterFolder: Boolean, folderIds: List<String>, tagId: String?): List<String>

    /** Every document in these folders, trashed ones included: a folder being removed must not leave any of them pointing at it. */
    @Query("SELECT id FROM document WHERE folderId IN (:folderIds)")
    suspend fun idsInFolders(folderIds: List<String>): List<String>

    /** The live documents in these folders, for "delete the folder and trash what is in it". */
    @Query("SELECT id FROM document WHERE folderId IN (:folderIds) AND trashedAt IS NULL AND isDraft = 0")
    suspend fun liveIdsInFolders(folderIds: List<String>): List<String>

    /** Sets the pin on many documents at once, for the bulk pin. Like [setFolder], it leaves `updatedAt` alone. */
    @Query("UPDATE document SET pinned = :pinned WHERE id IN (:ids)")
    suspend fun setPinnedAll(ids: List<String>, pinned: Boolean)

    /** Sets the colour label on many documents at once; null clears it. */
    @Query("UPDATE document SET color = :color WHERE id IN (:ids)")
    suspend fun setColorAll(ids: List<String>, color: String?)

    // The single-document writers below are one column each, so a write that lands while another is running (an OCR name,
    // a state change) is not reverted by a whole-row write made from a copy read before it.

    /** Sets one document's pin. Like [setPinnedAll], it leaves `updatedAt` alone: the pin is organising, not content. */
    @Query("UPDATE document SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    /** Sets one document's colour label; null clears it. Like [setColorAll], it leaves `updatedAt` alone. */
    @Query("UPDATE document SET color = :color WHERE id = :id")
    suspend fun setColor(id: String, color: String?)

    /** Records the number and the code read off the paper; either may be null. */
    @Query(
        "UPDATE document SET asn = :asn, barcode = :barcode, barcodeFormat = :barcodeFormat, updatedAt = :updatedAt " +
            "WHERE id = :id",
    )
    suspend fun setLabels(id: String, asn: Long?, barcode: String?, barcodeFormat: String?, updatedAt: Long)

    /** Records the document type a capture mode or the classifier decided. */
    @Query("UPDATE document SET docType = :docType, typeConfidence = :confidence, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setDocumentType(id: String, docType: String, confidence: Float?, updatedAt: Long)

    /** Records the capture mode a document was made in. */
    @Query("UPDATE document SET sourceMode = :sourceMode, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setSourceMode(id: String, sourceMode: String, updatedAt: Long)

    // ------------------------------------------------------------ the desk's first line and type counts (Milestone R, R.5)

    /**
     * Writes a document's first line of text: an empty string when its text has no line in it (schema 27). It leaves `updatedAt`
     * alone, because the first line is read from the text and is not a change the person made. A line that is already there is
     * not written again: a write that changes no row does not wake every document query that observes the table.
     */
    @Query("UPDATE document SET first_line = :firstLine WHERE id = :id AND first_line IS NOT :firstLine")
    suspend fun setFirstLine(id: String, firstLine: String)

    /** The recognised text of each page of a document, in page order, for working out its first line. */
    @Query(
        "SELECT pt.text FROM page_text pt JOIN page p ON p.id = pt.pageId " +
            "WHERE pt.documentId = :documentId ORDER BY p.pageIndex ASC",
    )
    suspend fun pageTexts(documentId: String): List<String>

    /**
     * [limit] pages' recognised text from [offset], in page order. The first line is read from the front of a document and is
     * almost always on its first page, so it is looked for a few pages at a time rather than by reading every page's text.
     */
    @Query(
        "SELECT pt.text AS text, o.meanConfidence AS meanConfidence FROM page_text pt " +
            "JOIN page p ON p.id = pt.pageId LEFT JOIN ocr_result o ON o.pageId = pt.pageId " +
            "WHERE pt.documentId = :documentId ORDER BY p.pageIndex ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun pageTextsFrom(documentId: String, limit: Int, offset: Int): List<PageOcrTextRow>

    /** Live documents that have recognised text but no first line yet: the library's backfill works through these in batches. */
    @Query(
        "SELECT DISTINCT d.id FROM document d JOIN page_text pt ON pt.documentId = d.id " +
            "WHERE d.first_line IS NULL AND d.trashedAt IS NULL AND d.isDraft = 0 LIMIT :limit",
    )
    suspend fun idsNeedingFirstLine(limit: Int): List<String>

    /** How many live documents carry each type, for the library's type chips with their counts. */
    @Query(
        "SELECT docType AS docType, COUNT(*) AS count FROM document " +
            "WHERE trashedAt IS NULL AND isDraft = 0 GROUP BY docType",
    )
    fun observeTypeCounts(): Flow<List<DocumentTypeCountRow>>

    // ------------------------------------------------------------ schema 29: PDF copies, import hashes, export sizes

    /**
     * The live PDF copies made from [scanId] (A14-007), the most recently changed first. Normally one; a copy put back from Trash
     * can make two, and the newest is the one the tools reuse.
     */
    @Query(
        "SELECT * FROM document WHERE pdfCopyOf = :scanId AND trashedAt IS NULL AND isDraft = 0 " +
            "ORDER BY updatedAt DESC, id ASC",
    )
    suspend fun pdfCopiesOf(scanId: String): List<DocumentEntity>

    /**
     * Links [id] to the scan it was made from, built from the scan as it was at [sourceAt] (the scan's `updatedAt`); a null [scanId]
     * unlinks it. Leaves `updatedAt` alone: the link is bookkeeping, not a change the person made.
     */
    @Query("UPDATE document SET pdfCopyOf = :scanId, pdfCopySourceAt = :sourceAt WHERE id = :id")
    suspend fun setPdfCopyOf(id: String, scanId: String?, sourceAt: Long?)

    /** The live documents imported from a file with one of [hashes] (A9-D01). Callers pass at most a few hundred at a time. */
    @Query("SELECT * FROM document WHERE contentSha256 IN (:hashes) AND trashedAt IS NULL AND isDraft = 0")
    suspend fun withContentHashes(hashes: List<String>): List<DocumentEntity>

    /** Records the hash of the file a document was imported from. Leaves `updatedAt` alone. */
    @Query("UPDATE document SET contentSha256 = :sha256 WHERE id = :id")
    suspend fun setContentHash(id: String, sha256: String)

    /**
     * The live PDF documents imported before hashes were kept (no hash yet): the candidates the duplicate check hashes on demand,
     * and only when a file of the same size is being imported (A9-D01).
     */
    @Query(
        "SELECT id FROM document WHERE kind = 'PDF' AND sourceMode = 'import' AND contentSha256 IS NULL " +
            "AND trashedAt IS NULL AND isDraft = 0",
    )
    suspend fun unhashedPdfImports(): List<String>

    /** Records the size of the export just built for [id] (A10-104). Leaves `updatedAt` alone: building an export changes nothing. */
    @Query("UPDATE document SET exportSizeBytes = :bytes WHERE id = :id")
    suspend fun setExportSize(id: String, bytes: Long?)
}

/**
 * One page's recognised text and how sure the recogniser was of it (`ocr_result.meanConfidence`, 0 to 1). [meanConfidence] is null for a
 * page with no recognition record, such as a PDF's own text layer, whose text is not a guess.
 */
data class PageOcrTextRow(
    val text: String,
    val meanConfidence: Float?,
)

/** One row of [DocumentDao.observeTypeCounts]: a document type's id and how many live documents have it. */
data class DocumentTypeCountRow(
    val docType: String,
    val count: Int,
)

/** [DocumentDao.observeLibraryStamp]: how many live documents there are, and when the newest of them last changed (epoch ms). */
data class LibraryStampRow(
    val count: Int,
    val latest: Long,
)

/** One row of [DocumentDao.observeCountByMonth]: a calendar month as `yyyy-MM`, and how many live documents were created in it. */
data class MonthCountRow(
    val month: String,
    val count: Int,
)

/**
 * The OCR filter of the library (FR-LIB-003), as SQL fragments the library queries share. It reads what the pipeline records:
 * a page's OCR record in `ocr_result` once its text is read, and the document's `processingState` while a read is queued or
 * running. The meaning of each state is written on `OcrStatus` in `core:model`; these fragments must match it.
 *
 * Every fragment refers to the document as `d`, which each library query names it.
 */
internal object LibraryFilterSql {
    /** Every page of the document has an OCR record, and there is at least one page. */
    const val OCR_DONE: String =
        "((SELECT COUNT(*) FROM page pg WHERE pg.documentId = d.id) > 0 AND " +
            "(SELECT COUNT(*) FROM page pg WHERE pg.documentId = d.id) = " +
            "(SELECT COUNT(*) FROM ocr_result ocr JOIN page pgo ON pgo.id = ocr.pageId WHERE pgo.documentId = d.id))"

    /** The pipeline is queued or working on the document. */
    const val PIPELINE_BUSY: String = "d.processingState IN ('QUEUED', 'PROCESSING')"

    /** The OCR filter: null for any, otherwise one of the three states' names. */
    const val OCR_CLAUSE: String =
        "AND (:ocrStatus IS NULL " +
            "OR (:ocrStatus = 'DONE' AND $OCR_DONE) " +
            "OR (:ocrStatus = 'PENDING' AND NOT $OCR_DONE AND $PIPELINE_BUSY) " +
            "OR (:ocrStatus = 'NONE' AND NOT $OCR_DONE AND NOT $PIPELINE_BUSY))"
}

/**
 * The library's ordering, as one `ORDER BY` that Room can compile: each key has an ascending and a descending term, and only the
 * term for the chosen key and direction is non-null, so the others sort as ties. The newest change breaks every tie, then the id,
 * so an order is total and a page never repeats or skips a document.
 *
 * Name sorts by the stored `sortTitle` (schema 29, A14b-006), which orders accented and non-Latin names as a person reads them and
 * numbers by their value; `COLLATE NOCASE` folded A to Z only. Two titles with one key ("Café", "cafe") then sort by the title itself.
 */
internal object LibraryOrder {
    const val CLAUSE: String =
        "CASE WHEN :sortKey = 'NAME' AND :descending = 0 THEN d.sortTitle END ASC, " +
            "CASE WHEN :sortKey = 'NAME' AND :descending = 0 THEN d.title END ASC, " +
            "CASE WHEN :sortKey = 'NAME' AND :descending = 1 THEN d.sortTitle END DESC, " +
            "CASE WHEN :sortKey = 'NAME' AND :descending = 1 THEN d.title END DESC, " +
            "CASE WHEN :sortKey = 'CREATED' AND :descending = 0 THEN d.createdAt END ASC, " +
            "CASE WHEN :sortKey = 'CREATED' AND :descending = 1 THEN d.createdAt END DESC, " +
            "CASE WHEN :sortKey = 'MODIFIED' AND :descending = 0 THEN d.updatedAt END ASC, " +
            "CASE WHEN :sortKey = 'MODIFIED' AND :descending = 1 THEN d.updatedAt END DESC, " +
            "CASE WHEN :sortKey = 'SIZE' AND :descending = 0 THEN d.sizeBytes END ASC, " +
            "CASE WHEN :sortKey = 'SIZE' AND :descending = 1 THEN d.sizeBytes END DESC, " +
            "CASE WHEN :sortKey = 'PAGES' AND :descending = 0 THEN d.pageCount END ASC, " +
            "CASE WHEN :sortKey = 'PAGES' AND :descending = 1 THEN d.pageCount END DESC, " +
            "d.updatedAt DESC, d.id ASC"
}

/** Page access. */
@Dao
interface PageDao {
    @Query("SELECT * FROM page WHERE documentId = :documentId ORDER BY pageIndex ASC")
    fun observeForDocument(documentId: String): Flow<List<PageEntity>>

    @Query("SELECT * FROM page WHERE documentId = :documentId ORDER BY pageIndex ASC")
    suspend fun forDocument(documentId: String): List<PageEntity>

    @Query("SELECT * FROM page WHERE id = :id")
    suspend fun byId(id: String): PageEntity?

    /** Every page row, trashed and draft documents' too, in one read: the startup folder repair checks each page's files (R14a-024). */
    @Query("SELECT * FROM page ORDER BY documentId, pageIndex")
    suspend fun all(): List<PageEntity>

    /**
     * The pages whose text should be read, or read again (M1 1.21-03), in id order after [after]: pages of a live document
     * (not in the trash, not a draft) that have **no** recognised text, or whose text came from an engine other than
     * [engineVersion], or from a language that is not one of [languages] when [checkLanguage] is true. A text a person corrected
     * is never in the list: reading it again would throw their work away.
     */
    @Query(
        """
        SELECT p.id FROM page p
        JOIN document d ON d.id = p.documentId
        LEFT JOIN ocr_result r ON r.pageId = p.id
        WHERE d.trashedAt IS NULL AND d.isDraft = 0 AND p.id > :after
          AND (r.pageId IS NULL
               OR (r.userEdited = 0
                   AND (r.engineVersion != :engineVersion
                        OR (:checkLanguage = 1 AND r.lang NOT IN (:languages)))))
        ORDER BY p.id ASC
        LIMIT :limit
        """,
    )
    suspend fun needingText(
        after: String,
        engineVersion: String,
        checkLanguage: Boolean,
        languages: List<String>,
        limit: Int,
    ): List<String>

    /** How many pages [needingText] would list from the start. */
    @Query(
        """
        SELECT COUNT(*) FROM page p
        JOIN document d ON d.id = p.documentId
        LEFT JOIN ocr_result r ON r.pageId = p.id
        WHERE d.trashedAt IS NULL AND d.isDraft = 0
          AND (r.pageId IS NULL
               OR (r.userEdited = 0
                   AND (r.engineVersion != :engineVersion
                        OR (:checkLanguage = 1 AND r.lang NOT IN (:languages)))))
        """,
    )
    suspend fun countNeedingText(engineVersion: String, checkLanguage: Boolean, languages: List<String>): Int

    @Query("SELECT * FROM page WHERE id = :id")
    fun observeById(id: String): Flow<PageEntity?>

    @Query("SELECT COUNT(*) FROM page WHERE documentId = :documentId")
    suspend fun count(documentId: String): Int

    /** Every page in the library, trashed and draft ones too (M1 1.25-02). */
    @Query("SELECT COUNT(*) FROM page")
    suspend fun countAll(): Int

    @Query("SELECT * FROM page WHERE documentId = :documentId ORDER BY pageIndex ASC LIMIT 1")
    suspend fun firstPage(documentId: String): PageEntity?

    /** The first page of each of [documentIds] in one query; callers pass at most a few hundred ids at a time. */
    @Query(
        "SELECT p.* FROM page p WHERE p.documentId IN (:documentIds) AND " +
            "p.pageIndex = (SELECT MIN(q.pageIndex) FROM page q WHERE q.documentId = p.documentId)",
    )
    suspend fun firstPages(documentIds: List<String>): List<PageEntity>

    @Upsert
    suspend fun upsert(page: PageEntity)

    @Upsert
    suspend fun upsertAll(pages: List<PageEntity>)

    /**
     * Writes a new page row. A clash on the id or on the (documentId, pageIndex) index throws: [upsert] would turn an index clash
     * into an update of a row that does not exist yet, and the new page would vanish without an error.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(page: PageEntity)

    /** The index one past the last page of a document: where a page added at the end goes. 0 for a document with no pages. */
    @Query("SELECT COALESCE(MAX(pageIndex) + 1, 0) FROM page WHERE documentId = :documentId")
    suspend fun nextIndex(documentId: String): Int

    /**
     * Adds [page] at the end of its document and returns it with the index it got. The index is read and the row written in one
     * transaction, so two pages added to one document at once cannot both take the same index; a clash that still happens throws.
     */
    @Transaction
    suspend fun insertAtEnd(page: PageEntity): PageEntity {
        val placed = page.copy(pageIndex = nextIndex(page.documentId))
        insert(placed)
        return placed
    }

    /**
     * Inserts [page] at its index and moves the pages at and after it down one, in one transaction, so a death half-way through
     * leaves no gap and no duplicate. The index is clamped to the document's page count: a page whose old place is past the end
     * now goes at the end rather than after a gap. A page id that already has a row throws rather than taking that row over.
     */
    @Transaction
    suspend fun insertAt(page: PageEntity): PageEntity {
        val existing = forDocument(page.documentId)
        val target = page.pageIndex.coerceIn(0, existing.size)
        existing.filter { it.pageIndex >= target }
            .sortedByDescending { it.pageIndex }
            .forEach { row -> setIndex(row.id, row.pageIndex + 1) }
        val placed = page.copy(pageIndex = target)
        insert(placed)
        return placed
    }

    /**
     * Rewrites an existing page's row so it sits at the end of the document [row] names (a page moved to another document). The
     * index is read and the row written in one transaction. Returns the row as written.
     */
    @Transaction
    suspend fun moveToEnd(row: PageEntity): PageEntity {
        val placed = row.copy(pageIndex = nextIndex(row.documentId))
        upsert(placed)
        return placed
    }

    @Query("DELETE FROM page WHERE id = :id")
    suspend fun delete(id: String)

    /**
     * Deletes several pages in one transaction and returns the rows that were removed (R14a-007): a failure part-way removes none of them,
     * so the caller's undo list is always the list of what went. Ids that name no page are left out of the result.
     */
    @Transaction
    suspend fun deleteAll(ids: List<String>): List<PageEntity> {
        val rows = pagesWithIds(ids)
        if (rows.isNotEmpty()) deleteWithIds(rows.map { it.id })
        return rows
    }

    @Query("SELECT * FROM page WHERE id IN (:ids) ORDER BY documentId, pageIndex")
    suspend fun pagesWithIds(ids: List<String>): List<PageEntity>

    @Query("DELETE FROM page WHERE id IN (:ids)")
    suspend fun deleteWithIds(ids: List<String>)

    @Query("DELETE FROM page WHERE documentId = :documentId")
    suspend fun deleteForDocument(documentId: String)

    @Query("UPDATE page SET pageIndex = :index WHERE id = :id")
    suspend fun setIndex(id: String, index: Int)

    @Query("UPDATE page SET recipeJson = :recipeJson, recipeVersion = :version WHERE id = :id")
    suspend fun setRecipe(id: String, recipeJson: String, version: Int)

    @Query(
        "UPDATE page SET renderPath = :path, width = :width, height = :height, " +
            "engineVersion = :engineVersion WHERE id = :id",
    )
    suspend fun setRender(id: String, path: String, width: Int, height: Int, engineVersion: String)

    @Query("UPDATE page SET thumbPath = :path WHERE id = :id")
    suspend fun setThumbnail(id: String, path: String)

    @Query("UPDATE page SET qualityFlags = :flags, qualityDismissed = 0 WHERE id = :id")
    suspend fun setQuality(id: String, flags: Int)

    @Query("UPDATE page SET qualityDismissed = 1 WHERE id = :id")
    suspend fun dismissQuality(id: String)

    /**
     * Rewrites the order of a document pages. Two passes, because the unique
     * (documentId, pageIndex) index would reject a single pass that collides.
     */
    @Transaction
    suspend fun reorder(documentId: String, orderedIds: List<String>) {
        orderedIds.forEachIndexed { position, id -> setIndex(id, -(position + 1)) }
        orderedIds.forEachIndexed { position, id -> setIndex(id, position) }
    }
}

/** OCR results (populated from Phase 9). */
@Dao
interface OcrResultDao {
    @Query("SELECT * FROM ocr_result WHERE pageId = :pageId")
    suspend fun forPage(pageId: String): OcrResultEntity?

    @Query("SELECT * FROM ocr_result WHERE pageId = :pageId")
    fun observeForPage(pageId: String): Flow<OcrResultEntity?>

    @Upsert
    suspend fun upsert(result: OcrResultEntity)

    @Query("DELETE FROM ocr_result WHERE pageId = :pageId")
    suspend fun deleteForPage(pageId: String)
}

/** Version snapshots (FR-PDF-008). */
@Dao
interface VersionDao {
    @Query("SELECT * FROM version WHERE documentId = :documentId ORDER BY createdAt DESC")
    suspend fun forDocument(documentId: String): List<VersionEntity>

    @Query("SELECT * FROM version WHERE id = :id")
    suspend fun get(id: String): VersionEntity?

    @Query("SELECT * FROM version ORDER BY createdAt ASC")
    suspend fun all(): List<VersionEntity>

    /** The bytes every version takes, in one query: the total the retention setting shows (no row is read). */
    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM version")
    suspend fun totalBytes(): Long

    /** The ids of the documents that have at least one version, without reading the version rows. */
    @Query("SELECT DISTINCT documentId FROM version")
    suspend fun documentIds(): List<String>

    @Insert
    suspend fun insert(version: VersionEntity)

    @Query("DELETE FROM version WHERE id = :id")
    suspend fun delete(id: String)
}

/** Saved export presets (FR-PDF-005, Phase 11). */
@Dao
interface ExportPresetDao {
    @Query("SELECT * FROM export_preset ORDER BY isBuiltIn DESC, name ASC")
    fun observeAll(): Flow<List<ExportPresetEntity>>

    @Upsert
    suspend fun upsert(preset: ExportPresetEntity)

    @Query("DELETE FROM export_preset WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteUserPreset(id: String)
}

/** What the barcode mode read (M1 1.7-09). */
@Dao
interface BarcodeScanDao {
    @Query("SELECT * FROM barcode_scan ORDER BY scannedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<BarcodeScanEntity>>

    @Query("SELECT * FROM barcode_scan ORDER BY scannedAt DESC LIMIT 1")
    suspend fun latest(): BarcodeScanEntity?

    /** Every row, for the one-time pass that seals the text of rows written before sealing (FR-SEC-005). */
    @Query("SELECT * FROM barcode_scan")
    suspend fun all(): List<BarcodeScanEntity>

    @Upsert
    suspend fun upsert(scan: BarcodeScanEntity)

    @Query("DELETE FROM barcode_scan WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM barcode_scan")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM barcode_scan")
    suspend fun count(): Int

    /** Drops everything but the newest [keep] rows, so the log cannot grow without bound. */
    @Query(
        "DELETE FROM barcode_scan WHERE id NOT IN " +
            "(SELECT id FROM barcode_scan ORDER BY scannedAt DESC LIMIT :keep)",
    )
    suspend fun trimTo(keep: Int)
}

/** The egress ledger (M1 1.9-02). */
@Dao
interface EgressEntryDao {
    @Insert
    suspend fun insert(entry: EgressEntryEntity)

    @Query("SELECT * FROM egress_entry ORDER BY at DESC, id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<EgressEntryEntity>

    @Query("SELECT COUNT(*) FROM egress_entry WHERE outcome = :outcome")
    suspend fun countOf(outcome: String): Int

    @Query("DELETE FROM egress_entry")
    suspend fun clear()

    /** Drops everything but the newest [keep] rows, so the ledger cannot grow without bound. */
    @Query(
        "DELETE FROM egress_entry WHERE id NOT IN " +
            "(SELECT id FROM egress_entry ORDER BY at DESC, id DESC LIMIT :keep)",
    )
    suspend fun trimTo(keep: Int)
}

/** The fields read off a card or a passport (M1 1.14-03). */
@Dao
interface DocumentFieldsDao {
    @Query("SELECT * FROM document_fields WHERE documentId = :documentId")
    fun observe(documentId: String): Flow<DocumentFieldsEntity?>

    @Query("SELECT * FROM document_fields WHERE documentId = :documentId")
    suspend fun get(documentId: String): DocumentFieldsEntity?

    @Upsert
    suspend fun upsert(row: DocumentFieldsEntity)

    @Query("DELETE FROM document_fields WHERE documentId = :documentId")
    suspend fun delete(documentId: String)
}

/** The values read from a document's text (M1 2.3-02): replaced as a whole each time the document is read. */
@Dao
interface ExtractedFieldDao {
    @Query("SELECT * FROM extracted_field WHERE documentId = :documentId ORDER BY field")
    fun observe(documentId: String): Flow<List<ExtractedFieldEntity>>

    @Query("SELECT * FROM extracted_field WHERE documentId = :documentId ORDER BY field")
    suspend fun get(documentId: String): List<ExtractedFieldEntity>

    @Query("DELETE FROM extracted_field WHERE documentId = :documentId")
    suspend fun deleteFor(documentId: String)

    /** Records the person's settled value and confidence for one field (M6 6.1-01: an accepted or edited date). */
    @Query("UPDATE extracted_field SET value = :value, confidence = :confidence WHERE documentId = :documentId AND field = :field")
    suspend fun setValue(documentId: String, field: String, value: String, confidence: Float)

    @Insert
    suspend fun insertAll(rows: List<ExtractedFieldEntity>)

    /** Replaces the document's values in one transaction, so a reader never sees half of a new set. */
    @Transaction
    suspend fun replaceFor(documentId: String, rows: List<ExtractedFieldEntity>) {
        deleteFor(documentId)
        if (rows.isNotEmpty()) insertAll(rows)
    }
}
