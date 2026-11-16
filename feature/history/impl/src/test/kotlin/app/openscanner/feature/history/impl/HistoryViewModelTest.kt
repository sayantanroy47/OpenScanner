// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.data.versions.StoredVersion
import app.openscanner.core.data.versions.VersionFiles
import app.openscanner.core.data.versions.VersionRecord
import app.openscanner.core.data.versions.VersionStore
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.RasterizedPage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Instant

/**
 * The version history ViewModel (FR-LIB-012, phase 5.5): what loads, what a selection previews, and what restore, undo and delete do
 * and report. The versions are the real [DocumentVersions] over in-memory rows and files on a temporary folder; the editor and the
 * rasterizer are fakes, and nothing is rendered.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var root: File
    private lateinit var store: MemoryVersionStore
    private lateinit var files: DiskVersionFiles
    private lateinit var versions: DocumentVersions
    private lateinit var editor: FakeEditor
    private lateinit var rasterizer: FakeRasterizer
    private var clock = 1_000L

    private val lease = Document(
        id = DocumentId("doc"),
        kind = DocumentKind.PDF,
        title = "Lease",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        root = folder.root
        store = MemoryVersionStore()
        files = DiskVersionFiles(root)
        versions = DocumentVersions(store, files, now = {
            clock += 1_000L
            clock
        })
        editor = FakeEditor()
        rasterizer = FakeRasterizer()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun writeCurrent(content: String) {
        File(root, "doc/original.pdf").apply { parentFile.mkdirs() }.writeText(content)
    }

    private fun currentText(): String = File(root, "doc/original.pdf").readText()

    private fun viewModel(document: Document? = lease): HistoryViewModel = HistoryViewModel(
        documentId = DocumentId("doc"),
        documents = FakeHistoryDocuments(document),
        versions = versions,
        editor = editor,
        rasterizer = rasterizer,
        dispatchers = TestDispatchers(eager = true),
    )

    @Test
    fun `the versions load newest first, with the document's title`() = runTest {
        writeCurrent("PDF one")
        versions.snapshotPdf("doc", "edit-pages")
        writeCurrent("PDF two")
        versions.snapshotPdf("doc", "compress")

        val model = viewModel()

        val state = model.state.value
        assertThat(state.loading).isFalse()
        assertThat(state.missing).isFalse()
        assertThat(state.title).isEqualTo("Lease")
        assertThat(state.versions.map { it.tool }).containsExactly("compress", "edit-pages").inOrder()
    }

    @Test
    fun `a document that is not in the library is reported as missing, and lists nothing`() = runTest {
        writeCurrent("PDF one")
        versions.snapshotPdf("doc", "edit-pages")

        val state = viewModel(document = null).state.value

        assertThat(state.missing).isTrue()
        assertThat(state.loading).isFalse()
        assertThat(state.versions).isEmpty()
    }

    @Test
    fun `a document that cannot be read is a failure to try again, not a document that is gone`() = runTest {
        writeCurrent("PDF one")
        versions.snapshotPdf("doc", "edit-pages")
        val documents = FlakyHistoryDocuments(lease, failing = true)
        val model = HistoryViewModel(
            documentId = DocumentId("doc"),
            documents = documents,
            versions = versions,
            editor = editor,
            rasterizer = rasterizer,
            dispatchers = TestDispatchers(eager = true),
        )

        assertThat(model.state.value.readFailed).isTrue()
        assertThat(model.state.value.missing).isFalse()
        assertThat(model.state.value.loading).isFalse()

        documents.failing = false
        model.onAction(HistoryAction.Retry)

        assertThat(model.state.value.readFailed).isFalse()
        assertThat(model.state.value.missing).isFalse()
        assertThat(model.state.value.title).isEqualTo("Lease")
        assertThat(model.state.value.versions).hasSize(1)
    }

    @Test
    fun `the storage the versions take is the sum of their sizes`() = runTest {
        writeCurrent("12345")
        versions.snapshotPdf("doc", "edit-pages")
        writeCurrent("1234567890")
        versions.snapshotPdf("doc", "compress")

        assertThat(viewModel().state.value.storageBytes).isEqualTo(15L)
    }

    @Test
    fun `selecting a PDF version previews its first page, drawn at screen resolution`() = runTest {
        writeCurrent("PDF one")
        val id = versions.snapshotPdf("doc", "edit-pages")!!
        val model = viewModel()

        model.onAction(HistoryAction.Select(id))

        val preview = model.state.value.preview
        assertThat(model.state.value.selectedId).isEqualTo(id)
        assertThat(preview).isInstanceOf(HistoryPreview.Page::class.java)
        val page = preview as HistoryPreview.Page
        assertThat(page.jpeg.contentEquals(byteArrayOf(9, 8, 7))).isTrue()
        assertThat(page.widthPx).isEqualTo(612)
        assertThat(page.heightPx).isEqualTo(792)
        assertThat(rasterizer.lastDpi).isEqualTo(96)
        assertThat(rasterizer.lastMaxLongEdgePx).isEqualTo(1024)
    }

    @Test
    fun `a PDF version whose file is gone has no preview`() = runTest {
        writeCurrent("PDF one")
        val id = versions.snapshotPdf("doc", "edit-pages")!!
        File(store.pathOf(id)).delete()
        val model = viewModel()

        model.onAction(HistoryAction.Select(id))

        assertThat(model.state.value.preview).isEqualTo(HistoryPreview.Unavailable)
    }

    @Test
    fun `a PDF version the rasterizer cannot draw has no preview`() = runTest {
        writeCurrent("PDF one")
        val id = versions.snapshotPdf("doc", "edit-pages")!!
        File(store.pathOf(id)).writeText("junk")
        val model = viewModel()

        model.onAction(HistoryAction.Select(id))

        assertThat(model.state.value.preview).isEqualTo(HistoryPreview.Unavailable)
    }

    @Test
    fun `selecting a scan version reports how many pages its page list held`() = runTest {
        files.manifest["doc"] = """{"pages":[{"id":"a"},{"id":"b"},{"id":"c"},{"id":"d"}]}"""
        val id = versions.snapshotManifest("doc", "delete-page")!!
        val model = viewModel()

        model.onAction(HistoryAction.Select(id))

        assertThat(model.state.value.preview).isEqualTo(HistoryPreview.Pages(4))
    }

    @Test
    fun `a scan version whose page list cannot be read has no preview`() = runTest {
        files.manifest["doc"] = "not a page list"
        val id = versions.snapshotManifest("doc", "delete-page")!!
        val model = viewModel()

        model.onAction(HistoryAction.Select(id))

        assertThat(model.state.value.preview).isEqualTo(HistoryPreview.Unavailable)
    }

    @Test
    fun `selecting another version drops the delete confirmation and the old preview`() = runTest {
        writeCurrent("PDF one")
        val first = versions.snapshotPdf("doc", "edit-pages")!!
        writeCurrent("PDF two")
        val second = versions.snapshotPdf("doc", "compress")!!
        val model = viewModel()
        model.onAction(HistoryAction.Select(first))
        model.onAction(HistoryAction.AskDelete)

        model.onAction(HistoryAction.Select(second))

        assertThat(model.state.value.selectedId).isEqualTo(second)
        assertThat(model.state.value.confirmingDelete).isFalse()
    }

    @Test
    fun `restoring a PDF version makes it the current file, keeps the state it replaced, and tells the screen`() = runTest {
        writeCurrent("PDF original")
        val original = versions.snapshotPdf("doc", "edit-pages")!!
        writeCurrent("PDF after an edit")
        val model = viewModel()

        model.onAction(HistoryAction.Restore(original))

        assertThat(currentText()).isEqualTo("PDF original")
        val state = model.state.value
        assertThat(state.message).isEqualTo(HistoryMessage.RESTORED)
        assertThat(state.restoredToken).isEqualTo(1L)
        assertThat(state.versions.first().tool).isEqualTo(DocumentVersions.TOOL_RESTORE)
        assertThat(state.versions).hasSize(2)
    }

    @Test
    fun `each successful restore moves the token on, so the screen offers Undo once per restore`() = runTest {
        writeCurrent("PDF one")
        val one = versions.snapshotPdf("doc", "edit-pages")!!
        writeCurrent("PDF two")
        val two = versions.snapshotPdf("doc", "edit-pages")!!
        val model = viewModel()

        model.onAction(HistoryAction.Restore(one))
        model.onAction(HistoryAction.Restore(two))

        assertThat(model.state.value.restoredToken).isEqualTo(2L)
    }

    @Test
    fun `undo after a restore puts back the state the restore replaced`() = runTest {
        writeCurrent("PDF original")
        val original = versions.snapshotPdf("doc", "edit-pages")!!
        writeCurrent("PDF after an edit")
        val model = viewModel()
        model.onAction(HistoryAction.Restore(original))

        model.onAction(HistoryAction.UndoRestore)

        assertThat(currentText()).isEqualTo("PDF after an edit")
        assertThat(model.state.value.message).isEqualTo(HistoryMessage.UNDONE)
    }

    @Test
    fun `a second undo with nothing to undo does nothing harmful`() = runTest {
        writeCurrent("PDF original")
        val original = versions.snapshotPdf("doc", "edit-pages")!!
        writeCurrent("PDF after an edit")
        val model = viewModel()
        model.onAction(HistoryAction.Restore(original))
        model.onAction(HistoryAction.UndoRestore)
        val before = model.state.value.versions

        model.onAction(HistoryAction.UndoRestore)

        assertThat(currentText()).isEqualTo("PDF after an edit")
        assertThat(model.state.value.message).isEqualTo(HistoryMessage.UNDONE)
        assertThat(model.state.value.versions).isEqualTo(before)
    }

    @Test
    fun `restoring a version the document does not have says so, and offers no undo`() = runTest {
        writeCurrent("PDF now")
        val model = viewModel()

        model.onAction(HistoryAction.Restore("no-such-version"))

        assertThat(currentText()).isEqualTo("PDF now")
        assertThat(model.state.value.message).isEqualTo(HistoryMessage.RESTORE_FAILED)
        assertThat(model.state.value.restoredToken).isNull()
    }

    @Test
    fun `a version the editor cannot open is not restored, and the document keeps its state`() = runTest {
        writeCurrent("PDF now")
        val broken = versions.snapshotPdf("doc", "compress")!!
        File(store.pathOf(broken)).writeText("junk")
        val model = viewModel()

        model.onAction(HistoryAction.Restore(broken))

        assertThat(currentText()).isEqualTo("PDF now")
        assertThat(model.state.value.message).isEqualTo(HistoryMessage.RESTORE_FAILED)
        assertThat(model.state.value.restoredToken).isNull()
    }

    @Test
    fun `a restore with nothing to keep makes the restore, and offers no undo`() = runTest {
        writeCurrent("PDF old")
        val old = versions.snapshotPdf("doc", "edit-pages")!!
        File(root, "doc/original.pdf").delete()
        val model = viewModel()

        model.onAction(HistoryAction.Restore(old))
        assertThat(model.state.value.restoredToken).isEqualTo(1L)
        model.onAction(HistoryAction.UndoRestore)

        // Nothing was kept before the restore, so Undo has no target: the document stays as the restore made it.
        assertThat(currentText()).isEqualTo("PDF old")
        assertThat(model.state.value.message).isEqualTo(HistoryMessage.RESTORED)
        assertThat(model.state.value.restoredToken).isEqualTo(1L)
    }

    @Test
    fun `restoring a page list writes it back through the same path, and undo writes the replaced list back`() = runTest {
        files.manifest["doc"] = "pages-v1"
        val v1 = versions.snapshotManifest("doc", "delete-page")!!
        files.manifest["doc"] = "pages-v2"
        val model = viewModel()

        model.onAction(HistoryAction.Restore(v1))

        assertThat(files.applied["doc"]).isEqualTo("pages-v1")
        assertThat(model.state.value.message).isEqualTo(HistoryMessage.RESTORED)

        model.onAction(HistoryAction.UndoRestore)

        assertThat(files.applied["doc"]).isEqualTo("pages-v2")
        assertThat(model.state.value.message).isEqualTo(HistoryMessage.UNDONE)
    }

    @Test
    fun `asking to delete leaves the version in place until it is confirmed`() = runTest {
        writeCurrent("PDF one")
        val id = versions.snapshotPdf("doc", "edit-pages")!!
        val model = viewModel()

        model.onAction(HistoryAction.AskDelete)

        assertThat(model.state.value.confirmingDelete).isTrue()
        assertThat(model.state.value.versions.map { it.id }).containsExactly(id)
        assertThat(File(store.pathOf(id)).isFile).isTrue()
    }

    @Test
    fun `cancelling the delete keeps the version`() = runTest {
        writeCurrent("PDF one")
        val id = versions.snapshotPdf("doc", "edit-pages")!!
        val model = viewModel()
        model.onAction(HistoryAction.AskDelete)

        model.onAction(HistoryAction.CancelDelete)

        assertThat(model.state.value.confirmingDelete).isFalse()
        assertThat(model.state.value.versions.map { it.id }).containsExactly(id)
    }

    @Test
    fun `confirming the delete removes the version, clears its selection and says so`() = runTest {
        writeCurrent("PDF one")
        val id = versions.snapshotPdf("doc", "edit-pages")!!
        val path = store.pathOf(id)
        val model = viewModel()
        model.onAction(HistoryAction.Select(id))
        model.onAction(HistoryAction.AskDelete)

        model.onAction(HistoryAction.ConfirmDelete(id))

        val state = model.state.value
        assertThat(state.versions).isEmpty()
        assertThat(state.selectedId).isNull()
        assertThat(state.preview).isEqualTo(HistoryPreview.None)
        assertThat(state.confirmingDelete).isFalse()
        assertThat(state.message).isEqualTo(HistoryMessage.DELETED)
        assertThat(File(path).exists()).isFalse()
    }

    @Test
    fun `deleting a version that is not selected keeps the selection`() = runTest {
        writeCurrent("PDF one")
        val first = versions.snapshotPdf("doc", "edit-pages")!!
        writeCurrent("PDF two")
        val second = versions.snapshotPdf("doc", "compress")!!
        val model = viewModel()
        model.onAction(HistoryAction.Select(first))

        model.onAction(HistoryAction.ConfirmDelete(second))

        assertThat(model.state.value.selectedId).isEqualTo(first)
        assertThat(model.state.value.versions.map { it.id }).containsExactly(first)
    }

    @Test
    fun `a version the store still lists after the delete is reported as not deleted`() = runTest {
        writeCurrent("PDF one")
        val id = versions.snapshotPdf("doc", "edit-pages")!!
        store.keepOnDelete = true
        val model = viewModel()

        model.onAction(HistoryAction.ConfirmDelete(id))

        assertThat(model.state.value.message).isEqualTo(HistoryMessage.DELETE_FAILED)
        assertThat(model.state.value.versions.map { it.id }).containsExactly(id)
    }

    /** Rows in memory; the path of each is kept so a test can read a version's file. */
    private class MemoryVersionStore : VersionStore {
        private val rows = linkedMapOf<String, StoredVersion>()

        /** When true, a delete leaves the row in place, as a store that failed to write would. */
        var keepOnDelete = false

        fun pathOf(versionId: String): String = rows.getValue(versionId).path

        override suspend fun list(documentId: String): List<VersionRecord> =
            rows.values.filter { it.record.documentId == documentId }.map { it.record }

        override suspend fun get(versionId: String): StoredVersion? = rows[versionId]

        override suspend fun insert(version: VersionRecord, path: String) {
            rows[version.id] = StoredVersion(version, path)
        }

        override suspend fun delete(versionId: String) {
            if (!keepOnDelete) rows.remove(versionId)
        }

        override suspend fun documentIds(): List<String> = rows.values.map { it.record.documentId }.distinct()
    }

    /** Files on a real temporary folder, and page lists held in memory. */
    private class DiskVersionFiles(private val root: File) : VersionFiles {
        val manifest = mutableMapOf<String, String>()
        val applied = mutableMapOf<String, String>()

        override fun versionFile(documentId: String, versionId: String, kind: String): File =
            File(root, "$documentId/versions/$versionId.${if (kind == DocumentVersions.KIND_MANIFEST) "json" else "pdf"}")

        override fun currentFile(documentId: String): File? = File(root, "$documentId/original.pdf").takeIf { it.isFile }

        override fun workFile(documentId: String): File = File(root, "$documentId/original.pdf.work")

        override suspend fun copy(documentId: String, target: File): Boolean {
            target.parentFile?.mkdirs()
            File(root, "$documentId/original.pdf").copyTo(target, overwrite = true)
            return true
        }

        override suspend fun adopt(documentId: String, source: File, pageCount: Int): Boolean {
            source.copyTo(File(root, "$documentId/original.pdf"), overwrite = true)
            return true
        }

        override suspend fun currentManifest(documentId: String): String? = manifest[documentId]

        override suspend fun applyManifest(documentId: String, manifest: String): Boolean {
            applied[documentId] = manifest
            return true
        }

        override suspend fun writeText(target: File, text: String): Boolean {
            target.parentFile?.mkdirs()
            target.writeText(text)
            return true
        }

        override suspend fun readText(file: File): String? = file.takeIf { it.isFile }?.readText()

        override suspend fun remove(path: String) {
            File(path).delete()
        }
    }

    /** A PDF stand-in: text that starts with `PDF` is a readable file of three pages; anything else is unreadable. */
    private class FakeEditor : PdfEditor {
        override suspend fun inspect(path: String, password: String?): PdfOpenResult =
            if (File(path).readText().startsWith("PDF")) {
                PdfOpenResult.Opened(
                    PdfInfo(
                        pageCount = 3,
                        pages = emptyList(),
                        bookmarks = emptyList(),
                        encrypted = false,
                        permissions = PdfPermissions.ALL,
                    ),
                )
            } else {
                PdfOpenResult.Unreadable("pdf_unreadable")
            }

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult = error("not used by this test")

        override suspend fun editInPlace(
            path: String,
            password: String?,
            pages: List<PdfSourcePage>,
        ): PdfInPlaceResult = error("not used by this test")

        override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("not used by this test")

        override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
            error("not used by this test")

        override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
            error("not used by this test")
    }

    /** Draws a readable PDF as a fixed picture, and records the resolution it was asked for. */
    private class FakeRasterizer : DocumentRasterizer {
        var lastDpi: Int? = null
        var lastMaxLongEdgePx: Int? = null

        override suspend fun pageCount(file: File): Int = 3

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? {
            lastDpi = dpi
            lastMaxLongEdgePx = maxLongEdgePx
            return if (file.readText().startsWith("PDF")) RasterizedPage(byteArrayOf(9, 8, 7), widthPx = 612, heightPx = 792) else null
        }
    }

    private class FakeHistoryDocuments(private val document: Document?) : HistoryDocuments {
        override suspend fun document(id: DocumentId): Document? = document
    }

    /** Fails to read while [failing] is set, the way a busy database does. */
    private class FlakyHistoryDocuments(private val document: Document?, var failing: Boolean) : HistoryDocuments {
        override suspend fun document(id: DocumentId): Document? {
            if (failing) error("the database is busy")
            return document
        }
    }
}
