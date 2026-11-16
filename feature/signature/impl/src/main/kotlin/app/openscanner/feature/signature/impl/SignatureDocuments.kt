// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.data.document.DocumentFileChanges
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import app.openscanner.engine.signature.PageLine
import app.openscanner.engine.signature.RuledLineDetector
import app.openscanner.engine.signature.SignatureBitmap
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.ceil

/** What finalising needs from the placements and the library: the pending placements, and each signature's sealed PNG. */
interface SignaturePlacementStore {
    suspend fun placements(documentId: DocumentId): List<SignaturePlacementRecord>

    /** The PNG of a library entry, or null when it has been removed. */
    suspend fun picture(assetId: String): ByteArray?

    /** Drops the document's pending placements, once they are in the file. */
    suspend fun clear(documentId: DocumentId)
}

/** What the signature feature needs from documents: where a document's PDF is, and a version to fall back to. */
interface DocumentFiles {
    /** The PDF file of a document, or null when there is none to write into. */
    suspend fun pdfFile(documentId: DocumentId): File?

    /** Keeps a version of the document before it changes; false when the version could not be kept. */
    suspend fun snapshot(documentId: DocumentId, reason: String): Boolean

    /**
     * The file was written over: the library's cover and size follow the new pages, and an open viewer reads them again. [cover] is
     * the JPEG of the new first page, or null to keep the cover it has.
     */
    suspend fun written(documentId: DocumentId, cover: ByteArray?)
}

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class RepositorySignaturePlacementStore(
    private val signatures: SignatureRepository,
) : SignaturePlacementStore {
    override suspend fun placements(documentId: DocumentId): List<SignaturePlacementRecord> =
        signatures.placements(documentId)

    override suspend fun picture(assetId: String): ByteArray? = signatures.picture(assetId)

    override suspend fun clear(documentId: DocumentId) = signatures.clearPlacements(documentId)
}

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class DocumentRepositoryFiles(
    private val documents: DocumentRepository,
    private val changes: DocumentFileChanges,
) : DocumentFiles {
    override suspend fun pdfFile(documentId: DocumentId): File? = documents.pdfFile(documentId)

    /** The version of a PDF is a copy of its file as it is now (FR-PDF-008, FR-LIB-012), taken through the one versioning service. */
    override suspend fun snapshot(documentId: DocumentId, reason: String): Boolean =
        documents.documentVersions.snapshotPdf(documentId.value, reason) != null

    override suspend fun written(documentId: DocumentId, cover: ByteArray?) {
        documents.refreshPdfCover(documentId, cover)
        changes.publish(documentId)
    }
}

/**
 * The ruled lines of one page of an open document, found from a render of the page (M3 3.4, FR-SIG-003: snap to signature lines).
 *
 * The reader opens the document once, renders each page it is asked about at [RENDER_SCALE] pixels a point, and keeps the lines it
 * found. A page that cannot be rendered has no lines, so a signature then simply does not snap. Close it when the overlay goes.
 */
class PageRuleReader private constructor(
    private val document: PdfDocument,
) {
    private val cache = HashMap<Int, List<PageLine>>()

    /**
     * One look at the document at a time. A placement and a drag that ends just after it ask for rules from two coroutines on the
     * default dispatcher; unguarded they shared the cache map and rendered on the document at once, and a close could free the
     * document under a render.
     */
    private val lock = Mutex()
    private var closed = false

    /** The rules on [page] in points from its top-left corner, found once and then kept. Empty once the reader is closed. */
    suspend fun lines(page: Int, pageWidthPt: Float, pageHeightPt: Float): List<PageLine> = lock.withLock {
        if (closed) return@withLock emptyList()
        cache[page]?.let { return@withLock it }
        val found = try {
            find(page, pageWidthPt, pageHeightPt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            emptyList()
        }
        cache[page] = found
        found
    }

    /** Releases the document, after any look in progress. The reader finds no more rules afterwards. */
    suspend fun close() {
        lock.withLock {
            if (closed) return@withLock
            closed = true
            cache.clear()
            document.close()
        }
    }

    private suspend fun find(page: Int, pageWidthPt: Float, pageHeightPt: Float): List<PageLine> {
        if (pageWidthPt <= 0f || pageHeightPt <= 0f) return emptyList()
        // One scale for both axes, lowered when the page would need a render larger than the limit.
        val scale = minOf(RENDER_SCALE, MAX_RENDER_PX / pageWidthPt, MAX_RENDER_PX / pageHeightPt)
        val width = ceil(pageWidthPt * scale).toInt().coerceIn(1, MAX_RENDER_PX)
        val height = ceil(pageHeightPt * scale).toInt().coerceIn(1, MAX_RENDER_PX)
        val tile = document.renderTile(TileRequest(page = page, scale = scale, left = 0, top = 0, width = width, height = height))
            ?: return emptyList()
        val picture = SignatureBitmap.fromRgba(tile.width, tile.height, tile.rgba)
        return RuledLineDetector.horizontalLines(picture).map { line ->
            PageLine(
                leftPt = line.left / scale,
                rightPt = line.right / scale,
                // The rule's lowest row is the pixel above its bottom edge.
                yPt = (line.bottom + 1) / scale,
            )
        }
    }

    companion object {
        /** Pixels per point of the render the rules are found on: enough to see a hairline, cheap enough to do on a phone. */
        const val RENDER_SCALE: Float = 1.5f

        /** The widest and tallest render, in pixels. A page is never rendered larger than this to find a line. */
        const val MAX_RENDER_PX: Int = 1200

        /** Opens the document [file] for finding its rules. Throws when the engine cannot read the file. */
        suspend fun open(engine: PdfEngine, file: File): PageRuleReader = PageRuleReader(engine.open(PdfSource.FilePath(file)))
    }
}
