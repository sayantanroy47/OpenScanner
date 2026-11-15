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
 * The proactive reads that depend on page order (M6 6.3). [ProactiveDao.pageTextOf] is documented as the text in page order, and
 * page ids are random, so the order has to come from the page index.
 *
 * Device lane, for the reason [DocumentFirstLineDaoTest] gives: the app's bundled SQLite is the one under test.
 */
@RunWith(AndroidJUnit4::class)
class ProactiveDaoDeviceTest {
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
    fun theSameIssuerIsFoundWhateverItsCaseAndAccents() = runTest {
        listOf("d1", "d2", "d3").forEach { database.documentDao().upsert(document(id = it)) }
        listOf("p1" to "d1", "p2" to "d2", "p3" to "d3").forEach { (pageId, documentId) ->
            database.pageDao().insert(page(pageId, documentId, index = 0))
        }
        fun issuer(documentId: String, pageId: String, value: String) = ExtractedFieldEntity(
            documentId = documentId,
            pageId = pageId,
            field = "ISSUER",
            value = value,
            literal = value,
            pageIndex = 0,
            boxLeft = 0f,
            boxTop = 0f,
            boxRight = 1f,
            boxBottom = 1f,
            confidence = 0.9f,
            extractedAt = 1L,
        )
        database.extractedFieldDao().insertAll(
            listOf(issuer("d1", "p1", "SOCIÉTÉ GÉNÉRALE"), issuer("d2", "p2", "Société Générale"), issuer("d3", "p3", "Other Bank")),
        )

        assertEquals(listOf("d2"), database.proactiveDao().documentsWithIssuer("société générale", excludeId = "d1"))
    }

    @Test
    fun pageTextOfComesBackInPageOrderNotInPageIdOrder() = runTest {
        database.documentDao().upsert(document(id = "d1"))
        // The ids sort the other way to the pages, so an order by id would come back reversed.
        listOf("c-page" to 0, "b-page" to 1, "a-page" to 2).forEach { (pageId, index) ->
            database.pageDao().insert(page(pageId, documentId = "d1", index = index))
            database.searchDao().addPage(
                pageId = pageId,
                documentId = "d1",
                text = "text of index $index",
                title = "Document d1",
                updatedAt = 1L,
            )
        }

        val texts = database.proactiveDao().pageTextOf("d1")

        assertEquals(listOf("text of index 0", "text of index 1", "text of index 2"), texts)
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

    private fun page(id: String, documentId: String, index: Int) = PageEntity(
        id = id,
        documentId = documentId,
        pageIndex = index,
        originalPath = "originals/$id.jpg",
        recipeJson = "{}",
        recipeVersion = 1,
        engineVersion = "test",
        renderPath = null,
        thumbPath = null,
        width = 10,
        height = 10,
        originalHash = "hash-$id",
    )
}
