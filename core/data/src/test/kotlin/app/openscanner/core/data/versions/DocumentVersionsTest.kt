// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.versions

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/** The versioning service: snapshots of PDFs and page lists, restore as a new version, delete and retention (FR-LIB-012). */
class DocumentVersionsTest {
    private lateinit var root: File
    private lateinit var store: MemoryVersionStore
    private lateinit var files: DiskVersionFiles
    private var clock = 1_000L
    private lateinit var versions: DocumentVersions

    /** A PDF stand-in: text that starts with `PDF` is a readable file with three pages. */
    private val pageCount: suspend (File) -> Int? = { file -> if (file.readText().startsWith("PDF")) 3 else null }

    @Before
    fun setUp() {
        root = createTempDirectory("versions").toFile()
        store = MemoryVersionStore()
        files = DiskVersionFiles(root)
        versions = DocumentVersions(store, files, now = {
            clock += 1_000L
            clock
        })
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun writeCurrent(documentId: String, content: String) {
        File(root, "$documentId/original.pdf").apply { parentFile.mkdirs() }.writeText(content)
    }

    private fun currentText(documentId: String): String = File(root, "$documentId/original.pdf").readText()

    @Test
    fun `a PDF snapshot keeps a copy of the current file, named for the change, with its size`() = runTest {
        writeCurrent("d1", "PDF version one")

        val id = versions.snapshotPdf("d1", "compress")

        assertThat(id).isNotNull()
        val listed = versions.list("d1")
        assertThat(listed).hasSize(1)
        assertThat(listed.single().tool).isEqualTo("compress")
        assertThat(listed.single().kind).isEqualTo(DocumentVersions.KIND_PDF)
        assertThat(listed.single().sizeBytes).isEqualTo("PDF version one".length.toLong())
        assertThat(File(store.pathOf(id!!)).readText()).isEqualTo("PDF version one")
    }

    @Test
    fun `a snapshot of a document with no file is not made, so the change is not made either`() = runTest {
        assertThat(versions.snapshotPdf("empty", "edit-pages")).isNull()
        assertThat(versions.list("empty")).isEmpty()
    }

    @Test
    fun `a snapshot with no tool name is refused`() = runTest {
        writeCurrent("d1", "PDF")
        assertThat(versions.snapshotPdf("d1", " ")).isNull()
    }

    @Test
    fun `the history lists versions newest first`() = runTest {
        writeCurrent("d1", "PDF 1")
        versions.snapshotPdf("d1", "edit-pages")
        writeCurrent("d1", "PDF 2")
        versions.snapshotPdf("d1", "compress")

        assertThat(versions.list("d1").map { it.tool }).containsExactly("compress", "edit-pages").inOrder()
    }

    @Test
    fun `a page list snapshot is kept as a manifest, and restoring it writes the list back`() = runTest {
        files.manifest["d2"] = "pages-v1"
        val id = versions.snapshotManifest("d2", "delete-page")!!
        files.manifest["d2"] = "pages-v2"

        val restored = versions.restore("d2", id, pageCount)

        assertThat(restored).isTrue()
        assertThat(files.applied["d2"]).isEqualTo("pages-v1")
        val history = versions.list("d2")
        assertThat(history.map { it.kind }).containsExactly(DocumentVersions.KIND_MANIFEST, DocumentVersions.KIND_MANIFEST).inOrder()
        assertThat(history.first().tool).isEqualTo(DocumentVersions.TOOL_RESTORE)
    }

    @Test
    fun `a page list snapshot of a document with no page list is not made`() = runTest {
        assertThat(versions.snapshotManifest("none", "purge")).isNull()
    }

    @Test
    fun `a restore makes the chosen version the current file, and keeps what it replaced as a new restore version`() = runTest {
        writeCurrent("d1", "PDF original")
        val original = versions.snapshotPdf("d1", "edit-pages")!!
        writeCurrent("d1", "PDF after an edit")

        val restored = versions.restore("d1", original, pageCount)

        assertThat(restored).isTrue()
        assertThat(currentText("d1")).isEqualTo("PDF original")
        val history = versions.list("d1")
        assertThat(history).hasSize(2)
        assertThat(history.first().tool).isEqualTo(DocumentVersions.TOOL_RESTORE)
        assertThat(history.map { File(store.pathOf(it.id)).readText() }).contains("PDF after an edit")
    }

    @Test
    fun `a restore of a version the document does not have leaves the current file as it is`() = runTest {
        writeCurrent("d1", "PDF now")
        writeCurrent("d2", "PDF other")
        val other = versions.snapshotPdf("d2", "compress")!!

        assertThat(versions.restore("d1", other, pageCount)).isFalse()
        assertThat(versions.restore("d1", "no-such-version", pageCount)).isFalse()
        assertThat(currentText("d1")).isEqualTo("PDF now")
    }

    @Test
    fun `a restore whose version cannot be read as a PDF leaves the current file as it is`() = runTest {
        writeCurrent("d1", "PDF now")
        val broken = versions.snapshotPdf("d1", "compress")!!
        File(store.pathOf(broken)).writeText("not a pdf")

        assertThat(versions.restore("d1", broken, pageCount)).isFalse()
        assertThat(currentText("d1")).isEqualTo("PDF now")
        assertThat(versions.list("d1").map { it.tool }).containsExactly("compress")
    }

    @Test
    fun `a deleted version loses its row and its file, and the document is untouched`() = runTest {
        writeCurrent("d1", "PDF")
        val id = versions.snapshotPdf("d1", "compress")!!
        val path = store.pathOf(id)

        versions.delete(id)

        assertThat(versions.list("d1")).isEmpty()
        assertThat(File(path).exists()).isFalse()
        assertThat(currentText("d1")).isEqualTo("PDF")
    }

    @Test
    fun `the retention policy is applied after each snapshot, so only the newest versions stay`() = runTest {
        val policy = RetentionPolicy(keepLast = 2)
        for (round in 1..4) {
            writeCurrent("d1", "PDF $round")
            versions.snapshotPdf("d1", "edit-$round", policy)
        }

        assertThat(versions.list("d1").map { it.tool }).containsExactly("edit-4", "edit-3").inOrder()
    }

    @Test
    fun `applying a retention policy reports how many versions it removed`() = runTest {
        for (round in 1..5) {
            writeCurrent("d1", "PDF $round")
            versions.snapshotPdf("d1", "edit-$round")
        }

        assertThat(versions.applyRetention("d1", RetentionPolicy(keepLast = 3))).isEqualTo(2)
        assertThat(versions.list("d1")).hasSize(3)
    }

    @Test
    fun `the storage cost is the bytes all of a document's versions take`() = runTest {
        writeCurrent("d1", "12345")
        versions.snapshotPdf("d1", "edit-1")
        writeCurrent("d1", "1234567890")
        versions.snapshotPdf("d1", "edit-2")
        writeCurrent("d2", "999")
        versions.snapshotPdf("d2", "edit-3")

        assertThat(versions.storageCost("d1")).isEqualTo(15L)
        assertThat(versions.storageCost("d2")).isEqualTo(3L)
    }

    @Test
    fun `a retention source is applied after every snapshot that has no policy of its own`() = runTest {
        versions.retentionSource = { RetentionPolicy(keepLast = 2) }
        for (round in 1..3) {
            writeCurrent("d1", "PDF $round")
            versions.snapshotPdf("d1", "edit-$round")
        }

        assertThat(versions.list("d1").map { it.tool }).containsExactly("edit-3", "edit-2").inOrder()
    }

    @Test
    fun `a sweep removes what the policy does not keep from every document and reports the bytes freed`() = runTest {
        writeCurrent("d1", "PDF 1")
        versions.snapshotPdf("d1", "edit-1")
        writeCurrent("d1", "PDF 22")
        versions.snapshotPdf("d1", "edit-2")
        writeCurrent("d1", "PDF 333")
        versions.snapshotPdf("d1", "edit-3")
        writeCurrent("d2", "PDF 4444")
        versions.snapshotPdf("d2", "edit-4")

        val sweep = versions.sweep(RetentionPolicy(keepLast = 1))

        assertThat(sweep.removed).isEqualTo(2)
        assertThat(sweep.bytesFreed).isEqualTo(11L)
        assertThat(versions.list("d1").map { it.tool }).containsExactly("edit-3")
        assertThat(versions.list("d2").map { it.tool }).containsExactly("edit-4")
    }

    @Test
    fun `the total storage cost is the bytes every document's versions take together`() = runTest {
        writeCurrent("d1", "12345")
        versions.snapshotPdf("d1", "edit-1")
        writeCurrent("d2", "999")
        versions.snapshotPdf("d2", "edit-2")

        assertThat(versions.documentIds()).containsExactly("d1", "d2")
        assertThat(versions.totalStorageCost()).isEqualTo(8L)
    }

    @Test
    fun `the file a version keeps is read back, and an unknown version has none`() = runTest {
        writeCurrent("d1", "PDF 7")
        val id = versions.snapshotPdf("d1", "edit-1")!!

        assertThat(versions.fileOf(id)?.readText()).isEqualTo("PDF 7")
        assertThat(versions.fileOf("no-such-version")).isNull()
    }

    /** Rows in memory; the path of each is kept so a test can read a version's file. */
    private class MemoryVersionStore : VersionStore {
        private val rows = linkedMapOf<String, StoredVersion>()

        fun pathOf(versionId: String): String = rows.getValue(versionId).path

        override suspend fun list(documentId: String): List<VersionRecord> =
            rows.values.filter { it.record.documentId == documentId }.map { it.record }

        override suspend fun get(versionId: String): StoredVersion? = rows[versionId]

        override suspend fun insert(version: VersionRecord, path: String) {
            rows[version.id] = StoredVersion(version, path)
        }

        override suspend fun delete(versionId: String) {
            rows.remove(versionId)
        }

        override suspend fun documentIds(): List<String> = rows.values.map { it.record.documentId }.distinct()
    }

    /** Files on a real temporary directory, and page lists held in memory. */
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
}
