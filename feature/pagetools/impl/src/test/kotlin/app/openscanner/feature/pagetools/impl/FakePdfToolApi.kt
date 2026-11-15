// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.CompressFit
import app.openscanner.core.domain.pdf.ContentEditOutcome
import app.openscanner.core.domain.pdf.MergeRequest
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.domain.pdf.SplitMode
import app.openscanner.core.domain.pdf.SplitOutcome
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfTextLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlin.time.Instant

/** A PDF document for a test, with the given id and title. */
fun testDocument(id: String, title: String = "Document $id", sizeBytes: Long = 4_096L) = Document(
    id = DocumentId(id),
    kind = DocumentKind.PDF,
    title = title,
    sizeBytes = sizeBytes,
    createdAt = Instant.fromEpochMilliseconds(0),
    updatedAt = Instant.fromEpochMilliseconds(0),
)

/** What a file with [pages] pages looks like to the editor, each page [rotation] degrees turned. */
fun testInfo(
    pages: Int,
    rotation: Int = 0,
    bookmarks: List<PdfBookmark> = emptyList(),
    encrypted: Boolean = false,
) = PdfInfo(
    pageCount = pages,
    pages = List(pages) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = rotation) },
    bookmarks = bookmarks,
    encrypted = encrypted,
    permissions = PdfPermissions.ALL,
)

/**
 * A test double for [PdfToolApi]. Each operation records what it was asked and answers with what the test set up, so a
 * ViewModel can be driven and checked without a library, a file or the native engine.
 */
class FakePdfToolApi : PdfToolApi {
    private val library = MutableStateFlow<List<Document>>(emptyList())
    val documents = mutableMapOf<DocumentId, Document>()

    /** What [inspect] answers for a document and the password it was given. */
    var inspectAnswer: (DocumentId, String?) -> PdfOpenResult = { _, _ -> PdfOpenResult.Opened(testInfo(1)) }

    var editPagesResult: OsResult<Unit> = OsResult.success(Unit)
    val editPagesCalls = mutableListOf<Triple<DocumentId, String?, List<OutputPage>>>()

    var mergeResult: OsResult<Document> = OsResult.success(testDocument("merged", "Merged"))
    val mergeCalls = mutableListOf<Triple<List<MergeRequest>, String, Boolean>>()

    var splitResult: OsResult<SplitOutcome> = OsResult.success(SplitOutcome(emptyList(), emptyList()))
    val splitCalls = mutableListOf<SplitMode>()

    var predictedBytes: Long = 1_234L
    val predictCalls = mutableListOf<PdfCompression?>()

    var fitResult: OsResult<CompressFit> = OsResult.success(CompressFit.Fits(PdfCompression(150, 75), 900L))
    val fitCalls = mutableListOf<Long>()

    var compressResult: OsResult<Document> = OsResult.success(testDocument("compressed", "Compressed"))
    val compressCalls = mutableListOf<PdfCompression>()

    /** The progress the compress reports (pages written, of the total) before it returns; null reports none. */
    var compressProgress: Pair<Int, Int>? = null

    var protectResult: OsResult<Document> = OsResult.success(testDocument("protected", "Protected"))
    val protectCalls = mutableListOf<ProtectCall>()

    var unlockResult: OsResult<Document> = OsResult.success(testDocument("unlocked", "Unlocked"))
    val unlockCalls = mutableListOf<Pair<DocumentId, String?>>()

    data class ProtectCall(
        val documentId: DocumentId,
        val password: String?,
        val userPassword: String,
        val ownerPassword: String,
        val permissions: PdfPermissions,
    )

    /** Makes [document] known to the library and to [document] lookups. */
    fun add(document: Document) {
        documents[document.id] = document
        library.value = documents.values.toList()
    }

    override fun pdfDocuments(): Flow<List<Document>> = library

    override suspend fun document(documentId: DocumentId): Document? = documents[documentId]

    override suspend fun inspect(documentId: DocumentId, password: String?): PdfOpenResult =
        inspectAnswer(documentId, password)

