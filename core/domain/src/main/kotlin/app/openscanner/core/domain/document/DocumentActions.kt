// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import androidx.core.graphics.scale
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PageQuality
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.SourceMode
import app.openscanner.engine.imaging.LumaImage
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The document use cases (ARD 5.1 core:domain).
 *
 * ViewModels call these and nothing else: naming, default titles, snapshot policies and the
 * undo-friendly ordering of destructive work all live here, so two screens cannot drift apart.
 */
class DocumentActions(
    private val repository: DocumentRepository,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Creates a document with the default name for its source.
     *
     * The name is a real sentence ("Scan 7 Oct 2026 14:05") rather than "Untitled", because a
     * library of untitled documents is unusable and renaming is optional (FR-LIB-005).
     */
    suspend fun create(
        sourceMode: SourceMode = SourceMode.DOCUMENT,
        docType: DocumentType = DocumentType.UNKNOWN,
        title: String? = null,
        isDraft: Boolean = false,
    ): Document = repository.create(
        title = title ?: defaultTitle(docType, sourceMode),
        sourceMode = sourceMode,
        docType = docType,
        isDraft = isDraft,
    )

    /** Creates the draft a capture session writes into from its first frame (FR-CAP-011). */
    suspend fun startDraft(sourceMode: SourceMode, docType: DocumentType): Document =
        create(sourceMode = sourceMode, docType = docType, isDraft = true)

    /** What [inspectCapture] found: the quality flags and the thumbnail it wrote, if it could. */
    data class CaptureInspection(val qualityFlags: Int, val thumbnailPath: String?)

    /**
     * Looks at a captured page once: records what is wrong with it, if anything (FR-CAP-008), and writes its
     * thumbnail (M1 1.4-15). One decode serves both, which matters because the decode is the expensive part.
     *
     * The page is decoded upright at a bounded size, so a 48 MP capture is checked on an 800-pixel picture and
     * the work stays well under a second. The answer is stored on the page, which is what lets the tray offer a
     * retake and remember that the user said no. A page that cannot be read reports nothing wrong: a failed
     * check must never invent a problem.
     *
     * @return the [app.openscanner.core.model.QualityFlag] bits found, 0 when none
     */
    suspend fun inspectCapture(pageId: PageId): CaptureInspection = withContext(dispatchers.default) {
        val nothing = CaptureInspection(0, null)
        val page = repository.page(pageId) ?: return@withContext nothing
        val bitmap = UprightBitmap.decode(java.io.File(page.originalPath).readBytes(), PageQuality.ANALYSIS_EDGE)
            ?: return@withContext nothing
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val luma = ByteArray(pixels.size) { index ->
                val c = pixels[index]
                // Rec. 601 luma, in integers: one multiply-add per channel and no floating point per pixel.
                (
                    (
                        (c shr RED_SHIFT and BYTE) * LUMA_R + (c shr GREEN_SHIFT and BYTE) * LUMA_G +
                            (c and BYTE) * LUMA_B
                    ) shr LUMA_SHIFT
                ).toByte()
            }
            val quad = page.recipe.quad
            val flags = PageQuality.assess(
                frame = LumaImage(bitmap.width, bitmap.height, luma),
                quad = quad ?: Quad.FULL,
                pageFound = quad != null && quad != Quad.FULL,
            )
            repository.setQuality(pageId, flags)
            val thumbnail = thumbnailJpeg(bitmap, quad)?.let { repository.writeThumbnail(pageId, it) }
            CaptureInspection(flags, thumbnail)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The page, cropped to where it was found and shrunk to [THUMBNAIL_EDGE], as JPEG bytes.
     * The crop is the quad's bounding box: a thumbnail shows the page, not the desk around it.
     */
    private fun thumbnailJpeg(source: android.graphics.Bitmap, quad: Quad?): ByteArray? = runCatching {
        val box = (quad ?: Quad.FULL).points
        val left = (box.minOf { it.x } * source.width).toInt().coerceIn(0, source.width - 1)
        val top = (box.minOf { it.y } * source.height).toInt().coerceIn(0, source.height - 1)
        val right = (box.maxOf { it.x } * source.width).toInt().coerceIn(left + 1, source.width)
        val bottom = (box.maxOf { it.y } * source.height).toInt().coerceIn(top + 1, source.height)
        val cropped = android.graphics.Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        val scale = THUMBNAIL_EDGE.toFloat() / maxOf(cropped.width, cropped.height)
        val small = if (scale < 1f) {
            cropped.scale(
                (cropped.width * scale).toInt().coerceAtLeast(1),
                (cropped.height * scale).toInt().coerceAtLeast(1),
            )
        } else {
            cropped
        }
        java.io.ByteArrayOutputStream().use { out ->
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, out)
            out.toByteArray()
        }
    }.getOrNull()

    /** The user said a flagged page is fine (FR-CAP-008). */
    suspend fun dismissQuality(pageId: PageId) = repository.dismissQuality(pageId)

    /** Turns a draft into a real library document once the user finishes the session. */
    suspend fun finishDraft(documentId: DocumentId): OsResult<Unit> = repository.setDraft(documentId, false)

    suspend fun rename(documentId: DocumentId, title: String): OsResult<Unit> =
        if (title.isBlank()) {
            OsResult.failure(OsError.Failed("error_title_empty"))
        } else {
            repository.rename(documentId, title)
        }

    /**
     * Trashes a document. It stays restorable for 30 days and no file is touched, so the undo
     * snackbar is a single row update (FR-LIB-006, FR-UX-005).
     */
    suspend fun trash(documentId: DocumentId): OsResult<Unit> = repository.trash(documentId)

    suspend fun restore(documentId: DocumentId): OsResult<Unit> = repository.restore(documentId)

    /** Permanently deletes a document. The UI confirms first: this one is irreversible. */
    suspend fun purge(documentId: DocumentId): OsResult<Unit> {
        repository.snapshot(documentId, reason = "purge").getOrNull()
        return repository.purge(documentId)
    }

    /** Empties the trash, purging everything whose retention has expired. */
    suspend fun purgeExpired(now: Instant = Clock.System.now()): Int =
        withContext(dispatchers.io) {
            val cutoff = now.minus(Document.TRASH_RETENTION).toEpochMilliseconds()
            val expired = repository.expiredTrash(cutoff)
            expired.forEach { document -> repository.purge(document.id) }
            expired.size
        }

    // ---------------------------------------------------------------- pages

    suspend fun deletePage(pageId: PageId): OsResult<Unit> {
        val page = repository.page(pageId) ?: return OsResult.success(Unit)
        repository.snapshot(page.documentId, reason = "delete-page").getOrNull()
        return repository.deletePage(pageId)
    }

    /** Deletes several pages behind one snapshot, so a single undo restores them all. */
    suspend fun deletePages(pageIds: List<PageId>): OsResult<List<Page>> {
        if (pageIds.isEmpty()) return OsResult.success(emptyList())
        val documentId = repository.page(pageIds.first())?.documentId
        if (documentId != null) repository.snapshot(documentId, reason = "delete-pages").getOrNull()
        return repository.deletePages(pageIds)
    }

    suspend fun duplicatePage(pageId: PageId): OsResult<Page> = repository.duplicatePage(pageId)

    suspend fun reorderPages(documentId: DocumentId, orderedIds: List<PageId>): OsResult<Unit> =
        repository.reorderPages(documentId, orderedIds)

    /** Moves one page by [delta] positions; the grid's reorder controls call this. */
    suspend fun movePage(documentId: DocumentId, pageId: PageId, delta: Int): OsResult<Unit> {
        val pages = repository.pages(documentId)
        val from = pages.indexOfFirst { it.id == pageId }
        if (from < 0) return OsResult.failure(OsError.NotFound)
        val to = (from + delta).coerceIn(0, pages.lastIndex)
        if (to == from) return OsResult.success(Unit)
        val reordered = pages.toMutableList().apply { add(to, removeAt(from)) }
        return repository.reorderPages(documentId, reordered.map { it.id })
    }

    suspend fun rotatePage(pageId: PageId, degrees: Int): OsResult<Unit> {
        val page = repository.page(pageId) ?: return OsResult.failure(OsError.NotFound)
        val rotation = ((page.recipe.rotation + degrees) % 360 + 360) % 360
        return repository.updateRecipe(pageId, page.recipe.copy(rotation = rotation))
    }

    suspend fun resetPage(pageId: PageId): OsResult<Unit> {
        val page = repository.page(pageId) ?: return OsResult.failure(OsError.NotFound)
        repository.snapshot(page.documentId, reason = "reset-page").getOrNull()
        return repository.updateRecipe(pageId, Recipe())
    }

    /** Restores pages the user just deleted, in their original order. */
    suspend fun restorePages(documents: List<Page>): OsResult<Unit> {
        documents.sortedBy { it.index }.forEach { page -> repository.reinsertPage(page) }
        return OsResult.success(Unit)
    }

    suspend fun snapshot(documentId: DocumentId, reason: String = "manual") =
        repository.snapshot(documentId, reason)

    private fun defaultTitle(docType: DocumentType, sourceMode: SourceMode): String {
        val label = when {
            docType != DocumentType.UNKNOWN -> docType.id.replace('_', ' ')
            sourceMode != SourceMode.DOCUMENT -> sourceMode.id.replace('_', ' ')
            else -> "Scan"
        }
        // The pattern is resolved per call rather than cached in a field: the user can change the
        // system language while the app is running, and a title stamped in the previous locale would
        // be wrong.
        val stamp = DateTimeFormatter
            .ofPattern("d MMM yyyy HH:mm", Locale.getDefault())
            .format(java.time.LocalDateTime.now(ZoneId.systemDefault()))
        return label.replaceFirstChar { it.uppercase() } + " " + stamp
    }
}

private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val BYTE = 0xFF
private const val LUMA_R = 77
private const val LUMA_G = 150
private const val LUMA_B = 29
private const val LUMA_SHIFT = 8
private const val THUMBNAIL_EDGE = 320
private const val THUMBNAIL_QUALITY = 80
