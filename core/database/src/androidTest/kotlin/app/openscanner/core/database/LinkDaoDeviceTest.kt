// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

/**
 * The link table against the real SQLite the app ships (FR-LIB-014). Runs on a device, for the reason `ShelfDaoDeviceTest` gives.
 */
@RunWith(AndroidJUnit4::class)
class LinkDaoDeviceTest {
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

    private suspend fun insertDocument(id: String, title: String) {
        database.documentDao().insert(
            DocumentEntity(
                id = id,
                kind = "SCAN",
                title = title,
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
            ),
        )
    }

    @Test
    fun unlinkBothRemovesTheLinkInBothDirectionsTogether() = runTest {
        insertDocument("a", "Contract")
        insertDocument("b", "Schedule")
        val links = database.linkDao()
        links.link(listOf(LinkedDocumentEntity("a", "b", 1), LinkedDocumentEntity("b", "a", 1)))

        links.unlinkBoth("a", "b")

        assertEquals(0, links.countOf("a", "b"))
        assertEquals(0, links.countOf("b", "a"))
    }
}
