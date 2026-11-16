// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.KitEntity
import app.openscanner.core.database.KitItemEntity
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPage
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.Exporter
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.domain.kit.KitExportMode
import app.openscanner.core.domain.kit.KitExporter
import app.openscanner.core.model.Document
import app.openscanner.core.model.KitId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeKitStore
import app.openscanner.core.testing.FakeMarkerPdfEditor
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.trashOver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import java.io.File

/** The kit screen's choice of export format, and the export it drives (FR-LIB-017). */
class KitViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    @get:Rule
    val main = MainDispatcherRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val kitStore = FakeKitStore()
    private val editor = FakeMarkerPdfEditor()

    private val pageSource = object : PageSource {
        override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean): List<ExportPage> =
            spec.pageRange.indices(document.pageCount).map { ExportPage(it, { ByteArray(8) }, 100, 100) }
    }

    /** A PDF exporter whose files hold one page per page it is given. */
    private inner class MarkerExporter : Exporter {
        override val format = ExportFormat.PDF

        override suspend fun export(
            document: Document,
            pages: List<ExportPage>,
            spec: ExportSpec,
            destination: String,
        ): ExportArtifact {
            val file = File(destination).apply { parentFile?.mkdirs() }
            file.writeText(FakeMarkerPdfEditor.markerOf(pages.size))
            return ExportArtifact(destination, format, format.mimeType, 100L * pages.size, "${document.title}.pdf")
        }
    }

    private fun viewModel(): KitViewModel = KitViewModel(
        kitId = KitId(KIT),
        kits = KitRepository(kitStore.kits, db.documents, dispatchers),
        documents = DocumentRepository(
            db.documents,
            db.pages,
            db.versions,
            temp.store,
            dispatchers,
            search = db.search,
            ocrResults = db.ocrResults,
        ),
        tiles = HomeTileRepository(kitStore.homeTiles, dispatchers),
        exporter = KitExporter(
            kits = KitRepository(kitStore.kits, db.documents, dispatchers),
            documents = DocumentRepository(
                db.documents,
                db.pages,
                db.versions,
                temp.store,
                dispatchers,
                search = db.search,
                ocrResults = db.ocrResults,
            ),
            exports = ExportDocument(ExporterRegistry(listOf(MarkerExporter())), temp.store, pageSource, dispatchers),
            fileStore = temp.store,
            editor = editor,
            dispatchers = dispatchers,
        ),
        trash = trashOver(
            DocumentRepository(db.documents, db.pages, db.versions, temp.store, dispatchers),
            dispatchers = dispatchers,
        ),
    )

    /** Runs [block] on a fresh screen with its state being watched, as the screen does while it is on show. */
    private fun screen(block: suspend (KitViewModel) -> Unit) = runBlocking {
        kitStore.seedKit(
            KitEntity(id = KIT, name = "Visa for Japan", template = null, sizeCapBytes = null, createdAt = CREATED, updatedAt = CREATED),
        )
        val vm = viewModel()
        val watch = launch(Dispatchers.Unconfined) { vm.state.collect {} }
        try {
            withTimeout(WAIT_MILLIS) { block(vm) }
        } finally {
            watch.cancel()
        }
    }

    @Test
    fun a_kit_starts_in_one_pdf() = screen { vm ->
        assertThat(vm.state.first { it.loaded }.exportMode).isEqualTo(KitExportMode.MERGED_PDF)
    }

    @Test
    fun choosing_separate_files_is_held_in_the_state() = screen { vm ->
        vm.state.first { it.loaded }
        vm.onAction(KitAction.ChooseExportMode(KitExportMode.ZIP))

        assertThat(vm.state.first { it.exportMode == KitExportMode.ZIP }.exportMode).isEqualTo(KitExportMode.ZIP)
    }

    @Test
    fun choosing_one_pdf_again_switches_back() = screen { vm ->
        vm.state.first { it.loaded }
        vm.onAction(KitAction.ChooseExportMode(KitExportMode.ZIP))
        vm.onAction(KitAction.ChooseExportMode(KitExportMode.MERGED_PDF))

        assertThat(vm.state.value.exportMode).isEqualTo(KitExportMode.MERGED_PDF)
    }

    @Test
    fun an_export_in_one_pdf_mode_is_one_pdf_with_a_bookmark_per_line() = screen { vm ->
        seedTwoLines()
        vm.state.first { it.loaded }

        vm.onAction(KitAction.Export)
        val export = vm.state.first { it.export != null || it.failed }.export

        assertThat(export).isNotNull()
        assertThat(export!!.mode).isEqualTo(KitExportMode.MERGED_PDF)
        assertThat(export.path).endsWith(".pdf")
        assertThat(export.included).isEqualTo(2)
        assertThat(editor.assemblies).hasSize(1)
        assertThat(editor.assemblies.single().bookmarks.map { it.title }).containsExactly("Passport photo", "Visa form").inOrder()
    }

    @Test
    fun an_export_after_choosing_separate_files_is_a_zip_and_merges_nothing() = screen { vm ->
        seedTwoLines()
        vm.state.first { it.loaded }
        vm.onAction(KitAction.ChooseExportMode(KitExportMode.ZIP))

        vm.onAction(KitAction.Export)
        val export = vm.state.first { it.export != null || it.failed }.export

        assertThat(export).isNotNull()
        assertThat(export!!.mode).isEqualTo(KitExportMode.ZIP)
        assertThat(export.path).endsWith(".zip")
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun a_new_screen_starts_in_one_pdf_again_because_the_choice_is_not_remembered() = screen { first ->
        first.state.first { it.loaded }
        first.onAction(KitAction.ChooseExportMode(KitExportMode.ZIP))
        first.state.first { it.exportMode == KitExportMode.ZIP }

        val second = viewModel()
        assertThat(second.state.first { it.loaded }.exportMode).isEqualTo(KitExportMode.MERGED_PDF)
    }

    @Test
    fun an_export_that_leaves_a_line_out_names_it_until_it_is_dismissed() = screen { vm ->
        document("doc-passport", "Passport", pages = 2)
        kitStore.seedItem(line(0, "Passport photo", "doc-passport"))
        kitStore.seedItem(
            KitItemEntity(
                id = "item-1",
                kitId = KIT,
                label = "Visa form",
                templateKey = null,
                documentId = null,
                position = 1,
                capBytes = null,
            ),
        )
        vm.state.first { it.loaded }

        vm.onAction(KitAction.Export)
        val made = vm.state.first { it.export != null || it.failed }

        // The file is written without the empty line, and the person is told which line it is missing.
        assertThat(made.export!!.included).isEqualTo(1)
        assertThat(made.skipped).containsExactly("Visa form")
        // Handing the file to the share sheet does not make the notice go: the file is still short of that line.
        vm.onAction(KitAction.ExportHandled)
        assertThat(vm.state.first { it.export == null }.skipped).containsExactly("Visa form")

        vm.onAction(KitAction.DismissError)
        assertThat(vm.state.first { it.skipped.isEmpty() }.skipped).isEmpty()
    }

    @Test
    fun an_empty_kit_fails_the_export_and_names_no_file() = screen { vm ->
        vm.state.first { it.loaded }

        vm.onAction(KitAction.Export)
        val state = vm.state.first { it.export != null || it.failed }

        assertThat(state.failed).isTrue()
        assertThat(state.export).isNull()
        assertThat(editor.assemblies).isEmpty()
    }

    private fun seedTwoLines() {
        document("doc-passport", "Passport", pages = 2)
        document("doc-visa", "Visa", pages = 1)
        kitStore.seedItem(line(0, "Passport photo", "doc-passport"))
        kitStore.seedItem(line(1, "Visa form", "doc-visa"))
    }

    private fun document(id: String, title: String, pages: Int) {
        db.seedDocument(
            DocumentEntity(
                id = id,
                kind = "SCAN",
                title = title,
                docType = "document",
                typeConfidence = null,
                pageCount = pages,
                sizeBytes = 0,
                pinned = false,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = CREATED,
                updatedAt = CREATED,
                trashedAt = null,
                isDraft = false,
            ),
        )
    }

    private fun line(position: Int, label: String, documentId: String) = KitItemEntity(
        id = "item-$position",
        kitId = KIT,
        label = label,
        templateKey = null,
        documentId = documentId,
        position = position,
        capBytes = null,
    )

    private companion object {
        const val KIT = "kit-1"
        const val CREATED = 1_700_000_000_000L
        const val WAIT_MILLIS = 5_000L
    }
}
