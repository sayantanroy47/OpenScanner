// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.domain.recipe.steps.PageNumbersStepExecutor
import app.openscanner.core.domain.recipe.steps.PageStamps
import app.openscanner.core.domain.recipe.steps.WatermarkStepExecutor
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.io.File

/** The stamp steps (phase 5.5, FR-PDF-006 and FR-PDF-013): the words and the placement, the settings each one checks, and what a run writes. */
class StampStepsTest {
    @Test
    fun `a page number format is filled with the page and the page count`() {
        assertThat(PageStamps.pageNumberText("Page {page} of {pages}", page = 2, pages = 5)).isEqualTo("Page 2 of 5")
        assertThat(PageStamps.pageNumberText("{page}", page = 1, pages = 1)).isEqualTo("1")
    }

    @Test
    fun `a page number format must name the page and use only known tokens`() {
        assertThat(PageStamps.formatProblem("  ")).isEqualTo("format is empty")
        assertThat(PageStamps.formatProblem("No number")).isEqualTo("format must contain {page}")
        assertThat(PageStamps.formatProblem("{page} {date}")).isEqualTo("format has an unknown token {date}")
        assertThat(PageStamps.formatProblem("{page}".repeat(20)))
            .isEqualTo("format is longer than ${PageStamps.MAX_FORMAT_LENGTH} characters")
        assertThat(PageStamps.formatProblem("{page}/{pages}")).isNull()
    }

    @Test
    fun `a centred number is centred and a left one sits at the margin`() {
        val (x, y) = PageStamps.numberOrigin("bottom-center", widthPt = 612f, heightPt = 792f, textWidth = 20f, sizePt = 10f)
        assertThat(x).isWithin(0.01f).of((612f - 20f) / 2f)
        assertThat(y).isWithin(0.01f).of(792f - PageStamps.MARGIN_PT)

        val (left, _) = PageStamps.numberOrigin("top-left", widthPt = 612f, heightPt = 792f, textWidth = 20f, sizePt = 10f)
        assertThat(left).isWithin(0.01f).of(PageStamps.MARGIN_PT)

        val (right, top) = PageStamps.numberOrigin("top-right", widthPt = 612f, heightPt = 792f, textWidth = 20f, sizePt = 10f)
        assertThat(right).isWithin(0.01f).of(612f - PageStamps.MARGIN_PT - 20f)
        assertThat(top).isWithin(0.01f).of(PageStamps.MARGIN_PT + 10f)
    }

    @Test
    fun `a watermark is centred across the page`() {
        val (x, _) = PageStamps.watermarkOrigin(widthPt = 600f, heightPt = 800f, textWidth = 200f, sizePt = 64f)
        assertThat(x).isWithin(0.01f).of(200f)
    }

    @Test
    fun `the watermark strengths map to a light grey, a medium grey and a dark grey`() {
        assertThat(PageStamps.watermarkColour("light").red).isGreaterThan(PageStamps.watermarkColour("medium").red)
        assertThat(PageStamps.watermarkColour("medium").red).isGreaterThan(PageStamps.watermarkColour("dark").red)
        assertThat(PageStamps.watermarkColour("unknown")).isEqualTo(PageStamps.watermarkColour("light"))
    }

    @Test
    fun `page numbers refuse a bad position, a start below one, a size out of range and a format that is not text`() {
        val step = PageNumbersStepExecutor(RecordingStampEditor()) { ByteArray(1) }
        assertThat(step.validate(JsonObject(mapOf("position" to JsonPrimitive("middle")))))
            .startsWith("position must be one of")
        assertThat(step.validate(JsonObject(mapOf("startAt" to JsonPrimitive(0)))))
            .isEqualTo("startAt must be between 1 and 100000")
        assertThat(step.validate(JsonObject(mapOf("size" to JsonPrimitive(3))))).isEqualTo("size must be between 4 and 72")
        assertThat(step.validate(JsonObject(mapOf("format" to JsonPrimitive(5))))).isEqualTo("format must be text")
        assertThat(step.validate(JsonObject(emptyMap()))).isNull()
    }

