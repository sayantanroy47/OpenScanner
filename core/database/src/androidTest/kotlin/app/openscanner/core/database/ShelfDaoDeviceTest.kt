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
import kotlin.test.assertTrue

/**
 * The shelves' queries against the real SQLite the app ships (M2 6.6): which documents are cards, who holds what, what a kit has filled,
 * and that trashed documents count nowhere. Runs on a device, for the reason `DocumentDaoTrashTest` gives.
 */
@RunWith(AndroidJUnit4::class)
class ShelfDaoDeviceTest {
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

    private suspend fun insertDocument(
        id: String,
        title: String,
        sourceMode: String = "document",
        trashedAt: Long? = null,
        isDraft: Boolean = false,
    ) {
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
                sourceMode = sourceMode,
                processingState = "IDLE",
                createdAt = 1,
                updatedAt = 1,
                trashedAt = trashedAt,
                isDraft = isDraft,
            ),
        )
    }

    @Test
    fun theShelfHoldsLiveCardsOnlyAndSortsThemByName() = runTest {
        insertDocument("c2", "Business card", sourceMode = "businesscard")
        insertDocument("c1", "Alpha passport", sourceMode = "passport")
        insertDocument("r1", "A receipt", sourceMode = "receipt")
        insertDocument("t1", "Old ID", sourceMode = "idcard", trashedAt = 5)
        insertDocument("d1", "A draft card", sourceMode = "idcard", isDraft = true)

        val shelf = database.cardDao().observeShelf(listOf("idcard", "passport", "businesscard", "barcode")).first()

        assertEquals(listOf("c1", "c2"), shelf.map { it.id })
    }

    @Test
    fun setSensitiveTurnsTheFlagOnAndOff() = runTest {
        insertDocument("c1", "Card", sourceMode = "barcode")

        database.cardDao().setSensitive("c1", sensitive = true, updatedAt = 2)
        assertTrue(database.cardDao().observeShelf(listOf("barcode")).first().single().sensitive)

        database.cardDao().setSensitive("c1", sensitive = false, updatedAt = 3)
        assertEquals(false, database.cardDao().observeShelf(listOf("barcode")).first().single().sensitive)
    }

    @Test
    fun aPersonCountsOnlyLiveDocumentsAndListsTheSoonestExpiryFirst() = runTest {
        insertDocument("a", "Passport")
        insertDocument("b", "Licence")
        insertDocument("c", "Trashed", trashedAt = 9)
        database.personDao().insert(PersonEntity("p1", "person", "Ana", 1, 1))
        database.personDao().assign(
            listOf(
                DocumentPersonEntity("a", "p1", expiresAt = null, createdAt = 1),
                DocumentPersonEntity("b", "p1", expiresAt = 500, createdAt = 1),
                DocumentPersonEntity("c", "p1", expiresAt = 100, createdAt = 1),
            ),
        )

        val people = database.personDao().observeAll().first()
        assertEquals(2, people.single().documentCount)

        val documents = database.personDao().observeDocuments("p1").first()
        assertEquals(listOf("b", "a"), documents.map { it.document.id })
        assertEquals(500L, documents.first().expiresAt)
        assertNull(documents.last().expiresAt)
    }

    @Test
    fun aKitCountsItsFilledLinesWithLiveDocumentsOnly() = runTest {
        insertDocument("a", "Photo")
        insertDocument("b", "Trashed photo", trashedAt = 3)
        database.kitDao().insert(KitEntity("k1", "Visa", template = null, sizeCapBytes = null, createdAt = 1, updatedAt = 1))
        database.kitDao().insertItems(
            listOf(
                KitItemEntity("i1", "k1", "Photo", null, "a", 0, null),
                KitItemEntity("i2", "k1", "Form", null, "b", 1, null),
                KitItemEntity("i3", "k1", "Letter", null, null, 2, null),
            ),
        )

        val kit = database.kitDao().observeAll().first().single()

        assertEquals(3, kit.itemCount)
        assertEquals(1, kit.filledCount)
    }

    @Test
    fun aHomeTileIsFoundByKindAndTargetAndTheNextPositionFollowsTheLast() = runTest {
        assertEquals(-1, database.homeTileDao().maxPosition())
        database.homeTileDao().insert(HomeTileEntity("h1", "shelf", "cards", 0))
        database.homeTileDao().insert(HomeTileEntity("h2", "folder", "f1", 1))

        assertEquals("h2", database.homeTileDao().find("folder", "f1")?.id)
        assertEquals(1, database.homeTileDao().maxPosition())
    }

    @Test
    fun aLinkIsListedOnBothDocumentsOnceBothAreWritten() = runTest {
        insertDocument("a", "Contract")
        insertDocument("b", "Schedule")
        insertDocument("t", "Trashed schedule", trashedAt = 4)
        database.linkDao().link(
            listOf(
                LinkedDocumentEntity("a", "b", createdAt = 1),
                LinkedDocumentEntity("b", "a", createdAt = 1),
                LinkedDocumentEntity("a", "t", createdAt = 1),
            ),
        )

        val fromA = database.linkDao().observeLinked("a").first()

        assertEquals(listOf("b"), fromA.map { it.id })
    }
}
