// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfPathOverlay
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.PdfWriteException
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Device lane (M3 3.4, FR-SIG-004): a placed picture is written into a real PDF by MuPDF. Not run in this phase (no emulator); it runs
 * in the emulator lane. It checks what the host cannot: the native edit, the incremental update, and the rollback on failure.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfOverlayWriterDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val dispatchers = DefaultAppDispatchers(maxParallelism = 2)

    private fun copyFixture(name: String): File {
        val folder = instrumentation.targetContext.cacheDir.resolve("overlay-test-${System.nanoTime()}").apply { mkdirs() }
        val file = File(folder, name)
        instrumentation.context.assets.open("import/$name").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        return file
    }

    /** A translucent black square as a PNG: the alpha is what must survive the write. */
    private fun translucentPng(): ByteArray {
        val bitmap = createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.argb(128, 0, 0, 0))
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
        return output.toByteArray()
    }

    @Test
    fun a_placed_picture_is_an_incremental_update_and_the_pages_survive() = runBlocking {
        val file = copyFixture("two-pages.pdf")
        val original = file.readBytes()
        val overlay = PdfImageOverlay(
            pageIndex = 0,
            png = translucentPng(),
            rect = PdfRect(left = 10f, top = 10f, right = 110f, bottom = 40f),
            rotationDegrees = 15f,
        )
        MuPdfOverlayWriter(dispatchers).apply(file, listOf(overlay))

        val written = file.readBytes()
        assertTrue("the file grew", written.size > original.size)
        // An incremental update appends: every byte of the original is still there, in place.
        assertArrayEquals(original, written.copyOfRange(0, original.size))
        // The document still reads, with the same pages.
        val document = MuPdfEngine(dispatchers).open(PdfSource.FilePath(file))
        try {
            assertEquals(2, document.pageCount)
        } finally {
            document.close()
        }
    }

    @Test
    fun several_pictures_on_several_pages_all_go_in_one_save() = runBlocking {
        val file = copyFixture("two-pages.pdf")
        val png = translucentPng()
        MuPdfOverlayWriter(dispatchers).apply(
            file,
            listOf(
                PdfImageOverlay(0, png, PdfRect(10f, 10f, 60f, 30f)),
                PdfImageOverlay(1, png, PdfRect(10f, 100f, 60f, 120f), 90f),
            ),
        )
        assertEquals(2, MuPdfEngine(dispatchers).open(PdfSource.FilePath(file)).also { it.close() }.pageCount)
    }

    @Test
    fun a_page_that_does_not_exist_leaves_the_document_exactly_as_it_was() = runBlocking {
        val file = copyFixture("two-pages.pdf")
        val original = file.readBytes()
        assertThrows(PdfWriteException::class.java) {
            runBlocking {
                MuPdfOverlayWriter(dispatchers).apply(
                    file,
                    listOf(PdfImageOverlay(pageIndex = 9, png = translucentPng(), rect = PdfRect(0f, 0f, 10f, 10f))),
                )
            }
        }
        assertArrayEquals(original, file.readBytes())
        assertEquals(emptyList<String>(), file.parentFile!!.listFiles()!!.map { it.name }.filter { it.endsWith(".tmp") })
    }

    @Test
    fun bytes_that_are_not_a_picture_are_refused_and_the_document_is_untouched() = runBlocking {
        val file = copyFixture("two-pages.pdf")
        val original = file.readBytes()
        assertThrows(PdfWriteException::class.java) {
            runBlocking {
                MuPdfOverlayWriter(dispatchers).apply(
                    file,
                    listOf(PdfImageOverlay(0, byteArrayOf(1, 2, 3, 4), PdfRect(0f, 0f, 10f, 10f))),
                )
            }
        }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun a_date_stamp_is_written_as_text_and_the_earlier_bytes_are_kept() = runBlocking {
        val file = copyFixture("two-pages.pdf")
        val original = file.readBytes()
        MuPdfOverlayWriter(dispatchers).apply(
            file,
            listOf(PdfTextOverlay(pageIndex = 1, text = "17 Oct 2026", rect = PdfRect(10f, 10f, 130f, 28f), rgb = 0xB3261E)),
        )
        val written = file.readBytes()
        assertTrue("the text went in", written.size > original.size)
        assertArrayEquals(original, written.copyOfRange(0, original.size))
        val document = MuPdfEngine(dispatchers).open(PdfSource.FilePath(file))
        try {
            // The page still reads, and its text layer now carries the stamp.
            val text = document.pageText(1)
            val read = buildString {
                for (index in 0 until text.size) {
                    val code = text.codePoints[index]
                    if (code != PdfPageText.NEWLINE) appendCodePoint(code)
                }
            }
            assertTrue("the stamp reads back as text", read.contains("17 Oct 2026"))
        } finally {
            document.close()
        }
    }

    @Test
    fun a_drawn_signature_written_as_shapes_is_path_operators_and_the_earlier_bytes_are_kept() = runBlocking {
        val file = copyFixture("two-pages.pdf")
        val original = file.readBytes()
        // A triangle and a square in the unit square of the box, in the placement colour (A12a-011).
        val overlay = PdfPathOverlay(
            pageIndex = 0,
            polygons = listOf(
                floatArrayOf(0f, 0f, 1f, 0f, 0.5f, 1f),
                floatArrayOf(0.2f, 0.2f, 0.8f, 0.2f, 0.8f, 0.8f, 0.2f, 0.8f),
            ),
            rect = PdfRect(left = 10f, top = 10f, right = 110f, bottom = 40f),
            rotationDegrees = 15f,
            rgb = 0x1B2A4A,
        )
        MuPdfOverlayWriter(dispatchers).apply(file, listOf(overlay))

        val written = file.readBytes()
        assertTrue("the file grew", written.size > original.size)
        assertArrayEquals(original, written.copyOfRange(0, original.size))
        // The shapes are paths in the page's content, not a picture: the fill operator and the colour are written as text.
        val text = String(written, Charsets.ISO_8859_1)
        assertTrue("the shapes are filled", text.contains("h f"))
        assertTrue("the colour is set", text.contains(" rg"))
        assertEquals(2, MuPdfEngine(dispatchers).open(PdfSource.FilePath(file)).also { it.close() }.pageCount)
    }

    @Test
    fun no_overlays_change_nothing() = runBlocking {
        val file = copyFixture("two-pages.pdf")
        val original = file.readBytes()
        MuPdfOverlayWriter(dispatchers).apply(file, emptyList())
        assertArrayEquals(original, file.readBytes())
    }
}
