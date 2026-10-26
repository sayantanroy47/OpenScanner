// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.domain.naming.NamingFacts
import app.openscanner.core.domain.recipe.steps.CompressStepExecutor
import app.openscanner.core.domain.recipe.steps.ProtectStepExecutor
import app.openscanner.core.domain.recipe.steps.RenameStepExecutor
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfColorMode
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
import java.time.LocalDate
import kotlin.io.path.createTempDirectory

/** The two step executors the app ships with: compress (expert settings) and rename (naming template). */
class RecipeStepsTest {
    private val compress = CompressStepExecutor(ScriptedEditor())
    private val rename = RenameStepExecutor()

    private fun params(vararg pairs: Pair<String, Any>): JsonObject = JsonObject(
        pairs.associate { (key, value) ->
            key to when (value) {
                is String -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                else -> JsonPrimitive(value as Number)
            }
        },
    )

    @Test
    fun `compress needs a resolution and a quality, and accepts the expert options`() {
        assertThat(compress.validate(params("maxDpi" to 150, "jpegQuality" to 70))).isNull()
        assertThat(compress.validate(params("maxDpi" to 150))).isEqualTo("jpegQuality is required")
        assertThat(compress.validate(params("jpegQuality" to 70))).isEqualTo("maxDpi is required")
    }

    @Test
    fun `compress reads the colour mode, and refuses one it does not know`() {
        val grey = CompressStepExecutor.compressionOf(params("maxDpi" to 150, "jpegQuality" to 70, "colorMode" to "grayscale"))
        val bilevel = CompressStepExecutor.compressionOf(params("maxDpi" to 300, "jpegQuality" to 70, "colorMode" to "blackAndWhite"))

        assertThat(grey.colorMode).isEqualTo(PdfColorMode.GRAYSCALE)
        assertThat(bilevel.colorMode).isEqualTo(PdfColorMode.BLACK_AND_WHITE)
        assertThat(compress.validate(params("maxDpi" to 150, "jpegQuality" to 70, "colorMode" to "sepia")))
            .isEqualTo("colorMode must be keep, grayscale or blackAndWhite")
    }

    @Test
    fun `compress reads the three expert options, each off unless set`() {
        val compression = CompressStepExecutor.compressionOf(
            params("maxDpi" to 150, "jpegQuality" to 70, "subsetFonts" to true, "objectStreams" to true, "dropThumbnails" to true),
        )
        val plain = CompressStepExecutor.compressionOf(params("maxDpi" to 150, "jpegQuality" to 70))

        assertThat(compression.subsetFonts && compression.objectStreams && compression.dropThumbnails).isTrue()
        assertThat(plain.subsetFonts || plain.objectStreams || plain.dropThumbnails).isFalse()
    }

    @Test
    fun `compress refuses a resolution or quality outside the range the writer accepts`() {
        assertThat(compress.validate(params("maxDpi" to 5, "jpegQuality" to 70))).isNotNull()
        assertThat(compress.validate(params("maxDpi" to 150, "jpegQuality" to 0))).isNotNull()
    }

