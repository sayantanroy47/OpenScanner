// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.folder

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.common.sha256Hex
import app.openscanner.feature.sendto.api.FolderUnavailableException
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ContentProviderController
import java.io.File
import java.io.IOException

/**
 * [SafFolderStore] against a document provider the test runs in-process (phase 2.4, FR-SND-003).
 *
 * The provider is a real [DocumentsProvider] over a temporary directory, registered with Robolectric under an authority, so
 * `DocumentsContract` and the resolver go through the same code path a folder in Syncthing or Nextcloud does. Only the storage
 * is fake: a file here is a file in the test's directory.
 */
@RunWith(RobolectricTestRunner::class)
class SafFolderStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var controller: ContentProviderController<FakeDocumentsProvider>
    private lateinit var context: Context
    private lateinit var store: SafFolderStore
    private lateinit var storage: File

    @Before
    fun setUp() {
        storage = temp.newFolder("folder")
        FakeDocumentsProvider.storage = storage
        FakeDocumentsProvider.folderGone = false
        context = ApplicationProvider.getApplicationContext()
        // DocumentsProvider.attachInfo refuses to attach unless the provider is exported, grants URI permissions and is
        // protected by MANAGE_DOCUMENTS. The system's own providers declare all three in their manifest, so the test
        // declares the same, and holds the permission the way the system does when it talks to a provider.
        shadowOf(context as Application).grantPermissions(MANAGE_DOCUMENTS)
        val providerInfo = ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = MANAGE_DOCUMENTS
            writePermission = MANAGE_DOCUMENTS
        }
        controller = Robolectric.buildContentProvider(FakeDocumentsProvider::class.java).create(providerInfo)
        val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID)
        store = SafFolderStore(context.contentResolver, tree)
    }

    @After
    fun tearDown() {
        // A setup that failed before the provider attached leaves the controller unset; there is nothing to shut down then.
        if (::controller.isInitialized) controller.get().shutdown()
    }

    @Test
    fun `a created file holds the written bytes and reports its size`() {
        val child = store.create("Invoice.pdf", "application/pdf") { it.write("0123456789".toByteArray()) }
        assertNotNull(child)
        child!!
        assertEquals("Invoice.pdf", child.name)
        assertEquals(10L, store.sizeOf(child.id))
        assertEquals(File(storage, "Invoice.pdf").readText(), "0123456789")
    }

    @Test
    fun `children are listed by name, and only the matching ones are returned`() {
        store.create("A.pdf", "application/pdf") { it.write(byteArrayOf(1)) }
        store.create("B.pdf", "application/pdf") { it.write(byteArrayOf(1, 2)) }
        val matches = store.childrenNamed("B.pdf")
        assertEquals(1, matches.size)
        assertEquals(2L, matches.single().size)
        assertTrue(store.childrenNamed("missing.pdf").isEmpty())
    }

    @Test
    fun `the hash is read back from the provider, not from what was written`() {
        val bytes = "content to hash".toByteArray()
        val child = store.create("H.pdf", "application/pdf") { it.write(bytes) }!!
        assertEquals(bytes.inputStream().sha256Hex(), store.hashOf(child.id))
    }

    @Test
    fun `a name the provider already holds is renamed by the provider, and the new name is reported`() {
        store.create("Same.pdf", "application/pdf") { it.write(byteArrayOf(1)) }
        val second = store.create("Same.pdf", "application/pdf") { it.write(byteArrayOf(2, 2)) }!!
        assertEquals("Same (1).pdf", second.name)
        assertEquals(2, storage.listFiles()!!.size)
    }

    @Test
    fun `delete removes the file from the folder`() {
        val child = store.create("Gone.pdf", "application/pdf") { it.write(byteArrayOf(9)) }!!
        store.delete(child.id)
        assertTrue(store.childrenNamed("Gone.pdf").isEmpty())
        assertNull(store.sizeOf(child.id))
    }

    @Test
    fun `rename gives the file its new name and keeps its bytes`() {
        val child = store.create("Temporary.pdf", "application/pdf") { it.write("kept bytes".toByteArray()) }!!
        assertTrue(store.rename(child.id, "Final.pdf"))
        assertEquals("kept bytes", File(storage, "Final.pdf").readText())
        assertTrue(store.childrenNamed("Temporary.pdf").isEmpty())
    }

    @Test
    fun `children lists every file in the folder, whatever its name`() {
        store.create("One.pdf", "application/pdf") { it.write(byteArrayOf(1)) }
        store.create("Two.pdf", "application/pdf") { it.write(byteArrayOf(2)) }
        assertEquals(setOf("One.pdf", "Two.pdf"), store.children().map { it.name }.toSet())
    }

    @Test
    fun `a folder the provider no longer answers for is reported as gone, not taken for an empty folder`() {
        FakeDocumentsProvider.folderGone = true
        val failure = runCatching { store.children() }.exceptionOrNull()
        assertTrue("expected FolderUnavailableException, got $failure", failure is FolderUnavailableException)
    }

    @Test
    fun `a write that fails leaves no partial file behind`() {
        var failed = false
        try {
            store.create("Partial.pdf", "application/pdf") { output ->
                output.write(byteArrayOf(1, 2, 3))
                throw IOException("the disk filled")
            }
        } catch (expected: IOException) {
            failed = true
        }
        assertTrue(failed)
        assertTrue("a partial file must not stay in the folder", storage.listFiles()!!.isEmpty())
    }

    @Test
    fun `the uploader stores a document in the folder and a repeat finds it rather than writing it again`() = runTest {
        val source = temp.newFile("source.pdf").apply { writeBytes("the same document".toByteArray()) }
        val request = UploadRequest(
            file = source,
            displayName = "Receipt.pdf",
            mimeType = "application/pdf",
            contentHash = source.inputStream().sha256Hex(),
            resumeToken = null,
            subfolder = null,
        )
        val uploader =
            FolderUploader(folderUri = { DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID).toString() }, storeFor = { store })

        val first = uploader.upload(request)
        val second = uploader.upload(request)

        assertTrue(first is UploadResult.Stored)
        assertEquals((first as UploadResult.Stored).remoteId, (second as UploadResult.Stored).remoteId)
        assertEquals(1, storage.listFiles()!!.size)
        assertEquals("the same document", File(storage, "Receipt.pdf").readText())
    }

    /** A document provider over [storage]: enough of the contract for the folder operations this app makes. */
    class FakeDocumentsProvider : DocumentsProvider() {
        override fun onCreate(): Boolean = true

        override fun queryRoots(projection: Array<out String>?): Cursor {
            val cursor = MatrixCursor(projection ?: ROOT_COLUMNS)
            cursor.newRow()
                .add(Root.COLUMN_ROOT_ID, ROOT_ID)
                .add(Root.COLUMN_DOCUMENT_ID, ROOT_ID)
                .add(Root.COLUMN_TITLE, "Test folder")
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE)
            return cursor
        }

        // The store queries in the O form (a Bundle of arguments). DocumentsProvider answers that form by calling these two methods
        // itself, and refuses the older five-argument query, so the fake implements these and not that one.
        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
            val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
            addRow(cursor, documentId)
            return cursor
        }

        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor? {
            if (folderGone) return null
            val cursor = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
            storage.listFiles()?.sortedBy { it.name }?.forEach { addRow(cursor, it.name) }
            return cursor
        }

        override fun openDocument(
            documentId: String,
            mode: String,
            signal: CancellationSignal?,
        ): ParcelFileDescriptor =
            ParcelFileDescriptor.open(File(storage, documentId), ParcelFileDescriptor.parseMode(mode))

        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            var name = displayName
            var index = 1
            val stem = displayName.substringBeforeLast('.')
            val extension = displayName.substringAfterLast('.', "")
            while (File(storage, name).exists()) {
                name = if (extension.isEmpty()) "$stem ($index)" else "$stem ($index).$extension"
                index++
            }
            File(storage, name).createNewFile()
            return name
        }

        override fun deleteDocument(documentId: String) {
            File(storage, documentId).delete()
        }

        // A document's id is its name here, so a rename gives it a new id, which the contract returns.
        override fun renameDocument(documentId: String, displayName: String): String? =
            if (File(storage, documentId).renameTo(File(storage, displayName))) displayName else null

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = true

        private fun addRow(cursor: MatrixCursor, documentId: String) {
            val file = if (documentId == ROOT_ID) storage else File(storage, documentId)
            if (documentId != ROOT_ID && !file.exists()) return
            cursor.newRow()
                .add(Document.COLUMN_DOCUMENT_ID, documentId)
                .add(Document.COLUMN_DISPLAY_NAME, if (documentId == ROOT_ID) "Test folder" else documentId)
                .add(Document.COLUMN_MIME_TYPE, if (documentId == ROOT_ID) Document.MIME_TYPE_DIR else "application/pdf")
                .add(Document.COLUMN_SIZE, if (documentId == ROOT_ID) null else file.length())
                .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME)
        }

        companion object {
            /** The directory the provider serves. Set by the test before the provider is created. */
            lateinit var storage: File

            /** When set, the provider answers no cursor for the folder, as one whose storage has been removed does. */
            var folderGone = false
        }
    }

    private companion object {
        const val AUTHORITY = "app.openscanner.test.saf"
        const val MANAGE_DOCUMENTS = "android.permission.MANAGE_DOCUMENTS"
        const val ROOT_ID = "root"
        val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS)
        val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS,
        )
    }
}
