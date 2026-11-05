// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.form.FormFieldSpec
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.form.PdfDrawnBox
import app.openscanner.engine.pdf.form.PdfFormDesignDocument
import app.openscanner.engine.pdf.form.PdfFormDesignEngine
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** How opening a PDF for form design went. */
sealed interface FormDesignOpenResult {
    data class Opened(val session: FormDesignSession) : FormDesignOpenResult

    /** The file is encrypted and needs its password before it can be designed. */
    data object PasswordRequired : FormDesignOpenResult

    data object WrongPassword : FormDesignOpenResult

    /** The file cannot be opened for design; [reasonKey] names why. */
    data class Failed(val reasonKey: String) : FormDesignOpenResult
}

/**
 * One PDF open in the form designer (M4 4.2). Every change is made in the open document and reaches the file only through [save], which
 * writes into the file in place and takes a version snapshot first, as the page tools do (FR-PDF-008). [close] releases the document.
 *
 * The session holds the password that opened the file in memory only, for as long as the screen is open: it is never stored.
 */
interface FormDesignSession {
    /** The document's title in the library. */
    val title: String

    val pageCount: Int

    suspend fun pageSize(page: Int): PdfSize

    /** A page drawn [widthPx] pixels wide, or null when the page cannot be drawn. */
    suspend fun renderPage(page: Int, widthPx: Int): RenderedTile?

    /** The characters of [page], for field detection and labels. */
    suspend fun pageText(page: Int): PdfPageText

    /** The rectangles and lines [page] draws, for field detection. */
    suspend fun drawnBoxes(page: Int): List<PdfDrawnBox>

    /** The fields of [page] in tab order. */
    suspend fun fields(page: Int): List<PdfFormField>

    /** Every field of the document, page by page. */
    suspend fun allFields(): List<PdfFormField>

    /** The field names in calculation order. */
    suspend fun calculationOrder(): List<String>

    suspend fun createField(page: Int, spec: FormFieldSpec): Int

    suspend fun createRadioGroup(page: Int, name: String, tooltip: String, flags: Int, options: List<FormRadioOption>): Int

    suspend fun updateField(page: Int, id: Int, spec: FormFieldSpec): Boolean

    suspend fun deleteField(page: Int, id: Int): Boolean

    suspend fun setTabOrder(page: Int, ids: List<Int>): Boolean

    suspend fun setCalculationOrder(ids: List<Int>): Boolean

    /** Fills a text field (used by an import, FR-FRM-008). */
    suspend fun setText(page: Int, id: Int, text: String): Boolean

    /** Sets the selected values of a choice field (used by an import). */
    suspend fun setChoice(page: Int, id: Int, values: List<String>): Boolean

    /** Ticks or clears a check box or radio button (used by an import). */
    suspend fun setChecked(page: Int, id: Int, checked: Boolean): Boolean

    /** Whether a change is waiting to be saved. */
    suspend fun hasUnsavedChanges(): Boolean

    /** Writes the changes into the file, after a version snapshot. Nothing is written when there are no changes. */
    suspend fun save(): OsResult<Unit>

    /** Releases the document. The session may not be used afterwards. */
    suspend fun close()
}

/** Opens a PDF document of the library for form design (M4 4.2). */
interface FormDesignApi {
    /** Opens [documentId] with [password] when it is encrypted. Nothing is changed until the session saves. */
    suspend fun open(documentId: DocumentId, password: String?): FormDesignOpenResult
}

/**
 * The form designer's document operations over the library and MuPDF (M4 4.2). A session opens the document's file in place; the file is
 * changed only by [FormDesignSession.save], which takes a version snapshot first, so a session that is closed without saving leaves the
 * library as it was.
 */
