// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.FolderUnavailableException
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.time.Instant

/** A vault in memory: folders and files with the paths a test asserts on, and the switches a test flips to fail a step. */
internal class MemoryObsidianStore : ObsidianStore {
    override val root: String = "root"

    private class Node(val parent: String, var name: String, val folder: Boolean, val bytes: ByteArray?)

    private val nodes = linkedMapOf<String, Node>()
    private var next = 0

    var refuseCreate = false
    var refuseRename = false

    /** When set, a write throws it: an IO error such as a full phone. */
    var failCreate: Throwable? = null

    /** When set, the vault's folder is gone (a removed SD card): listing it says so, as the Storage Access Framework store does. */
    var vaultGone = false

    override fun listAll(parent: String): List<ObsidianFile> = nodes
        .also { if (vaultGone) throw FolderUnavailableException() }
        .filter { (_, node) -> !node.folder && node.parent == parent }
        .map { (id, node) -> ObsidianFile(id, node.name, (node.bytes?.size ?: 0).toLong()) }

    override fun rename(id: String, name: String): Boolean {
        val node = nodes[id] ?: return false
        if (refuseRename) return false
        node.name = name
        return true
    }

    /** When set, the size the store reports back for every file it has written. */
    var reportedSize: Long? = null

    override fun folder(parent: String, name: String): String {
        nodes.entries.firstOrNull { it.value.folder && it.value.parent == parent && it.value.name == name }?.let { return it.key }
        val id = "n${++next}"
        nodes[id] = Node(parent, name, folder = true, bytes = null)
        return id
    }

    override fun filesNamed(parent: String, name: String): List<ObsidianFile> = nodes
        .filter { (_, node) -> !node.folder && node.parent == parent && node.name == name }
        .map { (id, node) -> ObsidianFile(id, node.name, (node.bytes?.size ?: 0).toLong()) }

    override fun create(parent: String, name: String, mimeType: String, write: (OutputStream) -> Unit): ObsidianFile? {
        if (refuseCreate) return null
        failCreate?.let { throw it }
        val buffer = ByteArrayOutputStream()
        write(buffer)
        val id = "n${++next}"
        nodes[id] = Node(parent, name, folder = false, bytes = buffer.toByteArray())
        return ObsidianFile(id, name, buffer.size().toLong())
    }

    /** When set, the vault reports no size for any file (its SIZE column is empty). */
    var sizeUnknown = false

    override fun sizeOf(id: String): Long? = if (sizeUnknown) null else reportedSize ?: nodes[id]?.bytes?.size?.toLong()

    override fun hashOf(id: String): String? = nodes[id]?.bytes?.let { sha256Hex(it) }

    override fun delete(id: String) {
        nodes.remove(id)
    }

    /** Every file's path from the root, such as `OpenScanner/attachments/Invoice.pdf`, sorted. */
    fun paths(): List<String> = nodes.filter { !it.value.folder }.keys.map(::pathOf).sorted()

    /** The bytes of the file at [path], or null when there is none. */
    fun read(path: String): ByteArray? = nodes.entries.firstOrNull { !it.value.folder && pathOf(it.key) == path }?.value?.bytes

    private fun pathOf(id: String): String {
        val node = nodes.getValue(id)
        return if (node.parent == root) node.name else pathOf(node.parent) + "/" + node.name
    }
}

class ObsidianWriterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val store = MemoryObsidianStore()

    private fun file(name: String, bytes: ByteArray): File = temp.newFile(name).apply { writeBytes(bytes) }

    private fun request(
        file: File,
        displayName: String = "Invoice.pdf",
        conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        subfolder: String? = null,
    ): UploadRequest = UploadRequest(
        file = file,
        displayName = displayName,
        mimeType = "application/pdf",
        contentHash = sha256Hex(file.readBytes()),
        resumeToken = null,
        subfolder = subfolder,
        conflict = conflict,
    )

    private fun document(title: String = "Invoice", text: String = "Total 12.00") = ObsidianDocument(
        id = "doc-42",
        title = title,
        createdAt = Instant.parse("2026-10-19T10:00:00Z"),
        docType = "receipt",
        pageCount = 2,
        tags = listOf("tax", "home office"),
        text = text,
    )

    private fun text(path: String): String = String(store.read(path)!!, Charsets.UTF_8)

    @Test
    fun aCopyLeftUnderTheTemporaryNameIsTakenOverOnRetry() {
        val bytes = ByteArray(300) { (it % 7).toByte() }
        val folder = store.folder(store.root, "OpenScanner")
        val attachments = store.folder(folder, "attachments")
        // A write killed after its copy was whole and checked, before the rename: the copy keeps the temporary name the writer gives it.
        store.create(attachments, ".Invoice.partial.pdf", "application/pdf") { it.write(bytes) }

        val result = ObsidianWriter.write(store, request(file("Invoice.pdf", bytes)), document())

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "OpenScanner/Invoice.md", remoteSize = 300L))
        assertThat(store.paths()).containsExactly("OpenScanner/Invoice.md", "OpenScanner/attachments/Invoice.pdf")
    }

    @Test
    fun writesTheFileAndTheNoteUnderOpenScanner() {
        val bytes = ByteArray(300) { (it % 13).toByte() }
        val result = ObsidianWriter.write(store, request(file("scan.pdf", bytes)), document(title = "Invoice: March"))

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "OpenScanner/Invoice- March.md", remoteSize = 300L))
        assertThat(store.paths()).containsExactly("OpenScanner/Invoice- March.md", "OpenScanner/attachments/Invoice.pdf").inOrder()
        assertThat(store.read("OpenScanner/attachments/Invoice.pdf")!!.contentEquals(bytes)).isTrue()
        val note = text("OpenScanner/Invoice- March.md")
        assertThat(note).contains("title: \"Invoice: March\"\n")
        assertThat(note).contains("created: 2026-10-19T10:00:00Z\n")
        assertThat(note).contains("type: \"receipt\"\npages: 2\ntags:\n  - \"tax\"\n  - \"home-office\"\n")
        assertThat(note).contains("source: OpenScanner\nid: \"doc-42\"\n")
        assertThat(note).contains("![[attachments/Invoice.pdf]]")
        assertThat(note).endsWith("Total 12.00\n")
    }

    @Test
    fun aRetryOfTheSameSendWritesNothingAgain() {
        val file = file("scan.pdf", ByteArray(50))

        val first = ObsidianWriter.write(store, request(file), document())
        val second = ObsidianWriter.write(store, request(file), document())

        assertThat(second).isEqualTo(first)
        assertThat(store.paths()).hasSize(2)
    }

    @Test
    fun keepBothWritesABesideAnotherVersionUnderAFreeName() {
        ObsidianWriter.write(store, request(file("a.pdf", byteArrayOf(1, 2, 3))), document())

        val result = ObsidianWriter.write(store, request(file("b.pdf", byteArrayOf(9, 9, 9, 9))), document())

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "OpenScanner/Invoice (2).md", remoteSize = 4L))
        assertThat(store.paths()).containsExactly(
            "OpenScanner/Invoice (2).md",
            "OpenScanner/Invoice.md",
            "OpenScanner/attachments/Invoice (2).pdf",
            "OpenScanner/attachments/Invoice.pdf",
        ).inOrder()
        assertThat(text("OpenScanner/Invoice (2).md")).contains("![[attachments/Invoice (2).pdf]]")
    }

    @Test
    fun replaceSwapsTheFileAndItsNote() {
        ObsidianWriter.write(store, request(file("a.pdf", byteArrayOf(1, 2, 3))), document())
        val newer = byteArrayOf(7, 7)

        val result = ObsidianWriter.write(store, request(file("b.pdf", newer), conflict = ConflictPolicy.REPLACE), document())

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "OpenScanner/Invoice.md", remoteSize = 2L))
        assertThat(store.paths()).containsExactly("OpenScanner/Invoice.md", "OpenScanner/attachments/Invoice.pdf").inOrder()
        assertThat(store.read("OpenScanner/attachments/Invoice.pdf")!!.contentEquals(newer)).isTrue()
    }

    @Test
    fun skipLeavesTheExistingFileAndReportsItDone() {
        ObsidianWriter.write(store, request(file("a.pdf", byteArrayOf(1, 2, 3))), document())

        val result = ObsidianWriter.write(
            store,
            request(file("b.pdf", byteArrayOf(5, 5)), conflict = ConflictPolicy.SKIP),
            document(),
        )

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "OpenScanner/Invoice.md", remoteSize = 3L))
        assertThat(store.read("OpenScanner/attachments/Invoice.pdf")!!.contentEquals(byteArrayOf(1, 2, 3))).isTrue()
        assertThat(store.paths()).hasSize(2)
    }

    @Test
    fun aVaultThatReportsNoSizeIsCheckedByTheBytesReadBackAndTheFileIsKept() {
        store.sizeUnknown = true

        val result = ObsidianWriter.write(store, request(file("scan.pdf", ByteArray(40))), document())

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(store.paths()).containsExactly("OpenScanner/Invoice.md", "OpenScanner/attachments/Invoice.pdf").inOrder()
    }

    @Test
    fun aReplaceThatCannotWriteTheNewFileLeavesTheExistingOneAndRetries() {
        val first = byteArrayOf(1, 2, 3)
        ObsidianWriter.write(store, request(file("a.pdf", first)), document())
        store.refuseCreate = true

        val result = ObsidianWriter.write(
            store,
            request(file("b.pdf", byteArrayOf(9, 9)), conflict = ConflictPolicy.REPLACE),
            document(),
        )

        assertThat(result).isEqualTo(UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED))
        assertThat(store.read("OpenScanner/attachments/Invoice.pdf")!!.contentEquals(first)).isTrue()
    }

    @Test
    fun aSizeTheProviderDoesNotReportBackRemovesTheFileAndRetries() {
        store.reportedSize = 1L

        val result = ObsidianWriter.write(store, request(file("scan.pdf", ByteArray(40))), document())

        assertThat(result).isEqualTo(UploadResult.Retry(ReasonKeys.FOLDER_VERIFY_FAILED))
        assertThat(store.paths()).isEmpty()
    }

    @Test
    fun aProviderThatWillNotCreateTheFileRetries() {
        store.refuseCreate = true

        val result = ObsidianWriter.write(store, request(file("scan.pdf", ByteArray(40))), document())

        assertThat(result).isEqualTo(UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED))
    }

    @Test
    fun aSubfolderIsNestedAndEachSegmentSanitised() {
        val result = ObsidianWriter.write(
            store,
            request(file("scan.pdf", ByteArray(8)), subfolder = "Receipts/2026: tax"),
            document(),
        )

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "Receipts/2026- tax/Invoice.md", remoteSize = 8L))
        assertThat(store.paths()).containsExactly(
            "Receipts/2026- tax/Invoice.md",
            "Receipts/2026- tax/attachments/Invoice.pdf",
        ).inOrder()
    }

    @Test
    fun aSendWithNoLibraryDocumentWritesTheFileAndItsName() {
        val result = ObsidianWriter.write(store, request(file("scan.pdf", ByteArray(8))), document = null)

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        val note = text("OpenScanner/Invoice.md")
        assertThat(note).contains("title: \"Invoice\"\n")
        assertThat(note).contains("type: \"unknown\"\n")
        assertThat(note).contains("source: OpenScanner\n")
        assertThat(note).contains("![[attachments/Invoice.pdf]]")
    }

    @Test
    fun aFullPhoneIsAFailureThePersonMustFixNotARetry() {
        store.failCreate = IOException("write failed: ENOSPC (No space left on device)")

        val result = ObsidianWriter.write(store, request(file("scan.pdf", ByteArray(40))), document())

        assertThat(result).isEqualTo(UploadResult.Failed(ReasonKeys.FOLDER_STORAGE_FULL))
        assertThat(store.paths()).isEmpty()
    }

    @Test
    fun anOtherIoErrorIsStillRetried() {
        store.failCreate = IOException("disk went away")

        val result = ObsidianWriter.write(store, request(file("scan.pdf", ByteArray(40))), document())

        assertThat(result).isEqualTo(UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED))
    }

    @Test
    fun aVaultThatIsGoneIsAFailureThePersonMustFixNotARetry() {
        store.vaultGone = true

        val result = ObsidianWriter.write(store, request(file("scan.pdf", ByteArray(40))), document())

        assertThat(result).isEqualTo(UploadResult.Failed(ReasonKeys.FOLDER_GONE))
    }
}
