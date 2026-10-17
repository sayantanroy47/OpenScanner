// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.barcode

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.database.BarcodeScanEntity
import app.openscanner.core.database.OpenScannerDatabase
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.testSealedText
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The barcode history's text is not readable in the database file (FR-SEC-005). **Device lane: written in this phase, not run
 * here.** The host lane has no Room driver (`docs/database.md` section 4), so this reads the real SQLite file on a device.
 *
 * It records a Wi-Fi code through [BarcodeHistory] and a second one as a row written before sealing, runs the one-time pass, closes
 * the database, and searches the database file and its write-ahead files for the passwords. A control string in the schema proves
 * the search reads the right file.
 *
 * Plain identifiers, not backticked names, as the other device tests in this module do.
 */
@RunWith(AndroidJUnit4::class)
class BarcodeTextOnDiskDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun deleteDatabase() {
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun wifiPasswordsAreNotReadableInTheDatabaseFile() = runTest {
        val database = OpenScannerDatabase.create(context, DATABASE)
        val history = BarcodeHistory(database.barcodeScanDao(), TestDispatchers(eager = true), testSealedText(), now = { 1_000L })
        history.record("WIFI:S:Cafe;T:WPA;P:hunter2-on-disk;;", "QR_CODE")
        // A row from before sealing existed, which the one-time pass must seal.
        database.barcodeScanDao().upsert(BarcodeScanEntity("b_legacy", "WIFI:S:Old;P:plain-on-disk;;", "QR_CODE", 500L))
        assertTrue(history.sealPlainRows() >= 1)
        database.close()

        val onDisk = databaseFiles().joinToString("") { String(it.readBytes(), Charsets.ISO_8859_1) }
        assertTrue("the search must read the database itself", onDisk.contains("barcode_scan"))
        assertFalse("a Wi-Fi password is readable in the database", onDisk.contains("hunter2-on-disk"))
        assertFalse("a Wi-Fi password written before sealing is readable in the database", onDisk.contains("plain-on-disk"))
    }

    /** The database file and the write-ahead files SQLite keeps beside it, when they exist. */
    private fun databaseFiles(): List<File> {
        val main = context.getDatabasePath(DATABASE)
        return listOf(main, File(main.path + "-wal"), File(main.path + "-shm")).filter { it.isFile }
    }

    private companion object {
        const val DATABASE = "barcode-on-disk-test.db"
    }
}
