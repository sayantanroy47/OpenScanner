// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.data.capture.SplitGroup
import app.openscanner.core.domain.imaging.Luma
import app.openscanner.core.domain.stack.PatchT
import app.openscanner.core.domain.stack.QrEncoder
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.core.domain.stack.SeparatorSheet
import app.openscanner.core.domain.stack.SessionSplit
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PageId
import app.openscanner.core.model.SourceMode
import app.openscanner.engine.imaging.LumaImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Stacks on the device (M1 1.16): the codes our encoder makes, read by the zxing-cpp built into the app; a printed-and-photographed
 * separator sheet; and a session cut into documents through the real Room database, where the unique page index, the foreign
 * keys and the search triggers are real and not a fake's.
 */
@RunWith(AndroidJUnit4::class)
class StackDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val application: OpenScannerApplication
        get() = ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication

    private val container: AppContainer get() = application.container

    private fun luma(codeText: String, ecc: QrEncoder.Ecc): LumaImage {
        val code = QrEncoder.encode(codeText, ecc)
        val scale = 6
        val quiet = 4
        val side = (code.size + 2 * quiet) * scale
        val pixels = ByteArray(side * side) { -1 }
        for (y in 0 until code.size) {
            for (x in 0 until code.size) {
                if (!code[x, y]) continue
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        pixels[((y + quiet) * scale + dy) * side + (x + quiet) * scale + dx] = 0
                    }
                }
            }
        }
        return LumaImage(side, side, pixels)
    }

    @Test
    fun theAppsOwnReaderReadsWhatTheEncoderMakesAtEveryLevelAndSize() = runBlocking {
        val texts = listOf("OS:SEP", "ASN00123", "OS:SEP:printer-7", "https://example.org/a?b=c", "x".repeat(46))
        for (text in texts) {
            for (ecc in QrEncoder.Ecc.entries) {
                if (text.length > QrEncoder.capacity(ecc)) continue
                val image = luma(text, ecc)
                val found = container.barcodeDecoder.decode(image.luminance, image.width, image.height)
                assertEquals("$text at $ecc", listOf(text), found.map { it.text })
            }
        }
    }

    private fun jpegOf(gray: ByteArray, width: Int, height: Int, quality: Int): ByteArray {
        val pixels = IntArray(gray.size) { i ->
            val v = gray[i].toInt() and 0xFF
            Color.rgb(v, v, v)
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    @Test
    fun aSeparatorSheetSavedAsAPhotographIsStillASeparatorWithItsNumber() = runBlocking {
        val width = 1240
        val height = 1754
        // A heavy JPEG, as a phone's would be after a share and a screenshot: the code and the bars must survive it.
        val jpeg = jpegOf(SeparatorSheet.render(width, height, asn = 7), width, height, quality = 40)
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val file = File.createTempFile("sheet", ".jpg", cache)
        file.writeBytes(jpeg)

        val bitmap = UprightBitmap.decodeFile(file.absolutePath, maxEdge = 1600)!!
        val page = Luma.fromBitmap(bitmap)
        bitmap.recycle()
        val texts = container.barcodeDecoder.decode(page.luminance, page.width, page.height).map { it.text }
        val reading = SeparatorReader.read(texts, patchT = PatchT.detect(page))

        assertTrue("codes read: $texts", "OS:SEP" in texts)
        assertTrue(reading.separator)
        assertEquals(7L, reading.asn)
        assertTrue("the patch bars were not found", PatchT.detect(page))
        file.delete()
        Unit
    }

    private fun pageOfInk(): ByteArray {
        val bitmap = createBitmap(600, 840)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = android.graphics.Paint().apply {
            color = Color.BLACK
            textSize = 40f
        }
        for (line in 0 until 12) canvas.drawText("A line of text number $line", 40f, 80f + line * 60f, paint)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    fun aSessionIsCutIntoDocumentsInTheRealDatabaseWithTheirFilesAndTheirText() = runBlocking {
        val persistence = container.capturePersistence
        val repository = container.documentRepository
        val draft = persistence.startSession("Stack", SourceMode.DOCUMENT, DocumentType.DOCUMENT).getOrNull()!!
        val ink = pageOfInk()
        val pages: List<PageId> = (0 until 6).map {
            persistence.persistPage(draft.id, { ink.inputStream() }, 600, 840).getOrNull()!!.id
        }
        // A page with text that search must find in the document it lands in.
        container.ocrStore.save(
            pageId = pages[4].value, engine = "e", engineVersion = "1", languageTag = "en",
            resultPath = container.fileStore.ocrFile(draft.id, pages[4]).absolutePath, meanConfidence = 0.9f,
            userEdited = false, text = "quarterly zebra report",
        )

        // a a S b b S c
        val groups = SessionSplit.split(
            listOf(
                pages[0] to SeparatorReader.read(emptyList()),
                pages[1] to SeparatorReader.read(emptyList()),
                pages[2] to SeparatorReader.read(listOf("OS:SEP", "ASN00009")),
                pages[3] to SeparatorReader.read(emptyList()),
                pages[4] to SeparatorReader.read(listOf("INV-77")),
                pages[5] to SeparatorReader.read(emptyList(), patchT = true),
            ),
        )
        val made = persistence.finishSessionSplit(
            draft.id,
            separatorPageIds = listOf(pages[2], pages[5]),
            groups = groups.map { SplitGroup(it.pages, it.asn, it.barcode) },
        ) { index, count -> "Stack $index of $count" }.getOrNull()!!

        assertEquals(2, made.size)
        assertEquals(listOf(2, 2), made.map { repository.pages(it).size })
        assertEquals(9L, repository.document(made[1])!!.asn)
        assertEquals("INV-77", repository.document(made[1])!!.barcode)
        assertNotNull(repository.document(made[0]))
        assertTrue(repository.document(draft.id) == null)
        // Every moved page's file is where its row says, and nothing is left in the old folders.
        made.flatMap { repository.pages(it) }.forEach { page ->
            assertTrue("missing ${page.originalPath}", File(page.originalPath).length() > 0)
            val folder = container.fileStore.pageDir(page.documentId, page.id).absolutePath
            assertEquals(folder, File(page.originalPath).parent)
        }
        // The text went with its page: search finds it, in the new document.
        val hits = container.searchProvider.search("zebra", limit = 10).getOrNull()!!
        assertFalse(hits.isEmpty())
        assertEquals(made[1].value, hits.first().documentId)
    }
}
