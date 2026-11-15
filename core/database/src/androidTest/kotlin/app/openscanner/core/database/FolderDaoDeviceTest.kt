// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.model.NameSortKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The folder removals against the real SQLite the app ships (A14b-011). Runs on a device, for the reason `ShelfDaoDeviceTest` gives.
 */
@RunWith(AndroidJUnit4::class)
class FolderDaoDeviceTest {
    private lateinit var database: OpenScannerDatabase

    @Before
    fun openDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder<OpenScannerDatabase>(context)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    private suspend fun insertFolder(id: String, parentId: String?) {
        database.folderDao().insert(
            FolderEntity(id = id, parentId = parentId, name = id, color = null, createdAt = 1, updatedAt = 1),
        )
    }

    private suspend fun insertDocument(id: String, folderId: String?) {
        database.documentDao().insert(
            DocumentEntity(
                id = id,
                kind = "SCAN",
                title = "Document $id",
                docType = "document",
                typeConfidence = null,
                pageCount = 1,
                sizeBytes = 10,
                pinned = false,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = 1,
                updatedAt = 1,
                trashedAt = null,
                isDraft = false,
                folderId = folderId,
            ),
        )
    }

    @Test
    fun renamingAndColouringAFolderKeepTheParentItWasMovedTo() = runTest {
        insertFolder("top", null)
        insertFolder("f", null)
        database.folderDao().setParent("f", "top")

        assertEquals(1, database.folderDao().rename("f", "Renamed", NameSortKey.of("Renamed"), now = 5))
        assertEquals(1, database.folderDao().setColor("f", "SAGE", now = 6))

        val folder = database.folderDao().byId("f")
        assertEquals("Renamed", folder?.name)
        assertEquals("top", folder?.parentId)
        assertEquals("SAGE", folder?.color)
    }

    @Test
    fun keepingAFolderMovesItsDocumentsAndSubfoldersUpAndRemovesItInOneTransaction() = runTest {
        insertFolder("top", null)
        insertFolder("mid", "top")
        insertFolder("kid", "mid")
        insertDocument("d1", "mid")
        val folders = database.folderDao()

        folders.removeKeeping("mid", "top", listOf("kid")) {
            database.documentDao().setFolder(listOf("d1"), "top")
        }

        assertNull(folders.byId("mid"))
        assertEquals("top", folders.byId("kid")?.parentId)
        assertEquals("top", database.documentDao().byId("d1")?.folderId)
    }

    @Test
    fun trashingAFolderTakesItsDocumentsOutOfItAndTrashesTheLiveOnesInOneTransaction() = runTest {
        insertFolder("f", null)
        insertFolder("sub", "f")
        insertDocument("d1", "f")
        insertDocument("d2", "sub")
        val folders = database.folderDao()

        // Leaves first, as the repository passes them.
        folders.removeTrashing(listOf("sub", "f")) {
            database.documentDao().setTrashed("d1", 5L, 5L)
            database.documentDao().setTrashed("d2", 5L, 5L)
            database.documentDao().setFolder(listOf("d1", "d2"), null)
        }

        assertNull(folders.byId("f"))
        assertNull(folders.byId("sub"))
        assertEquals(5L, database.documentDao().byId("d1")?.trashedAt)
        assertNull(database.documentDao().byId("d1")?.folderId)
        assertNull(database.documentDao().byId("d2")?.folderId)
    }
}
