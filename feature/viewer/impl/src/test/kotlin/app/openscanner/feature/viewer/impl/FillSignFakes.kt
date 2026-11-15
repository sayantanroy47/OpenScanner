// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.form.PdfFormDocument
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import java.io.File

/** A "My Profile" and recent-entries library in memory, which records what the session writes into it. */
class FakeFillSignLibrary(
    var profileValues: Map<String, String> = emptyMap(),
    val recents: MutableMap<String, List<String>> = HashMap(),
    var signatureRecords: List<SignatureAssetRecord> = emptyList(),
    val pictures: Map<String, ByteArray> = emptyMap(),
    var scanned: Map<String, ScannedValue> = emptyMap(),
) : FillSignLibrary {
    /** When set, the scanned values are read only once this is completed: a read that is still running. */
    var scanGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override suspend fun scannedValues(): Map<String, ScannedValue> {
        scanGate?.await()
        return scanned
    }

    /** Every batch of overlays a write was asked to draw on the file. */
    val drawn = ArrayList<List<PdfOverlay>>()

    /** The flattened copy the file was replaced with, if it was. */
    var replacedWith: File? = null
    var drawFails: Boolean = false
    var replaceFails: Boolean = false

    /** True when the document is a scan with no PDF copy yet: the writes are then refused as the copy step's business. */
    var scanNeedsCopy: Boolean = false

    override suspend fun needsPdfCopy(id: DocumentId): Boolean = scanNeedsCopy

    override suspend fun profile(): Map<String, String> = profileValues

    override suspend fun saveProfile(values: Map<String, String>) {
        profileValues = values
    }

    override suspend fun recentEntries(fieldName: String): List<String> = recents[fieldName] ?: emptyList()

    override suspend fun saveRecentEntries(fieldName: String, entries: List<String>) {
        recents[fieldName] = entries
    }

    override suspend fun signatures(): List<SignatureAssetRecord> = signatureRecords

    override suspend fun picture(assetId: String): ByteArray? = pictures[assetId]

    override suspend fun flattenedCopyTarget(id: DocumentId): File? = File.createTempFile("flattened", ".pdf")

    /** False makes the version of the file impossible to keep, so no change is written. */
    var versionKept: Boolean = true

    override suspend fun keepVersion(id: DocumentId): Boolean = versionKept

    override suspend fun drawOnFile(id: DocumentId, overlays: List<PdfOverlay>): Boolean {
        if (drawFails || overlays.isEmpty()) return false
        drawn += overlays
        return true
    }

    override suspend fun replaceFile(id: DocumentId, copy: File): Boolean {
        if (replaceFails) return false
        replacedWith = copy
        return true
    }
}

/**
 * A document that is a form, can be annotated and is a PDF: one object, so the session sees the same pages through each of the three
 * interfaces. Every write is recorded, and [refuseWrites] or [refuseAnnotations] makes MuPDF's refusals happen on demand.
 */
