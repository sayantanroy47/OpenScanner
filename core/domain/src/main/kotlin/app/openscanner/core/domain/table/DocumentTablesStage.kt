// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.table

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.table.RulingDetector
import app.openscanner.engine.ocr.table.TableCodec
import app.openscanner.engine.ocr.table.TableDocument
import app.openscanner.engine.ocr.table.TableStructure
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * A table page's rows and columns, found from its text and its lines and kept with the page (M1 1.22-01, 1.22-02).
 *
 * It runs at the end of the document pipeline for a document made in Table mode, after every page has been read, because it
 * needs the words and their boxes. The page's picture is looked at once more, for the lines that draw the grid
 * ([RulingDetector]); with those the cells are exact, without them they are inferred from where the words sit
 * ([TableStructure]). The result is `table.json` beside the page's text.
 *
 * **A person's corrections outrank a new reading.** A page whose table was edited is never read again; one that was not is read
 * again only when its picture has changed since (the crop, the turn, the filter), so the cells always describe the page that is
 * shown.
 */
class DocumentTablesStage(
    private val documents: DocumentRepository,
    private val ocr: OcrJob,
    private val fileStore: FileStore,
    private val codec: PixelCodec,
    private val dispatchers: AppDispatchers,
) {
    /** Reads the tables of [documentId]'s pages when it is a table document. True when any page was (re)read. */
    suspend fun run(documentId: DocumentId): Boolean {
        val document = documents.document(documentId) ?: return false
        if (document.docType != DocumentType.TABLE) return false
        var any = false
        for (page in documents.pages(documentId)) {
            if (recognizeIfNeeded(page) != null) any = true
        }
        return any
    }

    /** The recorded tables of [page], or null when there are none or the record is unreadable. */
    suspend fun tablesOf(page: Page): TableDocument? = withContext(dispatchers.io) {
        val file = fileStore.tableFile(page.documentId, page.id)
        if (!file.isFile) return@withContext null
        runCatching { file.readText() }.getOrNull()?.let(TableCodec::decode)
    }

    /**
     * The tables of [page] as its picture is now: the record, read again first when the picture changed after it was written (a
     * crop, a turn, a filter) and no person has edited it. The table screen opens with this, so it never shows the grid of an
     * older picture while the background read is still waiting (R08c-006).
     */
    suspend fun currentTablesOf(page: Page): TableDocument? = recognizeIfNeeded(page) ?: tablesOf(page)

    /**
     * The tables of [page], read now: from its text and its lines. Replaces what was recorded, **including a person's edits**,
     * so only a person asking for it ("read the table again") calls this with [force].
     */
    suspend fun recognize(page: Page, force: Boolean = true): TableDocument? = withContext(dispatchers.io) {
        if (!force && tablesOf(page)?.userEdited == true) return@withContext tablesOf(page)
        val text = ocr.readRecorded(page) ?: ocr.recognize(page).getOrNull() ?: return@withContext null
        val ruling = rulingOf(page)
        // Every table on the page, top to bottom (M1 1.22-01).
        val record = TableDocument(pageId = page.id.value, tables = TableStructure.recognizeAll(text, ruling))
        save(page, record)
        record
    }

    /**
     * Keeps [record] for [page]; a person's edit passes `userEdited = true`.
     *
     * Writes go one at a time, in the order they reach the lock. Two writes of one table in flight could otherwise finish in
     * either order and leave the older snapshot on disk.
     */
    suspend fun save(page: Page, record: TableDocument) = writes.withLock {
        withContext(dispatchers.io) {
            fileStore.writeText(fileStore.tableFile(page.documentId, page.id), TableCodec.encode(record))
        }
    }

    private val writes = Mutex()

    private suspend fun recognizeIfNeeded(page: Page): TableDocument? {
        val existing = tablesOf(page)
        if (existing?.userEdited == true) return null
        val render = File(page.renderPath ?: page.originalPath)
        val current = existing != null && withContext(dispatchers.io) {
            fileStore.tableFile(page.documentId, page.id).lastModified() >= render.lastModified()
        }
        if (current) return null
        return recognize(page, force = false)
    }

    /** The lines that draw a grid on [page]'s picture, found on a copy no bigger than [LOOK_EDGE] on its long side. */
    private fun rulingOf(page: Page): app.openscanner.engine.ocr.table.Ruling? {
        val bytes = runCatching { File(page.renderPath ?: page.originalPath).readBytes() }.getOrNull() ?: return null
        // Decoded at the size it is read at: a full-size page (a 50-megapixel photograph) is never held in memory for a grid of lines.
        val image = codec.decode(bytes, LOOK_EDGE) ?: return null
        val grey = shrunkGrey(image)
        return RulingDetector.detect(grey.first, grey.second, grey.third)
    }

    /** The picture as one byte of grey a pixel, shrunk by whole-number box averages until its long side is at most [LOOK_EDGE]. */
    private fun shrunkGrey(image: PixelImage): Triple<ByteArray, Int, Int> {
        val step = max(1, (max(image.width, image.height) + LOOK_EDGE - 1) / LOOK_EDGE)
        val w = image.width / step
        val h = image.height / step
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0
                for (dy in 0 until step) for (dx in 0 until step) sum += image.grey(x * step + dx, y * step + dy)
                out[y * w + x] = (sum / (step * step)).toByte()
            }
        }
        return Triple(out, w, h)
    }

    private companion object {
        const val LOOK_EDGE = 1800
    }
}
