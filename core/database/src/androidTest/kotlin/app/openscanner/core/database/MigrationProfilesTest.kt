// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Schema 24 to 25 (M7 phase 7.1): the destination profiles table arrives, and the documents already there come through untouched.
 * A profile's row holds no password: that is a vault secret, and the table has no column for it.
 *
 * Device lane, like [MigrationSignaturesTest]. Not run in the phase's environment (no emulator).
 */
class MigrationProfilesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath("migration-profiles-${System.nanoTime()}.db"),
        driver = BundledSQLiteDriver(),
        databaseClass = OpenScannerDatabase::class,
        autoMigrationSpecs = emptyList(),
    )

    @Test
    fun migrate24To25CreatesTheProfileTableAndKeepsEveryDocument() = runTest {
        val before = helper.createDatabase(24)
        before.execSQL(
            "INSERT INTO document (id, kind, title, docType, typeConfidence, pageCount, sizeBytes, pinned, color, " +
                "sourceMode, processingState, createdAt, updatedAt, trashedAt, isDraft) " +
                "VALUES ('d1', 'PDF', 'Lease', 'document', NULL, 2, 10, 0, NULL, 'import', 'IDLE', 1, 1, NULL, 0)",
        )
        before.close()

        val after = helper.runMigrationsAndValidate(25, listOf(MIGRATION_24_25))
        after.prepare("SELECT title, pageCount FROM document WHERE id = 'd1'").use { row ->
            assertTrue(row.step())
            assertEquals("Lease", row.getText(0))
            assertEquals(2L, row.getLong(1))
        }
        after.execSQL(
            "INSERT INTO destination_profile (name, destinationId, subfolder, format, namingTemplate, compressionPresetId, " +
                "hasPassword, conflict, position, createdAt) VALUES ('Accounts', 'folder', 'Invoices', 'pdf', NULL, NULL, 1, " +
                "'SKIP', 0, 5)",
        )
        after.prepare("SELECT hasPassword, conflict FROM destination_profile WHERE name = 'Accounts'").use { row ->
            assertTrue(row.step())
            assertEquals(1L, row.getLong(0))
            assertEquals("SKIP", row.getText(1))
        }
    }
}