class FakeFormPdf(
    pages: Int = 1,
    widgets: List<PdfFormField> = emptyList(),
    private val calculation: List<String> = emptyList(),
    private val xfa: Boolean = false,
) : PdfDocument, PdfFormDocument, PdfAnnotationDocument {
    private val sizes = List(pages) { PdfSize(600f, 800f) }
    private val values = ArrayList(widgets)
    private val marks = ArrayList<PdfAnnotation>()
    private var nextId = 1
    private var dirty = false

    /** Every text value written, as (field id, text). */
    val texts = ArrayList<Pair<Int, String>>()

    /** Every choice written, as (field id, values). */
    val choices = ArrayList<Pair<Int, List<String>>>()

    /** Every tick written, as (field id, checked). */
    val ticks = ArrayList<Pair<Int, Boolean>>()
    var resets: Int = 0
    var saves: Int = 0
    var refuseWrites: Boolean = false
    var refuseAnnotations: Boolean = false

    /** True makes a save fail in a way that is not a MuPDF refusal, such as a document that has closed. */
    var failSaves: Boolean = false
    /** Lets this many annotation writes succeed, then fails the next one in a way that is not a MuPDF refusal, such as a document that has closed. */
    var failAnnotationsUnexpectedlyAfter: Int? = null

    /** True makes reading the fields of a page fail, as a damaged form does. */
    var failReads: Boolean = false

    /** Annotations currently on the document. */
    val annotations: List<PdfAnnotation> get() = marks.toList()

    override val pageCount: Int get() = sizes.size

    override suspend fun pageSize(index: Int): PdfSize = sizes[index]

    override suspend fun pageLabel(index: Int): String = (index + 1).toString()

    override suspend fun outline(): List<PdfOutlineItem> = emptyList()

    override suspend fun links(index: Int): List<PdfLink> = emptyList()

    override suspend fun renderTile(request: TileRequest): RenderedTile? = null

    override suspend fun pageText(index: Int): PdfPageText = PdfPageText(IntArray(0), FloatArray(0))

    /** How many times the document was closed: a document is closed once, when the viewer lets go of it. */
    var closes: Int = 0

    override suspend fun close() {
        closes++
    }

    override suspend fun fields(page: Int): List<PdfFormField> {
        if (failReads) throw IllegalStateException("the form cannot be read")
        return values.filter { it.page == page }
    }

    override suspend fun calculationOrder(): List<String> = calculation

    override suspend fun dynamicXfa(): Boolean = xfa

    override suspend fun setText(page: Int, id: Int, text: String): Boolean {
        if (refuseWrites) return false
        texts += id to text
        replace(id) { it.copy(value = text) }
        return true
    }

    override suspend fun setChoice(page: Int, id: Int, values: List<String>): Boolean {
        if (refuseWrites) return false
        choices += id to values
        replace(id) { it.copy(selected = values, value = values.firstOrNull().orEmpty()) }
        return true
    }

    override suspend fun setChecked(page: Int, id: Int, checked: Boolean): Boolean {
        if (refuseWrites) return false
        ticks += id to checked
        replace(id) { it.copy(checked = checked) }
        return true
    }

    /** Bakes every annotation into the pages: the fake forgets them. False when there is nothing to bake. */
    override suspend fun flatten(): Boolean {
        if (marks.isEmpty()) return false
        marks.clear()
        dirty = true
        return true
    }

    override suspend fun reset(): Boolean {
        resets++
        return true
    }

    override suspend fun flattenInto(destination: File): Boolean {
        destination.writeText("%PDF-flattened")
        return true
    }

    override suspend fun annotations(page: Int): List<PdfAnnotation> = marks.filter { it.page == page }

    override suspend fun add(annotation: PdfAnnotation): PdfAnnotation {
        if (refuseAnnotations) throw PdfAnnotationException("refused")
        val after = failAnnotationsUnexpectedlyAfter
        if (after != null) {
            if (after == 0) throw IllegalStateException("the document is closed")
            failAnnotationsUnexpectedlyAfter = after - 1
        }
        val written = annotation.withId(nextId++)
        marks += written
        dirty = true
        return written
    }

    override suspend fun update(annotation: PdfAnnotation): Boolean = marks.any { it.id == annotation.id }

    override suspend fun remove(page: Int, id: Int): Boolean {
        val removed = marks.removeAll { it.page == page && it.id == id }
        if (removed) dirty = true
        return removed
    }

    override suspend fun textQuads(page: Int): PdfTextQuads = PdfTextQuads.EMPTY

    override suspend fun hasUnsavedChanges(): Boolean = dirty

    override suspend fun save(): Boolean {
        if (failSaves) throw IllegalStateException("the document is closed")
        if (!dirty) return false
        dirty = false
        saves++
        return true
    }

    private fun replace(id: Int, change: (PdfFormField) -> PdfFormField) {
        val index = values.indexOfFirst { it.id == id }
        if (index >= 0) values[index] = change(values[index])
        dirty = true
    }
}

/** A text field on [page] with the given [id] and [name], in a box of 200 by 16 points. */
fun textField(
    id: Int,
    name: String,
    page: Int = 0,
    top: Float = 100f,
    tooltip: String = "",
    value: String = "",
    type: app.openscanner.engine.pdf.form.FormFieldType = app.openscanner.engine.pdf.form.FormFieldType.TEXT,
): PdfFormField = PdfFormField(
    id = id,
    page = page,
    name = name,
    type = type,
    rect = app.openscanner.engine.pdf.viewer.PdfRect(100f, top, 300f, top + 16f),
    value = value,
    tooltip = tooltip,
)
