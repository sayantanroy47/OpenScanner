// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class PdfSizePredictorTest {
    private val scratch: File = createTempDirectory("predict").toFile()

    private fun source(pages: Int) = PdfSource(
        path = "/library/doc.pdf",
        password = null,
        pages = List(pages) { PdfSourcePage(index = it, rotation = 0) },
    )

    @Test
    fun `a file whose size is a fixed cost plus a cost per page is predicted exactly from a few sample pages`() = runTest {
        val editor = FakePdfEditor() // 1000 bytes plus 100 per page
        val predictor = PdfSizePredictor(editor, scratch)

        val predicted = predictor.predict(source(pages = 10), title = "Doc", compression = null)

        assertThat(predicted).isEqualTo(2_000L)
    }

    @Test
    fun `a one-page document is predicted from its one measurement`() = runTest {
        val predicted = PdfSizePredictor(FakePdfEditor(), scratch).predict(source(pages = 1), "Doc", null)

        assertThat(predicted).isEqualTo(1_100L)
    }

    @Test
    fun `a two-page document is predicted from its two measurements`() = runTest {
        val predicted = PdfSizePredictor(FakePdfEditor(), scratch).predict(source(pages = 2), "Doc", null)

        assertThat(predicted).isEqualTo(1_200L)
    }

    @Test
    fun `a document with no pages predicts zero and writes nothing`() = runTest {
        val editor = FakePdfEditor()

        val predicted = PdfSizePredictor(editor, scratch).predict(source(pages = 0), "Doc", null)

        assertThat(predicted).isEqualTo(0L)
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun `the setting being predicted is the one the sample is written with`() = runTest {
        val editor = FakePdfEditor()
        val setting = PdfCompression(maxDpi = 150, jpegQuality = 75)

        PdfSizePredictor(editor, scratch).predict(source(pages = 10), "Doc", setting)

        assertThat(editor.assemblies).isNotEmpty()
        assertThat(editor.assemblies.map { it.compression }.distinct()).containsExactly(setting)
    }

    @Test
    fun `the samples are written to the scratch directory, never beside the document`() = runTest {
        val editor = FakePdfEditor()

        PdfSizePredictor(editor, scratch).predict(source(pages = 8), "Doc", null)

        assertThat(editor.assemblies.map { File(it.destination).parentFile.absolutePath }.distinct())
            .containsExactly(scratch.absolutePath)
    }

    @Test
    fun `samples are spread across the document, so a document that changes character is measured on both halves`() = runTest {
        val editor = FakePdfEditor()

        PdfSizePredictor(editor, scratch).predict(source(pages = 20), "Doc", null)

        val sampled = editor.assemblies.last().sources.single().pages.map { it.index }
        assertThat(sampled.first()).isEqualTo(0)
        assertThat(sampled.last()).isAtLeast(10)
    }

    @Test
    fun `a failed measurement is reported as an error rather than as a guessed size`() = runTest {
        val editor = object : PdfEditor by FakePdfEditor() {
            override suspend fun assemble(assembly: app.openscanner.engine.pdf.PdfAssembly) =
                app.openscanner.engine.pdf.PdfWriteResult.Failed("pdf_write_failed")
        }

        var failed = false
        try {
            PdfSizePredictor(editor, scratch).predict(source(pages = 3), "Doc", null)
        } catch (expected: IllegalStateException) {
            failed = true
        }

        assertThat(failed).isTrue()
    }
}
