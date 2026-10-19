// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.folder

import app.openscanner.core.common.sha256Hex
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.OutputStream

class FolderUploaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val folder = "content://fake/tree/root"

    /** An in-memory folder: what a provider would hold, with the counts a test asserts on. */
    private class MemoryStore : FolderStore {
        val files = linkedMapOf<String, Pair<String, ByteArray>>() // id -> (name, bytes)
        val directories = linkedMapOf<String, MemoryStore>()
        var nextId = 1
        var createCalls = 0
        var deleteCalls = 0
        var overwriteCalls = 0
        var refuseCreate = false
        var refuseOverwrite = false
        var failWrite: Throwable? = null
        var reportedSizeOverride: Long? = null
        var throwOnList: Throwable? = null

        override fun childrenNamed(name: String): List<FolderChild> {
            throwOnList?.let { throw it }
            return files.filter { it.value.first == name }
                .map { FolderChild(it.key, it.value.first, it.value.second.size.toLong()) }
        }

        override fun create(name: String, mimeType: String, write: (OutputStream) -> Unit): FolderChild? {
            createCalls++
            if (refuseCreate) return null
            val buffer = java.io.ByteArrayOutputStream()
            failWrite?.let { throw it }
            write(buffer)
            val id = "doc-${nextId++}"
            files[id] = name to buffer.toByteArray()
            return FolderChild(id, name, buffer.size().toLong())
        }

        override fun overwrite(id: String, write: (OutputStream) -> Unit): Boolean {
            overwriteCalls++
            if (refuseOverwrite || !files.containsKey(id)) return false
            val buffer = java.io.ByteArrayOutputStream()
            write(buffer)
            files[id] = files.getValue(id).first to buffer.toByteArray()
            return true
        }

        override fun directory(name: String): FolderStore? = directories.getOrPut(name) { MemoryStore() }

        override fun sizeOf(id: String): Long? = reportedSizeOverride ?: files[id]?.second?.size?.toLong()

        override fun hashOf(id: String): String? = files[id]?.second?.inputStream()?.sha256Hex()

        override fun delete(id: String) {
            deleteCalls++
            files.remove(id)
        }
    }

    private fun request(
        content: ByteArray,
        name: String = "Invoice.pdf",
        conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        subfolder: String? = null,
    ): UploadRequest {
        val file = temp.newFile().apply { writeBytes(content) }
        return UploadRequest(
            file = file,
            displayName = name,
            mimeType = "application/pdf",
            contentHash = file.inputStream().sha256Hex(),
            resumeToken = null,
            subfolder = subfolder,
            conflict = conflict,
        )
    }

    private fun uploader(store: MemoryStore, chosen: String? = folder) = FolderUploader(
        folderUri = { chosen },
        storeFor = { store },
    )

    @Test
    fun `no folder chosen is a failure the person can act on`() = runTest {
        val store = MemoryStore()
        val result = uploader(store, chosen = null).upload(request("pdf".toByteArray()))
        assertEquals(UploadResult.Failed(FolderUploader.REASON_NO_FOLDER), result)
        assertEquals(0, store.createCalls)
    }

    @Test
    fun `a new file is written and reported as stored with its size`() = runTest {
        val store = MemoryStore()
        val result = uploader(store).upload(request("hello pdf".toByteArray()))
        assertTrue(result is UploadResult.Stored)
        result as UploadResult.Stored
        assertEquals(9L, result.remoteSize)
        assertEquals("hello pdf", String(store.files.getValue(result.remoteId).second))
        assertEquals(1, store.createCalls)
    }

    @Test
    fun `the same content already in the folder is not written again`() = runTest {
        val store = MemoryStore()
        val first = uploader(store).upload(request("same".toByteArray())) as UploadResult.Stored
        val second = uploader(store).upload(request("same".toByteArray())) as UploadResult.Stored
        assertEquals(first.remoteId, second.remoteId)
        assertEquals("a retry must not create a second file", 1, store.createCalls)
        assertEquals(1, store.files.size)
    }

    @Test
    fun `a file with the same name and size but other content is a new file`() = runTest {
        val store = MemoryStore()
        uploader(store).upload(request("aaaa".toByteArray()))
        val changed = uploader(store).upload(request("bbbb".toByteArray())) as UploadResult.Stored
        assertEquals(2, store.createCalls)
        assertEquals(2, store.files.size)
        assertEquals("bbbb", String(store.files.getValue(changed.remoteId).second))
    }

    @Test
    fun `a file with the same content under another name is written under the new name`() = runTest {
        val store = MemoryStore()
        uploader(store).upload(request("same".toByteArray(), name = "A.pdf"))
        uploader(store).upload(request("same".toByteArray(), name = "B.pdf"))
        assertEquals(2, store.createCalls)
        assertEquals(setOf("A.pdf", "B.pdf"), store.files.values.map { it.first }.toSet())
    }

    @Test
    fun `a refused create is retried, not failed`() = runTest {
        val store = MemoryStore().apply { refuseCreate = true }
        val result = uploader(store).upload(request("x".toByteArray()))
        assertEquals(UploadResult.Retry(FolderUploader.REASON_WRITE_FAILED), result)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `a write that fails with an IO error is retried`() = runTest {
        val store = MemoryStore().apply { failWrite = IOException("disk went away") }
        val result = uploader(store).upload(request("x".toByteArray()))
        assertEquals(UploadResult.Retry(FolderUploader.REASON_WRITE_FAILED), result)
    }

    @Test
    fun `a size the provider does not confirm removes the file and retries`() = runTest {
        val store = MemoryStore().apply { reportedSizeOverride = 3L }
        val result = uploader(store).upload(request("twelve bytes".toByteArray()))
        assertEquals(UploadResult.Retry(FolderUploader.REASON_VERIFY_FAILED), result)
        assertEquals("the unverified file must not be left in the folder", 1, store.deleteCalls)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `a revoked folder permission is a failure the person must fix`() = runTest {
        val store = MemoryStore().apply { throwOnList = SecurityException("permission revoked") }
        val result = uploader(store).upload(request("x".toByteArray()))
        assertEquals(UploadResult.Failed(FolderUploader.REASON_PERMISSION_LOST), result)
    }

    @Test
    fun `the folder is opened for the chosen tree only`() = runTest {
        val opened = mutableListOf<String>()
        val uploader = FolderUploader(
            folderUri = { "content://fake/tree/chosen" },
            storeFor = { uri -> opened += uri; MemoryStore() },
        )
        uploader.upload(request("x".toByteArray()))
        assertEquals(listOf("content://fake/tree/chosen"), opened)
    }

    @Test
    fun `a same-content retry after a lost record leaves exactly one file`() = runTest {
        // The worker died after the write but before the queue recorded the id: the next attempt must find the file, not add one.
        val store = MemoryStore()
        val request = request("lost".toByteArray())
        uploader(store).upload(request)
        val retry = uploader(store).upload(request)
        assertTrue(retry is UploadResult.Stored)
        assertFalse(store.files.isEmpty())
        assertEquals(1, store.files.size)
    }

    // --- conflict policy (FR-SND-008, D5) -------------------------------------------------------

    @Test
    fun `keep both writes beside a file of the same name and leaves that file alone`() = runTest {
        val store = MemoryStore()
        uploader(store).upload(request("first".toByteArray()))
        val second = uploader(store).upload(request("second!".toByteArray(), conflict = ConflictPolicy.KEEP_BOTH)) as UploadResult.Stored
        assertEquals(2, store.files.size)
        assertEquals("second!", String(store.files.getValue(second.remoteId).second))
        assertEquals(0, store.overwriteCalls)
    }

    @Test
    fun `replace overwrites the file of the same name and keeps no second copy`() = runTest {
        val store = MemoryStore()
        val first = uploader(store).upload(request("old contents".toByteArray())) as UploadResult.Stored
        val replaced = uploader(store).upload(
            request("new".toByteArray(), conflict = ConflictPolicy.REPLACE),
        ) as UploadResult.Stored

        assertEquals("the file keeps its id", first.remoteId, replaced.remoteId)
        assertEquals(3L, replaced.remoteSize)
        assertEquals("new", String(store.files.getValue(first.remoteId).second))
        assertEquals(1, store.files.size)
        assertEquals(1, store.overwriteCalls)
    }

    @Test
    fun `replace with no file of the name writes a new one`() = runTest {
        val store = MemoryStore()
        val result = uploader(store).upload(request("fresh".toByteArray(), conflict = ConflictPolicy.REPLACE))
        assertTrue(result is UploadResult.Stored)
        assertEquals(1, store.createCalls)
        assertEquals(0, store.overwriteCalls)
    }

    @Test
    fun `replace that the provider cannot open for writing is retried`() = runTest {
        val store = MemoryStore()
        uploader(store).upload(request("old".toByteArray()))
        store.refuseOverwrite = true
        val result = uploader(store).upload(request("new!".toByteArray(), conflict = ConflictPolicy.REPLACE))
        assertEquals(UploadResult.Retry(FolderUploader.REASON_WRITE_FAILED), result)
    }

    @Test
    fun `replace that the provider does not confirm is retried`() = runTest {
        val store = MemoryStore()
        uploader(store).upload(request("old".toByteArray()))
        store.reportedSizeOverride = 1L
        val result = uploader(store).upload(request("new!".toByteArray(), conflict = ConflictPolicy.REPLACE))
        assertEquals(UploadResult.Retry(FolderUploader.REASON_VERIFY_FAILED), result)
    }

    @Test
    fun `skip leaves the file of the name alone and reports the send as stored with its id`() = runTest {
        val store = MemoryStore()
        val first = uploader(store).upload(request("kept".toByteArray())) as UploadResult.Stored
        val skipped = uploader(store).upload(
            request("ignored bytes".toByteArray(), conflict = ConflictPolicy.SKIP),
        ) as UploadResult.Stored

        assertEquals(first.remoteId, skipped.remoteId)
        assertEquals(4L, skipped.remoteSize)
        assertEquals("kept", String(store.files.getValue(first.remoteId).second))
        assertEquals(1, store.files.size)
        assertEquals(0, store.overwriteCalls)
    }

    @Test
    fun `skip with no file of the name writes the file`() = runTest {
        val store = MemoryStore()
        val result = uploader(store).upload(request("new".toByteArray(), conflict = ConflictPolicy.SKIP))
        assertTrue(result is UploadResult.Stored)
        assertEquals(1, store.files.size)
    }

    @Test
    fun `a same-content retry is not a conflict under any policy`() = runTest {
        val store = MemoryStore()
        val first = uploader(store).upload(request("same".toByteArray())) as UploadResult.Stored
        listOf(ConflictPolicy.REPLACE, ConflictPolicy.SKIP, ConflictPolicy.KEEP_BOTH).forEach { policy ->
            val retry = uploader(store).upload(request("same".toByteArray(), conflict = policy)) as UploadResult.Stored
            assertEquals(first.remoteId, retry.remoteId)
        }
        assertEquals(1, store.files.size)
        assertEquals("a same-content retry must never overwrite", 0, store.overwriteCalls)
        assertEquals(1, store.createCalls)
    }

    // --- subfolders (FR-SND-008) ----------------------------------------------------------------

    @Test
    fun `a subfolder is created under the chosen folder and the file is written there`() = runTest {
        val store = MemoryStore()
        val result = uploader(store).upload(request("bill".toByteArray(), subfolder = "Invoices/2026"))
        assertTrue(result is UploadResult.Stored)
        assertTrue("nothing lands at the root", store.files.isEmpty())
        val inside = store.directories.getValue("Invoices").directories.getValue("2026")
        assertEquals(1, inside.files.size)
    }

    @Test
    fun `a subfolder that is already there is reused, and blank segments are ignored`() = runTest {
        val store = MemoryStore()
        uploader(store).upload(request("one".toByteArray(), name = "A.pdf", subfolder = " Invoices / "))
        uploader(store).upload(request("two!".toByteArray(), name = "B.pdf", subfolder = "Invoices"))
        assertEquals(setOf("Invoices"), store.directories.keys)
        assertEquals(2, store.directories.getValue("Invoices").files.size)
    }

    @Test
    fun `a folder the provider refuses to make is retried, not written at the root`() = runTest {
        val store = MemoryStore()
        val refusing = object : FolderStore by store {
            override fun directory(name: String): FolderStore? = null
        }
        val result = FolderUploader(folderUri = { folder }, storeFor = { refusing })
            .upload(request("x".toByteArray(), subfolder = "Nope"))
        assertEquals(UploadResult.Retry(FolderUploader.REASON_WRITE_FAILED), result)
        assertTrue(store.files.isEmpty())
    }
}