    override suspend fun editPages(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Unit> {
        editPagesCalls += Triple(documentId, password, pages)
        return editPagesResult
    }

    override suspend fun merge(
        requests: List<MergeRequest>,
        title: String,
        bookmarkEachFile: Boolean,
        onProgress: PageProgress?,
    ): OsResult<Document> {
        mergeCalls += Triple(requests, title, bookmarkEachFile)
        return mergeResult
    }

    override suspend fun split(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        mode: SplitMode,
        onProgress: PageProgress?,
    ): OsResult<SplitOutcome> {
        splitCalls += mode
        return splitResult
    }

    override suspend fun predictCompression(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression?,
    ): OsResult<Long> {
        predictCalls += compression
        return OsResult.success(predictedBytes)
    }

    override suspend fun fitToTarget(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        targetBytes: Long,
    ): OsResult<CompressFit> {
        fitCalls += targetBytes
        return fitResult
    }

    override suspend fun compress(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Document> {
        compressCalls += compression
        compressProgress?.let { (done, total) -> onProgress?.invoke(done, total) }
        return compressResult
    }

    override suspend fun protect(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        userPassword: String,
        ownerPassword: String,
        permissions: PdfPermissions,
        onProgress: PageProgress?,
    ): OsResult<Document> {
        protectCalls += ProtectCall(documentId, password, userPassword, ownerPassword, permissions)
        return protectResult
    }

    var extractResult: OsResult<Document> = OsResult.success(testDocument("extracted", "Extracted"))
    val extractCalls = mutableListOf<List<OutputPage>>()

    override suspend fun extract(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
    ): OsResult<Document> {
        extractCalls += pages
        return extractResult
    }

    override suspend fun unlock(documentId: DocumentId, password: String?, info: PdfInfo, onProgress: PageProgress?): OsResult<Document> {
        unlockCalls += documentId to password
        return unlockResult
    }

    /** What [images] answers: the images the document's pages draw. */
    var imagesAnswer: PdfReadResult<List<PdfImageInfo>> = PdfReadResult.Read(emptyList())
    val imagesCalls = mutableListOf<Pair<DocumentId, String?>>()

    override suspend fun images(documentId: DocumentId, password: String?): PdfReadResult<List<PdfImageInfo>> {
        imagesCalls += documentId to password
        return imagesAnswer
    }

    var textLinesAnswer: PdfReadResult<List<PdfTextLine>> = PdfReadResult.Read(emptyList())

    override suspend fun textLines(documentId: DocumentId, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
        textLinesAnswer

    /** What [editContent] answers. */
    var contentOutcome: ContentEditOutcome = ContentEditOutcome(PdfContentResult.Saved(sizeBytes = 2_000L, wholeFile = false), "snapshot-1")
    val contentCalls = mutableListOf<List<PdfContentEdit>>()

    override suspend fun editContent(documentId: DocumentId, password: String?, edits: List<PdfContentEdit>): ContentEditOutcome {
        contentCalls += edits
        return contentOutcome
    }

    var restoreResult: OsResult<Unit> = OsResult.success(Unit)
    val restoreCalls = mutableListOf<String>()

    override suspend fun restoreVersion(documentId: DocumentId, snapshotId: String): OsResult<Unit> {
        restoreCalls += snapshotId
        return restoreResult
    }

    var inPlaceResult: OsResult<Unit> = OsResult.success(Unit)
    val inPlaceCalls = mutableListOf<PdfCompression>()

    /** When set, an in-place write reports one page of four and then waits here, so a test can stop it part way. */
    var inPlaceGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override suspend fun compressInPlace(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Unit> {
        onProgress?.invoke(1, 4)
        inPlaceGate?.await()
        return compressInPlace(documentId, password, info, compression)
    }

    override suspend fun compressInPlace(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
    ): OsResult<Unit> {
        inPlaceCalls += compression
        return inPlaceResult
    }
}
