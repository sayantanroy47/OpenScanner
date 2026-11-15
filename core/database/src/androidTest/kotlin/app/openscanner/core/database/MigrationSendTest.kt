// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

/**
 * Schema 11 to 12, the upload queue's table (phase 2.4, FR-SND-007, NFR-REL-003), on the device's SQLite as `MigrationTest` is.
 *
 * Not run in this environment. It needs `schemas/.../12.json`, which the first Gradle build writes.
 */
class MigrationSendTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("send-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = listOf(Migration6To7()),
    )

    private fun insert(database: androidx.sqlite.SQLiteConnection, documentId: String, destinationId: String) {
        database.execSQL(
            "INSERT INTO upload_job (documentId, destinationId, contentHash, displayName, state, inboxRemove, attempts, " +
                "bytesDone, bytesTotal, createdAt, updatedAt) " +
                "VALUES ('$documentId', '$destinationId', 'rev-1', 'Invoice.pdf', 'QUEUED', 0, 0, 0, 0, 1, 1)",
        )
    }

    @Test
    fun migrate11To12CreatesTheUploadJobTable() = runTest {
        helper.createDatabase(11).close()
        val after = helper.runMigrationsAndValidate(12, listOf(MIGRATION_11_12))
        after.prepare("SELECT COUNT(*) FROM upload_job").use { row ->
            row.step()
            assertEquals(0L, row.getLong(0))
        }
    }

    @Test
    fun migrate11To12RefusesASecondRowForTheSameDocumentAndDestination() = runTest {
        helper.createDatabase(11).close()
        val after = helper.runMigrationsAndValidate(12, listOf(MIGRATION_11_12))
        insert(after, documentId = "doc-1", destinationId = "folder")
        try {
            insert(after, documentId = "doc-1", destinationId = "folder")
            fail("the unique index must refuse a second row for one document and destination")
        } catch (expected: Exception) {
            // The unique rule at the storage layer: a duplicate upload is refused by the database itself.
        }
    }

    @Test
    fun migrate11To12AllowsOneDocumentToGoToSeveralDestinations() = runTest {
        helper.createDatabase(11).close()
        val after = helper.runMigrationsAndValidate(12, listOf(MIGRATION_11_12))
        insert(after, documentId = "doc-1", destinationId = "folder")
        insert(after, documentId = "doc-1", destinationId = "drive")
        after.prepare("SELECT COUNT(*) FROM upload_job").use { row ->
            row.step()
            assertEquals(2L, row.getLong(0))
        }
    }
}
