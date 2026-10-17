// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.ComposedPage
import app.openscanner.engine.pdf.PdfComposer
import app.openscanner.engine.pdf.PdfComposition
import app.openscanner.engine.pdf.PdfCompositionSource
import app.openscanner.engine.pdf.PdfPiece
import app.openscanner.engine.pdf.PdfPlacement
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Annotations follow their page into a composed output (phase 5.1, FR-PDF-015). **Written, not run**: it needs the native `os_pdf` library
 * and an emulator or a phone. The source is the annotated fixture the editor tests use; the check reads the composed file's bytes for the
 * page's annotation array, which only the carry writes.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfPlacedAnnotationsDeviceTest {
    private val dispatchers = TestDispatchers(eager = true)
    private val composer: PdfComposer = MuPdfComposer(dispatchers)
    private lateinit var folder: File

    @Before
    fun setUp() {
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        folder = File(cache, "placed-annotations-${System.nanoTime()}")
        folder.mkdirs()
    }

    private fun annotatedFixture(): File {
        val target = File(folder, "annotated.pdf")
        InstrumentationRegistry.getInstrumentation().context.assets.open("annotated.pdf").use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    @Test
    fun a_placed_page_carries_its_annotations_into_the_composed_output() = runTest {
        val source = annotatedFixture()
        val target = File(folder, "carried.pdf")
        val composition = PdfComposition(
            destination = target.absolutePath,
            title = "carried",
            sources = listOf(PdfCompositionSource(source.absolutePath, null)),
            pieces = listOf(PdfPiece.SourcePage(source = 0, page = 0)),
            pages = listOf(
                ComposedPage(
                    widthPt = 612f,
                    heightPt = 792f,
                    content = "q 1 0 0 1 0 0 cm /OsX0 Do Q".toByteArray(Charsets.US_ASCII),
                    pieces = listOf(0),
                    placements = listOf(PdfPlacement(piece = 0, a = 1f, b = 0f, c = 0f, d = 1f, e = 0f, f = 0f)),
                ),
            ),
        )

        val result = composer.compose(composition)

        assertIs<PdfWriteResult.Written>(result)
        val bytes = target.readBytes().toString(Charsets.ISO_8859_1)
        assertTrue(bytes.contains("/Annots"), "the composed page should list the annotations its source page had")
    }
}
