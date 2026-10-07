// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The startup reconciliation's id query (M1 plan 1.1-15, ARD 7.5).
 *
 * This test exists because of a data-loss bug. `CapturePersistence.reconcileAtStartup` deletes any
 * document folder whose row it cannot find, and the query behind `allDocumentIds()` used to filter
 * `trashedAt IS NULL` — so a document that was merely in the trash looked identical to one that had been
 * deleted, and its files were removed while its row still pointed at them. A restore then produced a
 * document with no pages, and the trash's entire purpose is that deletion is reversible for its retention
 * window.
 *
 * **It runs on a device rather than on the host JVM, and that is forced rather than preferred.** The app
 * uses `BundledSQLiteDriver`, whose `sqlite-bundled` artifact ships only a Gradle module and a POM — no
 * jar and no native library — because it is built for Android ABIs. Under Robolectric it fails with
 * `UnsatisfiedLinkError: no sqliteJni in java.library.path`, and a JDBC-backed alternative would use a
 * different SQLite from the one the app ships, which is the one thing this test must be about.
 */
@RunWith(AndroidJUnit4::class)
class DocumentDaoTrashTest {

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
    fun aTrashedDocumentIsStillAKnownId() = runTest {
        val dao = database.documentDao()
        dao.upsert(liveDocument(id = "live"))
        dao.upsert(liveDocument(id = "trashed"))
        dao.setTrashed(id = "trashed", trashedAt = 1_000L, updatedAt = 1_000L)

        val known = dao.allIdsIncludingTrashed()

        // The bug: this list used to be `["live"]`, so the reconciler deleted "trashed"'s folder and every
        // page in that document was lost while its row still existed.
        assertEquals(
            setOf("live", "trashed"),
            known.toSet(),
            "A trashed document must still be a known id, or reconciliation deletes its files",
        )
    }

    @Test
    fun aDraftIsStillAKnownId() = runTest {
        // A draft is an in-progress capture, and a kill mid-scan leaves exactly this row. Dropping it from
        // the known set would delete the pages a user was part-way through scanning, which is the same bug
        // by a different route.
        val dao = database.documentDao()
        dao.upsert(liveDocument(id = "draft").copy(isDraft = true))

        assertTrue(
            "draft" in dao.allIdsIncludingTrashed(),
            "A draft must be a known id; a killed session's pages are not orphans",
        )
    }

    @Test
    fun theLibraryListStillExcludesTrashedDocuments() = runTest {
        // The fix must not widen the *library's* view. `allIdsIncludingTrashed` is for reconciliation;
        // `observeRecent` is what the library shows, and a trashed document does not belong in it.
        val dao = database.documentDao()
        dao.upsert(liveDocument(id = "live"))
        dao.upsert(liveDocument(id = "trashed"))
        dao.setTrashed(id = "trashed", trashedAt = 1_000L, updatedAt = 1_000L)

        val recent = dao.observeRecent(10).first()

        assertEquals(listOf("live"), recent.map { it.id })
    }

    /** A minimal document row; only the columns this test reasons about are set to anything meaningful. */
    private fun liveDocument(id: String) = DocumentEntity(
        id = id,
        kind = "SCAN",
        title = "Document $id",
        docType = "DOCUMENT",
        typeConfidence = null,
        pageCount = 0,
        sizeBytes = 0L,
        pinned = false,
        color = null,
        sourceMode = "DOCUMENT",
        processingState = "READY",
        createdAt = 0L,
        updatedAt = 0L,
        trashedAt = null,
        isDraft = false,
    )
}
