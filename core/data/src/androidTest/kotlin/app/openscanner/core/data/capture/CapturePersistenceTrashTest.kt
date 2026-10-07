// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.capture

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.database.DatabaseFactory
import app.openscanner.core.database.OpenScannerDatabase
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.DocumentType
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A trashed document survives the startup reconciliation (M1 plan 1.1-15, ARD 7.5).
 *
 * This is the end-to-end proof of the bug fixed in 1.1-15, and it needs a real database **and** real files
 * to be worth anything: the bug was that `reconcileAtStartup` compared the folders on disk against a list
 * of ids that *excluded trashed documents*, so it deleted a trashed document's pages while its row still
 * pointed at them. A test with a fake repository or a fake file store would have missed it entirely, because
 * the two halves were each behaving correctly — only their interaction was wrong.
 *
 * It runs on a device because the app's SQLite is `BundledSQLiteDriver`, whose artifact ships no host-JVM
 * native library. See `docs/database.md` section 4.
 *
 * Plain identifiers, not backticked names: D8 rejects the spaces Kotlin puts into the synthetic classes a
 * backticked test name produces.
 */
@RunWith(AndroidJUnit4::class)
class CapturePersistenceTrashTest {

    @get:Rule
    val temp = TemporaryFileStoreRule()

    private lateinit var database: OpenScannerDatabase
    private lateinit var repository: DocumentRepository

    private val dispatchers = TestDispatchers(eager = true)

    @Before
    fun openDatabase() {
        // Through DatabaseFactory, not a hand-built builder: the driver is an implementation
        // dependency of core:database, so a test in another module cannot name it — and it should not
        // want to, because the factory is what the app uses.
        database = DatabaseFactory.createInMemory(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
        )
        repository = DocumentRepository(
            documents = database.documentDao(),
            pages = database.pageDao(),
            versions = database.versionDao(),
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun aTrashedDocumentsPagesSurviveReconciliation() = runTest {
        val persistence = CapturePersistence(repository, temp.store, dispatchers)

        // A real draft with real pages on disk.
        val document = persistence.startSession(
            title = "Receipts",
            sourceMode = SourceMode.DOCUMENT,
            docType = DocumentType.RECEIPT,
        ).getOrThrow()
        val page = persistence.persistPage(
            documentId = document.id,
            openStream = { ByteArrayInputStream(JPEG_BYTES) },
            width = 4,
            height = 4,
        ).getOrThrow()

        val original = temp.store.originalFile(document.id, page.id)
        assertTrue(original.exists(), "the page's original was written")

        // Trash it. The row stays, its files stay, and the trash can restore it for its retention window.
        repository.trash(document.id).getOrThrow()

        // The next launch's reconciliation. Before the fix this deleted the document's folder, because
        // `allIds()` filtered `trashedAt IS NULL` and the folder then looked like an orphan.
        persistence.reconcileAtStartup().getOrThrow()

        assertTrue(
            original.exists(),
            "A trashed document's page file must survive reconciliation: the trash exists so that " +
                "deleting is reversible, and a file deleted here cannot be restored",
        )
        assertTrue(
            temp.store.documentDir(document.id).exists(),
            "the document's folder must survive",
        )

        // And the restore that the retention window promises must produce a document with its pages.
        repository.restore(document.id).getOrThrow()
        val pages = repository.pages(document.id)
        assertEquals(1, pages.size, "the restored document still has its page")
    }

    @Test
    fun anOrphanedFolderIsStillCleanedUp() = runTest {
        // The other side of the same rule: reconciliation must still remove a folder with no row at all,
        // or it does nothing. A fix that made it keep everything would pass the test above and be useless.
        val persistence = CapturePersistence(repository, temp.store, dispatchers)

        val orphan = temp.store.documentDir(app.openscanner.core.model.DocumentId("never-existed"))
        app.openscanner.core.model.PageId("p1")
        java.io.File(orphan, "pages/p1").mkdirs()
        assertTrue(orphan.exists(), "the orphan folder was created")

        val cleaned = persistence.reconcileAtStartup().getOrThrow()

        assertTrue(cleaned >= 1, "reconciliation reported the folder it removed")
        assertTrue(!orphan.exists(), "a folder with no row is an orphan and is removed")
    }

    @Test
    fun aTempFileLeftByAKillIsSwept() = runTest {
        val persistence = CapturePersistence(repository, temp.store, dispatchers)

        val document = persistence.startSession(
            title = "Draft",
            sourceMode = SourceMode.DOCUMENT,
            docType = DocumentType.DOCUMENT,
        ).getOrThrow()
        val stray = java.io.File(temp.store.documentDir(document.id), "half-written.jpg.tmp")
        stray.parentFile?.mkdirs()
        stray.writeBytes(JPEG_BYTES)
        assertTrue(stray.exists())

        persistence.reconcileAtStartup().getOrThrow()

        assertTrue(!stray.exists(), "a *.tmp from a killed process is swept, not treated as data")
    }

    private companion object {
        /** A few bytes standing in for a JPEG. Nothing here decodes it, so its content is irrelevant. */
        val JPEG_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte())
    }
}
