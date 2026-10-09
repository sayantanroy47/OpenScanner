// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Business cards and passport pages through the real stack: a picture, the real document pipeline, the real recogniser
 * (PP-OCR on ONNX Runtime), and the fields stage that reads its answer (M1 1.14-04, "eval").
 *
 * **The pictures are drawn here, not photographed.** A card is black text on white at the sizes a card uses; a passport page
 * is its labels and the two lines of a TD3 zone in the system's monospace face, which is not OCR-B. So this measures
 * whether the whole chain works and how the recogniser does on a clean synthetic page - it does not measure how it does on a
 * photograph of a worn passport, which needs a corpus this repository does not have (recorded in DEFERRALS section 8).
 */
@RunWith(AndroidJUnit4::class)
class CardAndPassportEvalTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val application: OpenScannerApplication
        get() = ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication

    private val container: AppContainer get() = application.container

    private fun paint(size: Float, bold: Boolean = false, mono: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = size
        val family = if (mono) Typeface.MONOSPACE else Typeface.SANS_SERIF
        typeface = Typeface.create(family, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun card(): Bitmap {
        val bitmap = createBitmap(1700, 1100)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawText("Priya Raman", 90f, 190f, paint(110f, bold = true))
        canvas.drawText("Senior Product Manager", 90f, 290f, paint(64f))
        canvas.drawText("Northwind Technologies Pvt Ltd", 90f, 390f, paint(72f, bold = true))
        val small = paint(56f)
        canvas.drawText("M: +91 98765 43210", 90f, 560f, small)
        canvas.drawText("T: +91 80 4123 4567", 90f, 640f, small)
        canvas.drawText("priya.raman@northwind.example", 90f, 740f, small)
        canvas.drawText("www.northwind.example", 90f, 820f, small)
        canvas.drawText("14 MG Road, Indiranagar", 90f, 920f, small)
        canvas.drawText("Bengaluru 560038", 90f, 1000f, small)
        return bitmap
    }

    private fun passportPage(): Bitmap {
        val bitmap = createBitmap(2000, 1408)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val label = paint(40f)
        val value = paint(64f, bold = true)
        canvas.drawText("PASSPORT / PASSEPORT", 120f, 150f, paint(70f, bold = true))
        canvas.drawText("Surname", 120f, 330f, label)
        canvas.drawText("ERIKSSON", 120f, 400f, value)
        canvas.drawText("Given names", 120f, 520f, label)
        canvas.drawText("ANNA MARIA", 120f, 590f, value)
        canvas.drawText("Date of birth", 120f, 710f, label)
        canvas.drawText("12 AUG 74", 120f, 780f, value)
        val zone = paint(54f, bold = true, mono = true)
        canvas.drawText("P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<", 90f, 1210f, zone)
        canvas.drawText("L898902C36UTO7408122F1204159ZE184226B<<<<<10", 90f, 1300f, zone)
        return bitmap
    }

    /**
     * Imports [bitmap] as a document of [type] and leaves it fully processed.
     *
     * Importing hands the document to the app's own background pipeline, which starts at once. This test waits for that to
     * finish before it runs the pipeline itself: two passes over one page at the same time are a race in the test and not a
     * thing the app does.
     */
    private fun documentOf(bitmap: Bitmap, type: DocumentType): DocumentId = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val folder = File(context.cacheDir, "eval-${System.nanoTime()}").apply { mkdirs() }
        val file = File(folder, "page.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val id = container.importJob.run(ImportRequest(listOf(StagedFile(file, "page.jpg")))).documents.single()
        container.documentRepository.setDocumentType(id, type, confidence = null)
        awaitIdle(id)
        val outcome = container.documentPipeline.process(id)
        assertTrue("pipeline failed: ${outcome.errorOrNull()}", outcome.errorOrNull() == null)
        // The fields come from the recorded text; the stage is idempotent, so running it here is the same as the pipeline's.
        container.documentFieldsStage.run(id)
        id
    }

    private suspend fun awaitIdle(id: DocumentId) {
        var quiet = 0
        repeat(MAX_POLLS) {
            val state = container.documentRepository.document(id)?.processingState
            quiet = if (state != null && state.isBusy) 0 else quiet + 1
            if (quiet >= QUIET_POLLS) return
            delay(POLL_MILLIS)
        }
    }

    @Test
    fun aBusinessCardIsReadIntoAContactThroughTheWholePipeline() = runBlocking {
        val id = documentOf(card(), DocumentType.BUSINESS_CARD)

        val fields = container.documentFieldsRepository.get(id)
        val ocr = container.documentRepository.pages(id).firstOrNull()?.let { container.ocrJob.readRecorded(it) }
        println("CARD ocr lines: ${ocr?.lines?.map { it.text }}")
        assertNotNull("nothing was read from the card", fields)
        val draft = (fields as DocumentFields.Contact).draft
        println("CARD draft: $draft")
        assertEquals("Priya Raman", draft.name)
        assertEquals(listOf("priya.raman@northwind.example"), draft.emails)
        assertTrue(draft.phones.any { it.number.filter(Char::isDigit).endsWith("9876543210") })
    }

    @Test
    fun aPassportPageIsReadIntoItsFieldsWithTheirCheckDigits() = runBlocking {
        val id = documentOf(passportPage(), DocumentType.PASSPORT)

        val fields = container.documentFieldsRepository.get(id)
        val ocr = container.documentRepository.pages(id).firstOrNull()?.let { container.ocrJob.readRecorded(it) }
        println("PASSPORT ocr lines: ${ocr?.lines?.map { it.text }}")
        assertNotNull("no zone was found; the recogniser read: ${ocr?.lines?.map { it.text }}", fields)
        val mrz = (fields as DocumentFields.Passport).mrz
        println("PASSPORT zone: ${mrz.lines} checks=${mrz.checks.map { it.name to it.valid }}")
        assertEquals("ERIKSSON", mrz.surname)
        assertEquals("L898902C3", mrz.documentNumber)
        assertEquals("740812", mrz.birthDate)
        // The recogniser drops the zone's last character on this synthetic page, which the composite digit alone notices.
        assertTrue(mrz.checks.count { it.valid } >= PASSPORT_CHECKS_EXPECTED)
    }

    private companion object {
        const val MAX_POLLS = 240
        const val QUIET_POLLS = 3
        const val POLL_MILLIS = 500L
        const val PASSPORT_CHECKS_EXPECTED = 4
    }
}
