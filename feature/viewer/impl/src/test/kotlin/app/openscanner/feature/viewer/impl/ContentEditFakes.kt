// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.CompressFit
import app.openscanner.core.domain.pdf.ContentEditOutcome
import app.openscanner.core.domain.pdf.MergeRequest
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.domain.pdf.SplitMode
import app.openscanner.core.domain.pdf.SplitOutcome
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** The page tools a content edit uses, scripted by the test; every other operation is not part of this screen. */
internal class FakeContentTools : PdfToolApi {
    var inspectAnswer: PdfOpenResult = PdfOpenResult.Opened(pdfInfo(pages = 2))
    var imagesAnswer: PdfReadResult<List<PdfImageInfo>> = PdfReadResult.Read(emptyList())
    val linesByPage = mutableMapOf<Int, List<PdfTextLine>>()
    var linesAnswer: PdfReadResult<List<PdfTextLine>>? = null

    /** What [editContent] answers; the default is a saved edit whose version was kept. */
    var contentOutcome: ContentEditOutcome = ContentEditOutcome(PdfContentResult.Saved(sizeBytes = 2_000L, wholeFile = false), "version-1")
    val contentCalls = mutableListOf<Pair<String?, List<PdfContentEdit>>>()

    var restoreResult: OsResult<Unit> = OsResult.success(Unit)
    val restoreCalls = mutableListOf<String>()

    override fun pdfDocuments(): Flow<List<Document>> = flowOf(emptyList())

    override suspend fun document(documentId: DocumentId): Document? = null

    override suspend fun inspect(documentId: DocumentId, password: String?): PdfOpenResult = inspectAnswer

    override suspend fun editPages(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
        onProgress: PageProgress?,
    ): OsResult<Unit> = error("not used by the content editor")

    override suspend fun extract(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        pages: List<OutputPage>,
    ): OsResult<Document> = error("not used by the content editor")

    override suspend fun merge(
        requests: List<MergeRequest>,
        title: String,
        bookmarkEachFile: Boolean,
        onProgress: PageProgress?,
    ): OsResult<Document> =
        error("not used by the content editor")

    override suspend fun split(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        mode: SplitMode,
        onProgress: PageProgress?,
    ): OsResult<SplitOutcome> = error("not used by the content editor")

    override suspend fun predictCompression(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression?,
    ): OsResult<Long> = error("not used by the content editor")

    override suspend fun fitToTarget(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        targetBytes: Long,
    ): OsResult<CompressFit> = error("not used by the content editor")

    override suspend fun images(documentId: DocumentId, password: String?): PdfReadResult<List<PdfImageInfo>> = imagesAnswer

    override suspend fun textLines(documentId: DocumentId, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
        linesAnswer ?: PdfReadResult.Read(linesByPage[pageIndex].orEmpty())

    override suspend fun editContent(documentId: DocumentId, password: String?, edits: List<PdfContentEdit>): ContentEditOutcome {
        contentCalls += password to edits
        return contentOutcome
    }

    override suspend fun restoreVersion(documentId: DocumentId, snapshotId: String): OsResult<Unit> {
        restoreCalls += snapshotId
        return restoreResult
    }

    override suspend fun compressInPlace(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
    ): OsResult<Unit> = error("not used by the content editor")

    override suspend fun compress(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        compression: PdfCompression,
        onProgress: PageProgress?,
    ): OsResult<Document> = error("not used by the content editor")

    override suspend fun protect(
        documentId: DocumentId,
        password: String?,
        info: PdfInfo,
        userPassword: String,
        ownerPassword: String,
        permissions: PdfPermissions,
        onProgress: PageProgress?,
    ): OsResult<Document> = error("not used by the content editor")

    override suspend fun unlock(documentId: DocumentId, password: String?, info: PdfInfo, onProgress: PageProgress?): OsResult<Document> =
        error("not used by the content editor")
}

/** The engine's reading copy: [pageCount] pages of 200 by 300 points, drawn as blank tiles. Each open is recorded. */
internal class FakeContentEngine(private val pageCount: Int = 2) : PdfEngine {
    /** The password each open was given, in order; null for an open without one. */
    val openedWith = mutableListOf<String?>()
    val documents = mutableListOf<FakeContentDocument>()

    /** When set, the next open fails with this reason. */
    var failure: PdfOpenFailure? = null

    /** When false, the documents opened from now on cannot draw their pages. */
    var drawable = true

    override suspend fun open(source: PdfSource, password: String?): PdfDocument {
        openedWith += password
        failure?.let { throw PdfOpenException(it) }
        return FakeContentDocument(pageCount).also {
            it.drawable = drawable
            documents += it
        }
    }
}

internal class FakeContentDocument(override val pageCount: Int) : PdfDocument {
    var closed = false

    /** When false, a page cannot be drawn: [renderTile] answers null. */
    var drawable = true

    override suspend fun pageSize(index: Int): PdfSize = PdfSize(200f, 300f)

    override suspend fun pageLabel(index: Int): String = (index + 1).toString()

    override suspend fun outline(): List<PdfOutlineItem> = emptyList()

    override suspend fun links(index: Int): List<PdfLink> = emptyList()

    override suspend fun renderTile(request: TileRequest): RenderedTile? =
        if (!drawable) null else RenderedTile(request.width, request.height, ByteArray(request.width * request.height * 4))

    override suspend fun pageText(index: Int): PdfPageText = PdfPageText.EMPTY

    override suspend fun close() {
        closed = true
    }
}

/** The file's information for a document of [pages] pages, with every permission granted. */
internal fun pdfInfo(pages: Int): PdfInfo = PdfInfo(
    pageCount = pages,
    pages = emptyList(),
    bookmarks = emptyList(),
    encrypted = false,
    permissions = PdfPermissions.ALL,
)

/** A line of text on a page, with its box in points. */
internal fun line(text: String, top: Float, left: Float = 10f, right: Float = 90f, sizePt: Float = 12f) =
    PdfTextLine(text = text, left = left, top = top, right = right, bottom = top + 14f, sizePt = sizePt)

/** A picture the page draws, with its box in points. */
internal fun picture(page: Int, name: String, left: Float = 50f, top: Float = 100f, width: Float = 100f, height: Float = 130f) =
    PdfImageInfo(
        pageIndex = page,
        resourceName = name,
        objectNumber = 5,
        pixelWidth = 600,
        pixelHeight = 800,
        bitsPerComponent = 8,
        components = 3,
        storedBytes = 1_000L,
        displayWidthPt = width,
        displayHeightPt = height,
        leftPt = left,
        topPt = top,
    )

/** The OsError a failed tool call carries, for the tests that script one. */
internal fun failed(key: String): OsResult<Unit> = OsResult.failure(OsError.Failed(key))
