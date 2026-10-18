// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.pdf.PdfReadingState
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfReadingPosition
import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.viewer.PdfAdvancedDocument
import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfInspection
import app.openscanner.engine.pdf.viewer.PdfLayer
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfPageUsage
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File

/**
 * A library in memory: the documents' titles, the PDF file each one has, the copies an edit makes, and what was recorded about
 * the edits. Every member of [ViewerLibrary] is here, so a test that needs one of them does not have to write it again.
 */
internal open class FakeViewerLibrary(
    var file: File? = null,
    private val titles: Map<DocumentId, String> = emptyMap(),
    var trim: Boolean = false,
) : ViewerLibrary {
    /** The copy [editCopy] hands out; null makes the copy fail. */
    var copyOnEdit: File? = null
    var snapshotOk: Boolean = true
    var replaceOk: Boolean = true
    var styles: RecentStyles = RecentStyles()

    val snapshots = mutableListOf<String>()
    val replacements = mutableListOf<Pair<File, Int>>()
    val discarded = mutableListOf<File>()

    override suspend fun title(id: DocumentId): String? = titles[id] ?: "Fixture"

    override suspend fun document(id: DocumentId): Document? = null

    override suspend fun pdfFile(id: DocumentId): File? = file

    override suspend fun viewMode(id: DocumentId): PdfViewMode = PdfViewMode.CONTINUOUS

    override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) = Unit

    override suspend fun snapshotBeforeChange(id: DocumentId, tool: String): Boolean = snapshotPdf(id, tool)

    override fun fileChanges(id: DocumentId): Flow<Unit> = emptyFlow()

    override suspend fun annotationStyles(): RecentStyles = styles

    override suspend fun saveAnnotationStyles(styles: RecentStyles) {
        this.styles = styles
    }

    override suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean {
        snapshots += reason
        return snapshotOk
    }

    override suspend fun editCopy(id: DocumentId): File? = copyOnEdit

    override suspend fun replacePdf(id: DocumentId, edited: File, pageCount: Int): Boolean {
        replacements += edited to pageCount
        return replaceOk
    }

    override suspend fun discardEditCopy(copy: File) {
        discarded += copy
    }

    override suspend fun trimMargins(id: DocumentId): Boolean = trim

    override suspend fun setTrimMargins(id: DocumentId, trim: Boolean) {
        this.trim = trim
    }

    override suspend fun reading(id: DocumentId): PdfReadingState = PdfReadingState.DEFAULT

    override suspend fun setTheme(id: DocumentId, theme: PdfReadingTheme) = Unit

    override suspend fun setKeepAwake(id: DocumentId, keepAwake: Boolean) = Unit

    override suspend fun savePosition(id: DocumentId, position: PdfReadingPosition) = Unit

    override suspend fun rememberedPassword(key: String): String? = null

    override suspend fun rememberPassword(key: String, password: String) = Unit

    override suspend fun forgetPassword(key: String) = Unit
}

/**
 * A PDF at the document seam: its embedded files as a list the edits change, and the calls made on it, in order. [addResult] and
 * [saveResult] make the engine refuse an add or the final save.
 */
internal class FakeEditableDocument(
    val files: MutableList<PdfAttachment>,
    val addResult: Boolean = true,
    val saveResult: Boolean = true,
) : PdfDocument, PdfAdvancedDocument {
    val log = mutableListOf<String>()

    override val pageCount: Int get() = PAGES

    override suspend fun pageSize(index: Int): PdfSize = PdfSize(612f, 792f)

    override suspend fun pageLabel(index: Int): String = (index + 1).toString()

    override suspend fun outline(): List<PdfOutlineItem> = emptyList()

    override suspend fun links(index: Int): List<PdfLink> = emptyList()

    override suspend fun renderTile(request: TileRequest): RenderedTile? = null

    override suspend fun pageText(index: Int): PdfPageText = PdfPageText.EMPTY

    override suspend fun close() {
        log += "close"
    }

    override suspend fun inspection(): PdfInspection = throw UnsupportedOperationException("not read by these tests")

    override suspend fun layers(): List<PdfLayer> = emptyList()

    override suspend fun setLayerVisible(index: Int, visible: Boolean) = Unit

    override suspend fun attachments(): List<PdfAttachment> = files.mapIndexed { index, file -> file.copy(index = index) }

    override suspend fun attachmentBytes(index: Int): ByteArray? =
        files.getOrNull(index)?.let { "bytes of ${it.name}".toByteArray(Charsets.UTF_8) }

    override suspend fun addAttachment(name: String, mimeType: String, bytes: ByteArray): Boolean {
        log += "add:$name"
        if (!addResult) return false
        files += PdfAttachment(index = files.size, name = name, mimeType = mimeType, size = bytes.size.toLong())
        return true
    }

    override suspend fun deleteAttachment(index: Int): Boolean {
        log += "delete:$index"
        if (index !in files.indices) return false
        files.removeAt(index)
        return true
    }

    override suspend fun saveEditsInPlace(): Boolean {
        log += "save"
        return saveResult
    }

    override suspend fun pageUsage(index: Int): PdfPageUsage = PdfPageUsage(page = index, images = 0, fonts = emptyList())

    companion object {
        const val PAGES: Int = 3
    }
}

/**
 * An engine that opens the given documents in order, one per open; the last one is opened again for every open after it. The
 * [opened] list records each source it was asked for, so a test can see how many opens happened and of which file.
 */
internal class FakeEditEngine(private vararg val documents: PdfDocument) : PdfEngine {
    val opened = mutableListOf<PdfSource>()
    private var next = 0

    override suspend fun open(source: PdfSource, password: String?): PdfDocument {
        opened += source
        val document = documents[minOf(next, documents.lastIndex)]
        next++
        return document
    }
}
