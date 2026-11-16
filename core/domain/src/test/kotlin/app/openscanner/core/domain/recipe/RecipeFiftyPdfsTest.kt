// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.recipe

import app.openscanner.core.domain.recipe.steps.CompressStepExecutor
import app.openscanner.core.domain.recipe.steps.PageNumbersStepExecutor
import app.openscanner.core.domain.recipe.steps.RenameStepExecutor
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The acceptance test of FR-WFL-003 (phase 5.5): a recipe processes fifty PDFs unattended. The engine, the codec and the three steps are the
 * real ones, read from the recipe's JSON the way an import reads it; only the PDF writer is a fake, which records what it was asked to do.
 */
class RecipeFiftyPdfsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val editor = RecordingEditor()

    private val json = """
        {
          "schema": "openscanner.recipe",
          "schemaVersion": 1,
          "name": "Archive",
          "steps": [
            {"type": "compress", "params": {"maxDpi": 150, "jpegQuality": 70}},
            {"type": "page-numbers", "params": {"format": "Page {page} of {pages}"}},
            {"type": "rename", "params": {"template": "{title}"}}
          ]
        }
    """.trimIndent()

    private fun registry() = RecipeStepRegistry(
        listOf(
            CompressStepExecutor(editor),
            PageNumbersStepExecutor(editor) { ByteArray(16) },
            RenameStepExecutor(),
        ),
    )

    private fun recipe(registry: RecipeStepRegistry): PdfRecipe =
        (PdfRecipeCodec.decode(json, registry) as RecipeImport.Imported).recipe

    @Test
    fun `a recipe processes fifty PDFs unattended, every document published with every step done`() = runTest {
        val registry = registry()
        val files = DiskRecipeFiles(folder.newFolder("work"))
        val engine = RecipeEngine(registry, MemoryRunStore(), files)
        val documents = sourceDocuments(folder.newFolder("sources"), 50)

        val summary = engine.start("archive-run", recipe(registry), documents)

        assertThat(summary.finished).isTrue()
        assertThat(summary.items).hasSize(50)
        assertThat(summary.succeeded).isEqualTo(50)
        assertThat(summary.failed).isEqualTo(0)
        assertThat(summary.items.map { it.publishedId }).containsExactlyElementsIn(documents.map { "published-${it.documentId}" })
        assertThat(files.published.map { it.second }).containsExactlyElementsIn(documents.map { it.title })
    }

    @Test
    fun `every document is compressed once and numbered once, and the compression comes first`() = runTest {
        val registry = registry()
        val engine = RecipeEngine(registry, MemoryRunStore(), DiskRecipeFiles(folder.newFolder("work")))
        val documents = sourceDocuments(folder.newFolder("sources"), 50)

        engine.start("archive-run", recipe(registry), documents)

        assertThat(editor.log.count { it.startsWith("assemble:") }).isEqualTo(50)
        assertThat(editor.log.count { it.startsWith("edit:") }).isEqualTo(50)
        documents.forEach { document ->
            val name = "${document.documentId}.pdf"
            val steps = editor.log.filter { it.endsWith(":$name") }
            assertThat(steps).containsExactly("assemble:$name", "edit:$name").inOrder()
        }
    }

    @Test
    fun `a document whose compression fails is left out of the publish and the other forty-nine finish`() = runTest {
        val registry = registry()
        val files = DiskRecipeFiles(folder.newFolder("work"))
        val engine = RecipeEngine(registry, MemoryRunStore(), files)
        val documents = sourceDocuments(folder.newFolder("sources"), 50)
        editor.failAssembleFor = "doc7.pdf"

        val summary = engine.start("archive-run", recipe(registry), documents)

        assertThat(summary.succeeded).isEqualTo(49)
        assertThat(summary.failed).isEqualTo(1)
        val failed = summary.items.single { it.state == RecipeItemState.FAILED }
        assertThat(failed.documentId).isEqualTo("doc7")
        assertThat(failed.failedStep).isEqualTo(CompressStepExecutor.TYPE)
        assertThat(files.published.map { it.first }).doesNotContain("doc7")
        assertThat(files.published).hasSize(49)
    }

    @Test
    fun `the run is recorded before it starts, so a run the worker finds later has all fifty documents queued`() = runTest {
        val registry = registry()
        val store = MemoryRunStore()
        val engine = RecipeEngine(registry, store, DiskRecipeFiles(folder.newFolder("work")))
        val documents = sourceDocuments(folder.newFolder("sources"), 50)

        engine.create("queued-run", recipe(registry), documents)
        val persisted = store.load("queued-run")

        assertThat(persisted).isNotNull()
        assertThat(persisted!!.finished).isFalse()
        assertThat(persisted.items.map { it.state }.toSet()).containsExactly(RecipeItemState.QUEUED)
        assertThat(editor.log).isEmpty()

        engine.resume("queued-run")
        assertThat(store.load("queued-run")!!.items.count { it.state == RecipeItemState.DONE }).isEqualTo(50)
    }

    /** A PDF writer that records each call by the file it touched, in order, and never writes. */
    private class RecordingEditor : PdfEditor {
        val log = mutableListOf<String>()
        var failAssembleFor: String? = null

        override suspend fun inspect(path: String, password: String?): PdfOpenResult = PdfOpenResult.Opened(
            PdfInfo(
                pageCount = 2,
                pages = listOf(PdfPageInfo(612f, 792f, 0), PdfPageInfo(612f, 792f, 0)),
                bookmarks = emptyList(),
                encrypted = false,
                permissions = PdfPermissions.ALL,
            ),
        )

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
            val name = File(assembly.sources.first().path).name
            log += "assemble:$name"
            return if (name ==
                failAssembleFor
            )
                PdfWriteResult.Failed("pdf_write_failed")
            else
                PdfWriteResult.Written(assembly.destination, 1L)
        }

        override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult {
            log += "edit:${File(path).name}"
            return PdfContentResult.Saved(sizeBytes = 1L, wholeFile = false)
        }

        override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
            error("not used by these steps")

        override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("not used by these steps")

        override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
            error("not used by these steps")
    }
}
