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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deleting a custom field takes its values with it, in one transaction (R14c-012). Runs on a device, for the reason ShelfDaoDeviceTest gives.
 */
@RunWith(AndroidJUnit4::class)
class SuggestDaosDeviceTest {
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

    private suspend fun insertDocument(id: String) {
        database.documentDao().insert(
            DocumentEntity(
                id = id,
                kind = "SCAN",
                title = "Document $id",
                docType = "receipt",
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
    fun deletingAFieldRemovesItsValuesOnEveryDocumentAndNoOthers() = runTest {
        insertDocument("d1")
        insertDocument("d2")
        val dao = database.customFieldDao()
        dao.insertDef(CustomFieldDefEntity(id = "f1", docType = "receipt", name = "Warranty", kind = "TEXT", createdAt = 1))
        dao.insertDef(CustomFieldDefEntity(id = "f2", docType = "receipt", name = "Model", kind = "TEXT", createdAt = 1))
        dao.upsertValue(CustomFieldValueEntity(documentId = "d1", fieldId = "f1", value = "2 years", source = "PERSON", updatedAt = 1))
        dao.upsertValue(CustomFieldValueEntity(documentId = "d2", fieldId = "f1", value = "1 year", source = "AUTO", updatedAt = 1))
        dao.upsertValue(CustomFieldValueEntity(documentId = "d1", fieldId = "f2", value = "X1", source = "PERSON", updatedAt = 1))

        dao.deleteDef("f1")

        assertNull(dao.defById("f1"))
        assertTrue(dao.values("d2").isEmpty())
        assertEquals(listOf("f2"), dao.values("d1").map { it.fieldId })
    }
}
