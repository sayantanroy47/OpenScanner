// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.versions

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/** The versioning service: snapshot before a change, restore as a new version, delete, and the retention policy (FR-LIB-012). */
class DocumentVersionsTest {
    private lateinit var root: File
    private lateinit var store: MemoryVersionStore
    private lateinit var files: DiskVersionFiles
    private var clock = 1_000L
    private lateinit var versions: DocumentVersions

    @Before
    fun setUp() {
        root = createTempDirectory("versions").toFile()
        store = MemoryVersionStore()
        files = DiskVersionFiles(root)
        versions = DocumentVersions(store, files, now = { clock += 1_000L; clock })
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
    fun `a snapshot keeps a copy of the current file, named for the change, with its size`() = runTest {
        writeCurrent("d1", "PDF version one")

        val id = versions.snapshot("d1", "compress")

        assertThat(id).isNotNull()
        val listed = versions.list("d1")
        assertThat(listed).hasSize(1)
        assertThat(listed.single().tool).isEqualTo("compress")
        assertThat(listed.single().sizeBytes).isEqualTo("PDF version one".length.toLong())
        assertThat(File(files.versionFile("d1", id!!).absolutePath).readText()).isEqualTo("PDF version one")
    }

    @Test
    fun `a snapshot of a document with no file is not made, so the change is not made either`() = runTest {
        assertThat(versions.snapshot("empty", "edit-pages")).isNull()
        assertThat(versions.list("empty")).isEmpty()
    }

    @Test
    fun `a snapshot with no tool name is refused`() = runTest {
        writeCurrent("d1", "PDF")
        assertThat(versions.snapshot("d1", " ")).isNull()
    }

    @Test
    fun `the history lists versions newest first`() = runTest {
        writeCurrent("d1", "PDF 1")
        versions.snapshot("d1", "edit-pages")
        writeCurrent("d1", "PDF 2")
        versions.snapshot("d1", "compress")

        val tools = versions.list("d1").map { it.tool }

        assertThat(tools).containsExactly("compress", "edit-pages").inOrder()
    }

    @Test
    fun `a restore makes the chosen version the current file, and keeps what it replaced as a new restore version`() = runTest {
        writeCurrent("d1", "PDF original")
        val original = versions.snapshot("d1", "edit-pages")!!
        writeCurrent("d1", "PDF after an edit")

        val restored = versions.restore("d1", original)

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
        val other = versions.snapshot("d2", "compress")!!

        assertThat(versions.restore("d1", other)).isFalse()
        assertThat(versions.restore("d1", "no-such-version")).isFalse()
        assertThat(currentText("d1")).isEqualTo("PDF now")
    }

    @Test
    fun `a restore whose version file cannot be read as a PDF leaves the current file as it is`() = runTest {
        writeCurrent("d1", "PDF now")
        val broken = versions.snapshot("d1", "compress")!!
        File(store.pathOf(broken)).writeText("not a pdf")

        assertThat(versions.restore("d1", broken)).isFalse()
        assertThat(currentText("d1")).isEqualTo("PDF now")
        assertThat(versions.list("d1").map { it.tool }).containsExactly("compress")
    }

    @Test
    fun `a deleted version loses its row and its file, and the document is untouched`() = runTest {
        writeCurrent("d1", "PDF")
        val id = versions.snapshot("d1", "compress")!!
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
            versions.snapshot("d1", "edit-$round", policy)
        }

        assertThat(versions.list("d1").map { it.tool }).containsExactly("edit-4", "edit-3").inOrder()
    }

    @Test
    fun `applying a retention policy reports how many versions it removed`() = runTest {
        for (round in 1..5) {
            writeCurrent("d1", "PDF $round")
            versions.snapshot("d1", "edit-$round")
        }

        val removed = versions.applyRetention("d1", RetentionPolicy(keepLast = 3))

        assertThat(removed).isEqualTo(2)
        assertThat(versions.list("d1")).hasSize(3)
    }

    @Test
    fun `the storage cost is the bytes all of a document's versions take`() = runTest {
        writeCurrent("d1", "12345")
        versions.snapshot("d1", "edit-1")
        writeCurrent("d1", "1234567890")
        versions.snapshot("d1", "edit-2")
        writeCurrent("d2", "999")
        versions.snapshot("d2", "edit-3")

        assertThat(versions.storageCost("d1")).isEqualTo(15L)
        assertThat(versions.storageCost("d2")).isEqualTo(3L)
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
    }

    /** Files on a real temporary directory; the PDF checks are a stand-in that accepts text starting with `PDF`. */
    private class DiskVersionFiles(private val root: File) : VersionFiles {
        override fun versionFile(documentId: String, versionId: String): File = File(root, "$documentId/versions/$versionId.pdf")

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

        override suspend fun pageCount(file: File): Int? = if (file.readText().startsWith("PDF")) 3 else null

        override suspend fun remove(path: String) {
            File(path).delete()
        }
    }
}
