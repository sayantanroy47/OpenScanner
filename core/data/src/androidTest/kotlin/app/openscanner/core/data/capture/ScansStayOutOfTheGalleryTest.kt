// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.capture

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.database.DatabaseFactory
import app.openscanner.core.database.OpenScannerDatabase
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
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
 * FR-SEC-009: **sensitive scans stay out of the gallery.**
 *
 * The requirement is that a photo-backup app cannot see a scan by default, and that exporting to the gallery
 * is opt-in. Neither half is a behaviour the app performs — it is a behaviour the app **never** performs —
 * so the test has to be written against the system's own record of what it can see, not against the app's
 * intent. That is what `MediaStore` is: the platform's index of everything a gallery app will offer to back
 * up.
 *
 * ## Why this runs on a device
 *
 * `MediaStore` is a content provider backed by a real database, and under Robolectric it is a shadow that
 * answers whatever the test asks it to. A test that queries a shadow proves the shadow works. The question
 * here is what the *platform* has indexed, which only a device can answer.
 *
 * ## What "no rows" would mean if the app were broken
 *
 * A vacuous pass is the obvious risk: if the query is wrong, it returns nothing and the test goes green. So
 * the assertions are two-sided — **the app's own rows must be absent, and the query itself must be capable
 * of finding rows.** The second is checked by inserting a row through `MediaStore` the way an exporter would
 * and confirming the query sees it. Without that half, this test would be indistinguishable from one that
 * asks the wrong question, which is exactly the failure mode that has already produced six green-but-dead
 * gates in this project.
 */
@RunWith(AndroidJUnit4::class)
class ScansStayOutOfTheGalleryTest {

    @get:Rule
    val temp = TemporaryFileStoreRule()

    private lateinit var database: OpenScannerDatabase
    private lateinit var repository: DocumentRepository
    private lateinit var resolver: ContentResolver
    private lateinit var context: Context

    private val dispatchers = TestDispatchers(eager = true)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resolver = context.contentResolver
        database = DatabaseFactory.createInMemory(context)
        repository = DocumentRepository(
            documents = database.documentDao(),
            pages = database.pageDao(),
            versions = database.versionDao(),
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun aCapturedScanIsNotIndexedByTheGallery() = runTest {
        val persistence = CapturePersistence(repository, temp.store, dispatchers)
        val document = persistence.startSession(
            title = "Bank statement",
            sourceMode = SourceMode.DOCUMENT,
            docType = DocumentType.DOCUMENT,
        ).getOrThrow()
        persistence.persistPage(
            documentId = document.id,
            openStream = { ByteArrayInputStream(JPEG_BYTES) },
            width = 4,
            height = 4,
        ).getOrThrow()
        repository.setDraft(document.id, false).getOrThrow()

        // The whole capture -> persist -> finish path has run. If any part of it wrote to the gallery, the
        // platform's index would have a row now.
        assertEquals(
            0,
            mediaStoreRowsForThisApp(),
            "A scan must not appear in MediaStore. The requirement is that photo-backup apps cannot see " +
                "one by default (FR-SEC-009), and MediaStore is the index they read. A row here means the " +
                "scan is in the gallery whatever the app believes.",
        )
    }

    @Test
    fun theQueryCanSeeRowsAtAll() = runTest {
        // The other half, and the reason this test is not vacuous. A query that is wrong — a bad URI, a
        // mis-named column, no permission — returns zero rows, which is exactly what a passing
        // "no scans in the gallery" looks like. So: write one row the way an exporter would, and require
        // the same query to find it.
        val uri = insertRowIntoMediaStore()
        try {
            assertTrue(
                mediaStoreRowsForThisApp() >= 1,
                "The MediaStore query found nothing even after a row was inserted, so the assertion in " +
                    "`aCapturedScanIsNotIndexedByTheGallery` proves nothing. Fix the query, not the app.",
            )
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    /**
     * How many image rows `MediaStore` holds for this app's own files.
     *
     * Scoped to the app's package where the column exists: on API 29+ `MediaStore` records an owner package,
     * and asking about every image on the device would make the test depend on what else is installed. On
     * older levels there is no such column, so the query falls back to counting all rows — which is stricter,
     * not weaker, and the emulator this runs on has no gallery content of its own.
     */
    private fun mediaStoreRowsForThisApp(): Int {
        val collection: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ?"
        } else {
            null
        }
        val args = if (selection == null) null else arrayOf(context.packageName)

        resolver.query(collection, projection, selection, args, null).use { cursor ->
            return cursor?.count ?: 0
        }
    }

    /** Inserts one image row, the way an exporter that *did* publish to the gallery would. */
    private fun insertRowIntoMediaStore(): Uri {
        val values = android.content.ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "acceptance-test-${System.nanoTime()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures")
            }
        }
        return resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error(
                "Could not insert into MediaStore, so this test cannot tell whether the app's own rows " +
                    "are absent. On a device without external storage the emulator needs a writable volume.",
            )
    }

    private companion object {
        /** A few bytes standing in for a JPEG; nothing here decodes it. */
        val JPEG_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte())
    }
}
