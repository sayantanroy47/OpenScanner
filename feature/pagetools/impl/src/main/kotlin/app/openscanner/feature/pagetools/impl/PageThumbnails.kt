// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * A picture of one page of a PDF, drawn at the width a strip tile or the desk shows it at (A6-010). A picture is a JPEG file in the
 * app's cache, kept while the cache has room. A page with no picture (a blank page, a file that is gone, a password not given, a page
 * the engine cannot draw) is null, and the screen shows paper.
 */
interface PageThumbnails {
    /**
     * The path of the picture of page [pageIndex] of [documentId], [widthPx] wide, drawing it first when it is not kept yet. [password]
     * is the one that opened the file, or null for a file that is not locked. Call it off the main thread.
     */
    suspend fun picture(documentId: DocumentId, password: String?, pageIndex: Int, widthPx: Int): String?

    /**
     * Lets go of the document the drawing keeps open, when the screen that drew with it is gone. A picture drawn later opens it again.
     */
    fun release() {}
}

/**
 * Draws pages with the same engine the viewer reads them with, so a locked file opens with its password and a page is drawn as the
 * viewer draws it. Pictures are keyed by the file's own modification time, so a file that was saved is drawn again, not shown stale.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class PdfPageThumbnails(
    private val context: Context,
    private val documents: DocumentRepository,
    private val engine: PdfEngine,
) : PageThumbnails {
    /**
     * One page is drawn at a time. Each draw opens the file, so a fling across many tiles waits its turn instead of opening the file
     * once per tile at once.
     */
    private val drawing = Mutex()

    /**
     * The document the last draw opened, kept for the next draw of the same file, password and modification time, so a strip of a long
     * document does not open the file once per tile. Touched only while [drawing] is held, so no draw reaches it while it closes.
     */
    private var kept: KeptDocument? = null

    /** Where a release closes the kept document: off the caller, and after any draw in progress. */
    private val releasing = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class KeptDocument(val file: File, val password: String?, val modified: Long, val document: PdfDocument)

    override fun release() {
        releasing.launch { drawing.withLock { closeKept() } }
    }

    override suspend fun picture(documentId: DocumentId, password: String?, pageIndex: Int, widthPx: Int): String? =
        withContext(Dispatchers.IO) {
            if (pageIndex < 0 || widthPx <= 0) return@withContext null
            val file = documents.pdfFile(documentId) ?: return@withContext null
            val folder = File(context.cacheDir, PageThumbnailCache.FOLDER)
            val target = File(folder, PageThumbnailCache.nameOf(documentId.value, file.lastModified(), pageIndex, widthPx))
            hit(target)?.let { return@withContext it }
            drawing.withLock {
                // Another call may have drawn this picture while this one waited for its turn.
                hit(target)?.let { return@withLock it }
                val bitmap = draw(file, password, pageIndex, widthPx) ?: return@withLock null
                try {
                    if (!write(bitmap, folder, target)) return@withLock null
                } finally {
                    bitmap.recycle()
                }
                PageThumbnailCache.trim(folder)
                target.path
            }
        }

    /** The path of [target] when it is kept, after marking it used so the cache keeps what is in use. */
    private fun hit(target: File): String? {
        if (!target.isFile) return null
        target.setLastModified(System.currentTimeMillis())
        return target.path
    }

    /**
     * The document of [file] for a draw: the kept one when it is this file as it is now, else the file opened afresh (the kept one closes
     * first). Null when the file will not open. Called while [drawing] is held.
     */
    private suspend fun documentFor(file: File, password: String?): PdfDocument? {
        val modified = file.lastModified()
        kept?.takeIf { it.file == file && it.password == password && it.modified == modified }?.let { return it.document }
        closeKept()
        val document = try {
            engine.open(PdfSource.FilePath(file), password)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: Exception) {
            return null
        }
        kept = KeptDocument(file, password, modified, document)
        return document
    }

    /** Closes the kept document, once: it is taken off [kept] before it closes. Called while [drawing] is held. */
    private suspend fun closeKept() {
        val gone = kept ?: return
        kept = null
        withContext(NonCancellable) { runCatching { gone.document.close() } }
    }

    /** Draws page [pageIndex] at [widthPx] wide, or null when the file will not open or the page will not draw. Called while [drawing] is held. */
    private suspend fun draw(file: File, password: String?, pageIndex: Int, widthPx: Int): Bitmap? {
        val document = documentFor(file, password) ?: return null
        try {
            if (pageIndex >= document.pageCount) return null
            val size = document.pageSize(pageIndex)
            if (size.width <= 0f || size.height <= 0f) return null
            val scale = widthPx / size.width
            val heightPx = (size.height * scale).roundToInt().coerceAtLeast(1)
            val tile = document.renderTile(TileRequest(pageIndex, scale, 0, 0, widthPx, heightPx)) ?: return null
            return createBitmap(tile.width, tile.height).apply {
                copyPixelsFromBuffer(ByteBuffer.wrap(tile.rgba))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            // A document that fails to draw is let go, so the next draw opens the file afresh rather than reusing it.
            closeKept()
            return null
        }
    }

    /** Writes [bitmap] to [target] as a JPEG, through a part file so a half-written picture is never read. False when it could not be written. */
    private fun write(bitmap: Bitmap, folder: File, target: File): Boolean = runCatching {
        folder.mkdirs()
        val part = File(folder, target.name + PART_SUFFIX)
        val written = part.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        if (!written || !part.renameTo(target)) {
            part.delete()
            false
        } else {
            true
        }
    }.getOrDefault(false)

    private companion object {
        const val PART_SUFFIX = ".part"
        const val JPEG_QUALITY = 85
    }
}

