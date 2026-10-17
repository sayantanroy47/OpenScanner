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
 * The PDF document rows (M3 3.1): a PDF keeps its own count and cover, which a recount from pages must not wipe, and its view
 * mode row goes with it when it is deleted.
 *
 * Device lane, as with [DocumentDaoTrashTest]: the app's SQLite is the one under test. Not run in this phase's environment.
 */
@RunWith(AndroidJUnit4::class)
class PdfDocumentsDaoTest {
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

    private suspend fun insertDocument(id: String, kind: String) {
        database.documentDao().insert(
            DocumentEntity(
                id = id,
                kind = kind,
                title = "Doc $id",
                docType = "document",
                typeConfidence = null,
                pageCount = 0,
                sizeBytes = 0,
                pinned = false,
                color = null,
                sourceMode = "import",
                processingState = "IDLE",
                createdAt = 1,
                updatedAt = 1,
                trashedAt = null,
                isDraft = false,
            ),
        )
    }

    @Test
    fun a_recount_keeps_the_count_and_cover_of_a_pdf_document() = runTest {
        insertDocument("pdf", kind = "PDF")
        database.documentDao().setPdfDetails("pdf", pageCount = 12, sizeBytes = 900, coverThumb = "/c.jpg", updatedAt = 2)

        database.documentDao().refreshCounters("pdf", sizeBytes = 900, updatedAt = 3)

        val row = database.documentDao().byId("pdf")!!
        assertEquals(12, row.pageCount)
        assertEquals("/c.jpg", row.coverThumb)
    }

    @Test
    fun a_recount_still_counts_the_pages_of_a_scan() = runTest {
        insertDocument("scan", kind = "SCAN")
        database.documentDao().refreshCounters("scan", sizeBytes = 0, updatedAt = 3)

        assertEquals(0, database.documentDao().byId("scan")!!.pageCount)
    }

    @Test
    fun the_view_mode_is_remembered_and_goes_with_its_document() = runTest {
        insertDocument("pdf", kind = "PDF")
        val states = database.pdfViewStateDao()
        states.upsert(PdfViewStateEntity(documentId = "pdf", viewMode = "SPREAD", updatedAt = 1))
        assertEquals("SPREAD", states.get("pdf")!!.viewMode)
        assertEquals("SPREAD", states.observe("pdf").first()!!.viewMode)

        states.upsert(PdfViewStateEntity(documentId = "pdf", viewMode = "SINGLE_PAGE", updatedAt = 2))
        assertEquals("SINGLE_PAGE", states.get("pdf")!!.viewMode)

        database.documentDao().delete("pdf")
        assertNull(states.get("pdf"))
    }
}