    @Test
    fun `page numbers number every page from the first number and draw each one in the app font`() = runTest {
        val editor = RecordingStampEditor(pages = 3)
        val step = PageNumbersStepExecutor(editor) { ByteArray(16) }

        val outcome = step.run(context(), JsonObject(mapOf("format" to JsonPrimitive("{page} / {pages}"), "startAt" to JsonPrimitive(4))))

        assertThat(outcome).isEqualTo(app.openscanner.core.domain.recipe.StepOutcome.Succeeded())
        val texts = editor.edits.map { (it as PdfContentEdit.AddText).text }
        assertThat(texts).containsExactly("4 / 3", "5 / 3", "6 / 3").inOrder()
        assertThat(editor.edits.map { it.pageIndex }).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun `page numbers can leave the first page unnumbered`() = runTest {
        val editor = RecordingStampEditor(pages = 3)
        val step = PageNumbersStepExecutor(editor) { ByteArray(16) }

        step.run(context(), JsonObject(mapOf("skipFirst" to JsonPrimitive(true))))

        assertThat(editor.edits.map { it.pageIndex }).containsExactly(1, 2).inOrder()
    }

    @Test
    fun `page numbers fail with the font reason when the app font is missing`() = runTest {
        val step = PageNumbersStepExecutor(RecordingStampEditor()) { null }

        val outcome = step.run(context(), JsonObject(emptyMap()))

        assertThat(outcome).isEqualTo(app.openscanner.core.domain.recipe.StepOutcome.Failed(PageNumbersStepExecutor.REASON_FONT_MISSING))
    }

    @Test
    fun `a character the font has no glyph for fails the page numbers with the glyph reason`() = runTest {
        val editor = RecordingStampEditor(result = PdfContentResult.MissingGlyph("一"))
        val step = PageNumbersStepExecutor(editor) { ByteArray(16) }

        val outcome = step.run(context(), JsonObject(emptyMap()))

        assertThat(outcome).isEqualTo(app.openscanner.core.domain.recipe.StepOutcome.Failed(PageNumbersStepExecutor.REASON_MISSING_GLYPH))
    }

    @Test
    fun `an unreadable file fails the page numbers with the unreadable reason`() = runTest {
        val editor = RecordingStampEditor(openAs = PdfOpenResult.Unreadable("pdf_unreadable"))
        val step = PageNumbersStepExecutor(editor) { ByteArray(16) }

        val outcome = step.run(context(), JsonObject(emptyMap()))

        assertThat(outcome).isEqualTo(app.openscanner.core.domain.recipe.StepOutcome.Failed(PageNumbersStepExecutor.REASON_UNREADABLE))
        assertThat(editor.edits).isEmpty()
    }

    @Test
    fun `a watermark needs text, refuses text over sixty characters and an unknown strength`() {
        val step = WatermarkStepExecutor(RecordingStampEditor()) { ByteArray(1) }
        assertThat(step.validate(JsonObject(emptyMap()))).isEqualTo("text is required")
        assertThat(step.validate(JsonObject(mapOf("text" to JsonPrimitive("   "))))).isEqualTo("text is empty")
        assertThat(step.validate(JsonObject(mapOf("text" to JsonPrimitive("x".repeat(61))))))
            .isEqualTo("text is longer than 60 characters")
        assertThat(step.validate(JsonObject(mapOf("text" to JsonPrimitive("DRAFT"), "strength" to JsonPrimitive("loud")))))
            .startsWith("strength must be one of")
        assertThat(step.validate(JsonObject(mapOf("text" to JsonPrimitive("DRAFT"), "size" to JsonPrimitive(5)))))
            .isEqualTo("size must be between 12 and 200")
        assertThat(step.validate(JsonObject(mapOf("text" to JsonPrimitive("DRAFT"))))).isNull()
    }

    @Test
    fun `a watermark is drawn on every page with the text given`() = runTest {
        val editor = RecordingStampEditor(pages = 2)
        val step = WatermarkStepExecutor(editor) { ByteArray(16) }

        val outcome = step.run(context(), JsonObject(mapOf("text" to JsonPrimitive("DRAFT"), "strength" to JsonPrimitive("dark"))))

        assertThat(outcome).isEqualTo(app.openscanner.core.domain.recipe.StepOutcome.Succeeded())
        assertThat(editor.edits.map { (it as PdfContentEdit.AddText).text }).containsExactly("DRAFT", "DRAFT").inOrder()
        assertThat(editor.edits.map { it.pageIndex }).containsExactly(0, 1).inOrder()
    }

    private fun context(): StepContext = StepContext(
        documentId = "doc",
        title = "Doc",
        workFile = File("/unused/work.pdf"),
    )

    /** A writer that records the text edits a stamp step asks for. Its reads describe [pages] pages, or fail as [openAs] says. */
    private class RecordingStampEditor(
        private val pages: Int = 2,
        private val openAs: PdfOpenResult? = null,
        private val result: PdfContentResult = PdfContentResult.Saved(sizeBytes = 1L, wholeFile = false),
    ) : PdfEditor {
        val edits = mutableListOf<PdfContentEdit>()

        override suspend fun inspect(path: String, password: String?): PdfOpenResult = openAs ?: PdfOpenResult.Opened(
            PdfInfo(
                pageCount = pages,
                pages = (0 until pages).map { PdfPageInfo(612f, 792f, 0) },
                bookmarks = emptyList(),
                encrypted = false,
                permissions = PdfPermissions.ALL,
            ),
        )

        override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult {
            this.edits += edits
            return result
        }

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult = error("not used by a stamp")

        override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
            error("not used by a stamp")

        override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("not used by a stamp")

        override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
            error("not used by a stamp")
    }
}