class FormDesignActions(
    private val repository: DocumentRepository,
    private val engine: PdfFormDesignEngine,
    private val dispatchers: AppDispatchers,
) : FormDesignApi {
    override suspend fun open(documentId: DocumentId, password: String?): FormDesignOpenResult = withContext(dispatchers.io) {
        val stored = repository.document(documentId) ?: return@withContext FormDesignOpenResult.Failed(REASON_MISSING)
        // A scan has no PDF until its copy is made, so the designer is told to make it first (A14-011).
        val file = repository.pdfFile(documentId) ?: return@withContext FormDesignOpenResult.Failed(
            if (stored.kind == DocumentKind.SCAN) PdfToolActions.REASON_NEEDS_COPY else REASON_MISSING,
        )
        try {
            val document = engine.openForDesign(file, password)
            FormDesignOpenResult.Opened(LiveFormDesignSession(stored.title, documentId, file, document, repository, dispatchers))
        } catch (error: PdfOpenException) {
            when (error.reason) {
                PdfOpenFailure.PASSWORD_REQUIRED -> FormDesignOpenResult.PasswordRequired
                PdfOpenFailure.WRONG_PASSWORD -> FormDesignOpenResult.WrongPassword
                else -> FormDesignOpenResult.Failed(REASON_UNREADABLE)
            }
        }
    }

    /** The session over one open document: every call is the document's own, and [save] is the only one that writes the file. */
    private class LiveFormDesignSession(
        override val title: String,
        private val documentId: DocumentId,
        private val file: File,
        private val document: PdfFormDesignDocument,
        private val repository: DocumentRepository,
        private val dispatchers: AppDispatchers,
    ) : FormDesignSession {
        override val pageCount: Int get() = document.pageCount

        override suspend fun pageSize(page: Int): PdfSize = document.pageSize(page)

        override suspend fun renderPage(page: Int, widthPx: Int): RenderedTile? {
            val size = document.pageSize(page)
            if (size.width <= 0f || size.height <= 0f || widthPx <= 0) return null
            val scale = widthPx / size.width
            val height = (size.height * scale).toInt().coerceAtLeast(1)
            return document.renderTile(TileRequest(page = page, scale = scale, left = 0, top = 0, width = widthPx, height = height))
        }

        override suspend fun pageText(page: Int): PdfPageText = document.pageText(page)

        override suspend fun drawnBoxes(page: Int): List<PdfDrawnBox> = document.drawnBoxes(page)

        override suspend fun fields(page: Int): List<PdfFormField> = document.fields(page)

        override suspend fun allFields(): List<PdfFormField> = (0 until document.pageCount).flatMap { document.fields(it) }

        override suspend fun calculationOrder(): List<String> = document.calculationOrder()

        override suspend fun createField(page: Int, spec: FormFieldSpec): Int = document.createField(page, spec)

        override suspend fun createRadioGroup(page: Int, name: String, tooltip: String, flags: Int, options: List<FormRadioOption>): Int =
            document.createRadioGroup(page, name, tooltip, flags, options)

        override suspend fun updateField(page: Int, id: Int, spec: FormFieldSpec): Boolean = document.updateField(page, id, spec)

        override suspend fun deleteField(page: Int, id: Int): Boolean = document.deleteField(page, id)

        override suspend fun setTabOrder(page: Int, ids: List<Int>): Boolean = document.setTabOrder(page, ids)

        override suspend fun setCalculationOrder(ids: List<Int>): Boolean = document.setCalculationOrder(ids)

        override suspend fun setText(page: Int, id: Int, text: String): Boolean = document.setText(page, id, text)

        override suspend fun setChoice(page: Int, id: Int, values: List<String>): Boolean = document.setChoice(page, id, values)

        override suspend fun setChecked(page: Int, id: Int, checked: Boolean): Boolean = document.setChecked(page, id, checked)

        override suspend fun hasUnsavedChanges(): Boolean = document.hasUnsavedChanges()

        override suspend fun save(): OsResult<Unit> = withContext(dispatchers.io) {
            // The save writes the file in place, so it waits for any other write of the file (see PdfFileLocks).
            PdfFileLocks.of(file).withLock {
                if (!document.hasUnsavedChanges()) return@withContext OsResult.success(Unit)
                if (repository.documentVersions.snapshotPdf(documentId.value, REASON_DESIGN) == null) {
                    return@withContext fail(REASON_SNAPSHOT)
                }
                val saved = try {
                    document.save()
                } catch (error: PdfAnnotationException) {
                    return@withContext fail(REASON_SAVE)
                }
                if (!saved) return@withContext fail(REASON_SAVE)
                repository.refreshPdfCounts(documentId, document.pageCount)
            }
        }

        override suspend fun close() {
            document.close()
        }
    }

    companion object {
        const val REASON_MISSING: String = PdfToolActions.REASON_MISSING
        const val REASON_UNREADABLE: String = PdfToolActions.REASON_UNREADABLE
        const val REASON_SNAPSHOT: String = PdfToolActions.REASON_SNAPSHOT
        const val REASON_SAVE: String = "form_design_save_failed"
        const val REASON_DESIGN: String = "form-design"

        private fun <T> fail(reasonKey: String): OsResult<T> = OsResult.failure(OsError.Failed(reasonKey))
    }
}
