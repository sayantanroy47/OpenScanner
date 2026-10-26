// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The desk's document columns (Milestone R, R.5): `first_line` and `source_app` round-trip through the entity, the first line is
 * written by its own query and does not move the document's change date, and the type counts count live documents only.
 *
 * Device lane, for the reason [DocumentDaoTrashTest] gives: the app's bundled SQLite is the one under test.
 */
@RunWith(AndroidJUnit4::class)
class DocumentFirstLineDaoTest {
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

    @Test
    fun theSourceAppAndFirstLineAreReadBackOnTheDocument() = runTest {
        val dao = database.documentDao()
        dao.upsert(document(id = "shared").copy(sourceApp = "Genius Scan", firstLine = "Lidl, Oranienstraße 12"))

        val row = dao.byId("shared")
        assertEquals("Genius Scan", row?.sourceApp)
        assertEquals("Lidl, Oranienstraße 12", row?.firstLine)
    }

    @Test
    fun setFirstLineWritesTheLineAndLeavesTheChangeDateAlone() = runTest {
        val dao = database.documentDao()
        dao.upsert(document(id = "d1").copy(updatedAt = 500L))

        dao.setFirstLine(id = "d1", firstLine = "Tenancy letter")

        val row = dao.byId("d1")
        assertEquals("Tenancy letter", row?.firstLine)
        assertEquals(500L, row?.updatedAt)
    }

    @Test
    fun anEmptyFirstLineIsStoredAndAnUnreadOneIsNull() = runTest {
        val dao = database.documentDao()
        dao.upsert(document(id = "blank"))
        assertNull(dao.byId("blank")?.firstLine)

        dao.setFirstLine(id = "blank", firstLine = "")
        assertEquals("", dao.byId("blank")?.firstLine)
    }

    @Test
    fun theTypeCountsCountLiveDocumentsOnly() = runTest {
        val dao = database.documentDao()
        dao.upsert(document(id = "r1").copy(docType = "receipt"))
        dao.upsert(document(id = "r2").copy(docType = "receipt"))
        dao.upsert(document(id = "i1").copy(docType = "id_card"))
        dao.upsert(document(id = "gone").copy(docType = "receipt"))
        dao.setTrashed(id = "gone", trashedAt = 1_000L, updatedAt = 1_000L)

        val counts = dao.observeTypeCounts().first().associate { it.docType to it.count }

        assertEquals(mapOf("receipt" to 2, "id_card" to 1), counts)
    }

    private fun document(id: String) = DocumentEntity(
        id = id,
        kind = "SCAN",
        title = "Document $id",
        docType = "document",
        typeConfidence = null,
        pageCount = 0,
        sizeBytes = 0L,
        pinned = false,
        color = null,
        sourceMode = "document",
        processingState = "DONE",
        createdAt = 0L,
        updatedAt = 0L,
        trashedAt = null,
        isDraft = false,
    )
}