/**
 * The folder of page pictures and the room they may take. The least recently used pictures go first, so a page in use stays and an
 * old one is drawn again when it is next shown.
 */
internal object PageThumbnailCache {
    /** The folder under the app's cache directory. */
    const val FOLDER = "page-thumbnails"

    /** Room for the pictures: about a few hundred pages at tile and desk sizes. */
    const val BUDGET_BYTES = 48L * 1024 * 1024

    /** One picture in the folder: its name, its size, and when it was last shown. */
    data class Entry(val name: String, val bytes: Long, val lastUsed: Long)

    /**
     * The file name of the picture of one page: the document, the file's own modification time (so a saved file is a new picture), the
     * page and the width. The document id is kept to letters, digits and dashes so the name is safe on any file system.
     */
    fun nameOf(documentId: String, fileTime: Long, pageIndex: Int, widthPx: Int): String {
        val safeId = documentId.filter { it.isLetterOrDigit() || it == '-' }
        return "$safeId-$fileTime-$pageIndex-$widthPx.jpg"
    }

    /**
     * The names that must go, least recently used first, so what stays fits in [budgetBytes]. Nothing goes while the pictures fit.
     * Pure, so the rule is tested on the JVM.
     */
    fun overBudget(pictures: List<Entry>, budgetBytes: Long): List<String> {
        var total = pictures.sumOf { it.bytes }
        if (total <= budgetBytes) return emptyList()
        val gone = ArrayList<String>()
        for (picture in pictures.sortedBy { it.lastUsed }) {
            if (total <= budgetBytes) break
            gone += picture.name
            total -= picture.bytes
        }
        return gone
    }

    /** Deletes the least recently used pictures of [folder] until they fit [budgetBytes]. Part files are left to their writer. */
    fun trim(folder: File, budgetBytes: Long = BUDGET_BYTES) {
        val files = folder.listFiles { file -> file.isFile && file.name.endsWith(".jpg") } ?: return
        val entries = files.map { Entry(it.name, it.length(), it.lastModified()) }
        for (name in overBudget(entries, budgetBytes)) File(folder, name).delete()
    }
}

/**
 * The quarter turns (clockwise) a page shows beyond the way its file shows it. A page's [rotation] is what it shows; [fileRotation] is
 * the rotation its file gives it, which its picture already has. Pure, so the arithmetic is tested on the JVM.
 */
internal fun shownQuarterTurns(rotation: Int, fileRotation: Int): Int {
    val degrees = ((rotation - fileRotation) % FULL_TURN + FULL_TURN) % FULL_TURN
    return degrees / QUARTER_TURN
}

private const val FULL_TURN = 360
private const val QUARTER_TURN = 90