    @Test
    fun `compress writes the file through the editor, with the chosen settings and every page`() = runTest {
        val editor = ScriptedEditor(pages = 3)
        val step = CompressStepExecutor(editor)
        val work = File(createTempDirectory("compress").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = step.run(
            StepContext("doc", "Doc", work),
            params("maxDpi" to 150, "jpegQuality" to 70, "colorMode" to "grayscale", "dropThumbnails" to true),
        )

        assertThat(outcome).isEqualTo(StepOutcome.Succeeded())
        val written = editor.assemblies.single()
        assertThat(written.destination).isEqualTo(work.absolutePath)
        assertThat(written.sources.single().pages.map { it.index }).containsExactly(0, 1, 2).inOrder()
        assertThat(written.compression?.colorMode).isEqualTo(PdfColorMode.GRAYSCALE)
        assertThat(written.compression?.dropThumbnails).isTrue()
    }

    @Test
    fun `compress keeps the rotation of each page, as the page tools do`() = runTest {
        val editor = ScriptedEditor(pages = 2, rotations = listOf(0, 90))
        val work = File(createTempDirectory("compress-rot").toFile(), "doc.pdf").apply { writeText("PDF") }

        CompressStepExecutor(editor).run(StepContext("doc", "Doc", work), params("maxDpi" to 150, "jpegQuality" to 70))

        assertThat(editor.assemblies.single().sources.single().pages.map { it.rotation }).containsExactly(0, 90).inOrder()
    }

    @Test
    fun `compress fails the step, and changes nothing, when the file cannot be read`() = runTest {
        val editor = ScriptedEditor(openAs = PdfOpenResult.PasswordRequired)
        val work = File(createTempDirectory("compress-locked").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = CompressStepExecutor(editor).run(StepContext("doc", "Doc", work), params("maxDpi" to 150, "jpegQuality" to 70))

        assertThat(outcome).isEqualTo(StepOutcome.Failed(CompressStepExecutor.REASON_UNREADABLE))
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun `compress fails the step when the write fails`() = runTest {
        val editor = ScriptedEditor(writeFails = true)
        val work = File(createTempDirectory("compress-write").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = CompressStepExecutor(editor).run(StepContext("doc", "Doc", work), params("maxDpi" to 150, "jpegQuality" to 70))

        assertThat(outcome).isEqualTo(StepOutcome.Failed(CompressStepExecutor.REASON_COMPRESS_FAILED))
    }

    @Test
    fun `rename needs a template, and refuses a blank one or one with an unknown token`() {
        assertThat(rename.validate(JsonObject(emptyMap()))).isEqualTo("template is required")
        assertThat(rename.validate(params("template" to "   "))).isEqualTo("template is empty")
        assertThat(rename.validate(params("template" to "{nope}"))).startsWith("the template has a problem")
        assertThat(rename.validate(params("template" to "{date} {title}"))).isNull()
    }

    @Test
    fun `rename gives the document the title its template names, and leaves the file alone`() = runTest {
        val work = File(createTempDirectory("rename").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = rename.run(StepContext("doc", "Lease Agreement", work), params("template" to "{title}"))

        assertThat(outcome).isEqualTo(StepOutcome.Succeeded(title = "Lease Agreement"))
        assertThat(work.readText()).isEqualTo("PDF")
    }

    @Test
    fun `rename fails when the template gives no name from what the document has`() = runTest {
        val work = File(createTempDirectory("rename-empty").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = rename.run(StepContext("doc", "", work), params("template" to "{title}"))

        assertThat(outcome).isEqualTo(StepOutcome.Failed(RenameStepExecutor.REASON_NO_NAME))
    }

    @Test
    fun `rename expands the date and issuer the library has for the document, not only its title`() = runTest {
        val work = File(createTempDirectory("rename-facts").toFile(), "doc.pdf").apply { writeText("PDF") }
        val naming = NamingFacts(date = LocalDate.of(2026, 10, 5), issuer = "Croma")

        val outcome = rename.run(
            StepContext("doc", "Scan", work, naming = naming),
            params("template" to "{date:yyyy-MM-dd} {issuer}"),
        )

        assertThat(outcome).isEqualTo(StepOutcome.Succeeded(title = "2026-10-05 Croma"))
    }

    @Test
    fun `protect writes the file encrypted with the run's password, and the permissions the recipe names`() = runTest {
        val editor = ScriptedEditor(pages = 2)
        val work = File(createTempDirectory("protect").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = ProtectStepExecutor(editor).run(
            StepContext("doc", "Doc", work, secret = "correct horse"),
            params("print" to true, "copy" to false, "modify" to true),
        )

        assertThat(outcome).isEqualTo(StepOutcome.Succeeded())
        val protection = editor.assemblies.single().protection
        assertThat(protection?.userPassword).isEqualTo("correct horse")
        // Something is restricted, so the owner password is not the typed one: with both the same, the restrictions bind no one.
        assertThat(protection?.ownerPassword).isNotEqualTo("correct horse")
        assertThat(protection?.ownerPassword).isNotEmpty()
        assertThat(protection?.permissions?.print).isTrue()
        assertThat(protection?.permissions?.copy).isFalse()
        assertThat(protection?.permissions?.modify).isTrue()
        assertThat(protection?.permissions?.annotate).isFalse()
    }

    @Test
    fun `protect with nothing restricted keeps the typed password as the owner password`() = runTest {
        val editor = ScriptedEditor(pages = 1)
        val work = File(createTempDirectory("protect-open").toFile(), "doc.pdf").apply { writeText("PDF") }

        ProtectStepExecutor(editor).run(
            StepContext("doc", "Doc", work, secret = "correct horse"),
            params("print" to true, "copy" to true, "modify" to true, "annotate" to true),
        )

        assertThat(editor.assemblies.single().protection?.ownerPassword).isEqualTo("correct horse")
    }

    @Test
    fun `protect fails with a reason, and writes nothing, when the run has no password`() = runTest {
        val editor = ScriptedEditor()
        val work = File(createTempDirectory("protect-none").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = ProtectStepExecutor(editor).run(StepContext("doc", "Doc", work), params())

        assertThat(outcome).isEqualTo(StepOutcome.Failed(ProtectStepExecutor.REASON_PASSWORD_MISSING))
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun `protect treats an empty password as no password`() = runTest {
        val editor = ScriptedEditor()
        val work = File(createTempDirectory("protect-empty").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = ProtectStepExecutor(editor).run(StepContext("doc", "Doc", work, secret = ""), params())

        assertThat(outcome).isEqualTo(StepOutcome.Failed(ProtectStepExecutor.REASON_PASSWORD_MISSING))
    }

    @Test
    fun `protect fails the step when the encrypted write is refused`() = runTest {
        val editor = ScriptedEditor(writeFails = true)
        val work = File(createTempDirectory("protect-fail").toFile(), "doc.pdf").apply { writeText("PDF") }

        val outcome = ProtectStepExecutor(editor).run(StepContext("doc", "Doc", work, secret = "pw"), params())

        assertThat(outcome).isEqualTo(StepOutcome.Failed(ProtectStepExecutor.REASON_PROTECT_FAILED))
    }

    @Test
    fun `protect refuses a permission that is not true or false`() {
        assertThat(ProtectStepExecutor(ScriptedEditor()).validate(params("print" to "yes"))).isEqualTo("print must be true or false")
        assertThat(ProtectStepExecutor(ScriptedEditor()).validate(params("print" to true))).isNull()
    }

    /** An editor whose reads and writes are scripted; everything else a step does not use is refused. */
    private class ScriptedEditor(
        private val pages: Int = 1,
        private val rotations: List<Int> = emptyList(),
        private val openAs: PdfOpenResult? = null,
        private val writeFails: Boolean = false,
    ) : PdfEditor {
        val assemblies = mutableListOf<PdfAssembly>()

        override suspend fun inspect(path: String, password: String?): PdfOpenResult = openAs ?: PdfOpenResult.Opened(
            PdfInfo(
                pageCount = pages,
                pages = (0 until pages).map { PdfPageInfo(612f, 792f, rotations.getOrElse(it) { 0 }) },
                bookmarks = emptyList(),
                encrypted = false,
                permissions = PdfPermissions.ALL,
            ),
        )

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
            assemblies += assembly
            return if (writeFails) PdfWriteResult.Failed("pdf_write_failed") else PdfWriteResult.Written(assembly.destination, 1L)
        }

        override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
            error("not used by a step")

        override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("not used by a step")

        override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
            error("not used by a step")

        override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
            error("not used by a step")
    }
}
