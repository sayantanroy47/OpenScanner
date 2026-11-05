// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.system.measureNanoTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The organised library's SQL, run against the SQLite the app ships (M2 phase 2.1, FR-LIB-002, 003, 007).
 *
 * Device lane only: `sqlite-bundled` has no host-JVM build, so the host tests read a fake that applies the same rules in memory
 * (`LibraryQueryTest`). This file is what checks the statements themselves, and it carries the performance budget on a
 * 1,000-document library, which the host run cannot measure.
 */
@RunWith(AndroidJUnit4::class)
class DocumentDaoDeviceTest {
    private lateinit var db: OpenScannerDatabase

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = DatabaseFactory.createInMemory(context)
    }

    @After
    fun close() {
        db.close()
    }

    private fun document(
        id: String,
        title: String = id,
        folder: String? = null,
        pinned: Boolean = false,
        color: String? = null,
        updatedAt: Long = 1L,
        sizeBytes: Long = 0L,
        docType: String = "document",
        trashedAt: Long? = null,
        isDraft: Boolean = false,
    ) = DocumentEntity(
        id = id,
        kind = "SCAN",
        title = title,
        docType = docType,
        typeConfidence = null,
        pageCount = 1,
        sizeBytes = sizeBytes,
        pinned = pinned,
        color = color,
        sourceMode = "document",
        processingState = "IDLE",
        createdAt = 1L,
        updatedAt = updatedAt,
        trashedAt = trashedAt,
        isDraft = isDraft,
        folderId = folder,
    )

    private fun folder(id: String, parent: String? = null, name: String = id) =
        FolderEntity(id = id, parentId = parent, name = name, color = null, createdAt = 1L, updatedAt = 1L)

    @Test
    fun the_grid_window_sorts_by_the_key_then_pages_by_offset_and_limit() = runBlocking {
        listOf(document("a", "beta"), document("b", "Alpha"), document("c", "gamma")).forEach { db.documentDao().upsert(it) }

        val asc = db.documentDao().observeLibraryWindow(false, null, null, null, null, null, "NAME", false, 2, 0).first()
        val page = db.documentDao().observeLibraryWindow(false, null, null, null, null, null, "NAME", false, 2, 2).first()

        assertEquals(listOf("Alpha", "beta"), asc.map { it.title })
        assertEquals(listOf("gamma"), page.map { it.title })
    }

    @Test
    fun a_folder_view_lists_its_own_documents_and_a_tag_filter_reaches_every_folder() = runBlocking {
        db.folderDao().insert(folder("f"))
        db.tagDao().insert(TagEntity(id = "t", name = "Tax", createdAt = 1L))
        db.documentDao().upsert(document("a", folder = "f"))
        db.documentDao().upsert(document("b"))
        db.tagDao().link(listOf(DocumentTagEntity("b", "t")))

        val inFolder = db.documentDao().observeLibraryWindow(false, "f", null, null, null, null, "NAME", false, 10, 0).first()
        val tagged = db.documentDao().observeLibraryWindow(true, "f", "t", null, null, null, "NAME", false, 10, 0).first()

        assertEquals(listOf("a"), inFolder.map { it.id })
        assertEquals(listOf("b"), tagged.map { it.id })
    }

    @Test
    fun pinned_documents_leave_the_grid_and_are_counted_apart() = runBlocking {
        db.documentDao().upsert(document("a", pinned = true))
        db.documentDao().upsert(document("b"))

        val grid = db.documentDao().observeLibraryWindow(false, null, null, null, null, null, "NAME", false, 10, 0).first()
        val pinned = db.documentDao().observeLibraryPinned(false, null, null, null, null, null, "NAME", false).first()
        val count = db.documentDao().observeLibraryCount(false, null, null, null, null, null).first()

        assertEquals(listOf("b"), grid.map { it.id })
        assertEquals(listOf("a"), pinned.map { it.id })
        assertEquals(1, count)
    }

    @Test
    fun trashed_documents_and_drafts_are_not_listed_and_colour_and_type_narrow_together() = runBlocking {
        db.documentDao().upsert(document("live", color = "SAGE", docType = "receipt"))
        db.documentDao().upsert(document("trashed", color = "SAGE", docType = "receipt", trashedAt = 5L))
        db.documentDao().upsert(document("draft", color = "SAGE", docType = "receipt", isDraft = true))
        db.documentDao().upsert(document("other", color = "SAGE", docType = "document"))

        val narrowed = db.documentDao().observeLibraryWindow(false, null, null, "SAGE", "receipt", null, "NAME", false, 10, 0).first()

        assertEquals(listOf("live"), narrowed.map { it.id })
    }

    @Test
    fun the_newest_change_breaks_ties_and_the_size_key_sorts_both_ways() = runBlocking {
        db.documentDao().upsert(document("a", sizeBytes = 30L, updatedAt = 1L))
        db.documentDao().upsert(document("b", sizeBytes = 10L, updatedAt = 2L))
        db.documentDao().upsert(document("c", sizeBytes = 20L, updatedAt = 3L))

        val bySizeDesc = db.documentDao().observeLibraryWindow(false, null, null, null, null, null, "SIZE", true, 10, 0).first()
        val byDefault = db.documentDao().observeLibraryWindow(false, null, null, null, null, null, "MODIFIED", true, 10, 0).first()

        assertEquals(listOf("a", "c", "b"), bySizeDesc.map { it.id })
        assertEquals(listOf("c", "b", "a"), byDefault.map { it.id })
    }

    @Test
    fun removing_a_folder_row_removes_its_subfolders_by_cascade() = runBlocking {
        db.folderDao().insert(folder("top"))
        db.folderDao().insert(folder("kid", parent = "top"))

        db.folderDao().delete("top")

        assertEquals(0, db.folderDao().count())
    }

    @Test
    fun deleting_a_document_takes_its_tag_links_with_it() = runBlocking {
        db.tagDao().insert(TagEntity(id = "t", name = "Tax", createdAt = 1L))
        db.documentDao().upsert(document("a"))
        db.tagDao().link(listOf(DocumentTagEntity("a", "t")))

        db.documentDao().delete("a")

        assertEquals(0, db.tagDao().linksOfTag("t").size)
    }

    @Test
    fun a_tag_name_is_unique_whatever_its_case() = runBlocking {
        db.tagDao().insert(TagEntity(id = "t1", name = "Tax", createdAt = 1L))

        // Written with its sort key (schema 29), so a lookup by the key of "tax" finds it.
        assertEquals("t1", db.tagDao().withSortKey(app.openscanner.core.model.NameSortKey.of("tax")).singleOrNull()?.id)
        val clash = runCatching { db.tagDao().insert(TagEntity(id = "t2", name = "Tax", createdAt = 1L)) }
        assertTrue(clash.isFailure, "the unique name index must refuse a second Tax")
    }

    @Test
    fun the_folder_tile_counts_live_documents_directly_in_it() = runBlocking {
        db.folderDao().insert(folder("f"))
        db.documentDao().upsert(document("a", folder = "f"))
        db.documentDao().upsert(document("b", folder = "f", trashedAt = 2L))

        val tile = db.folderDao().observeChildren(null).first().single()

        assertEquals(1, tile.documentCount)
    }

    @Test
    fun the_ocr_filter_reads_the_page_records_and_the_pipeline_state_in_sql() = runBlocking {
        val dao = db.documentDao()
        dao.upsert(document("read"))
        dao.upsert(document("half").copy(pageCount = 2, processingState = "PROCESSING"))
        dao.upsert(document("queued").copy(processingState = "QUEUED"))
        dao.upsert(document("failed").copy(processingState = "FAILED"))
        dao.upsert(document("unreadable").copy(processingState = "DONE"))
        // (page id, document, index, read): a page is read when it has an OCR record.
        listOf(
            Triple("read-p0", "read", 0),
            Triple("half-p0", "half", 0),
            Triple("half-p1", "half", 1),
            Triple("queued-p0", "queued", 0),
            Triple("failed-p0", "failed", 0),
            Triple("unreadable-p0", "unreadable", 0),
        ).forEach { (id, documentId, index) ->
            db.pageDao().upsert(
                PageEntity(
                    id = id, documentId = documentId, pageIndex = index, originalPath = "/o", recipeJson = "{}",
                    recipeVersion = 1, engineVersion = "t", renderPath = null, thumbPath = null, width = 1, height = 1,
                    originalHash = "h",
                ),
            )
        }
        listOf("read-p0", "half-p0").forEach { id ->
            db.ocrResultDao().upsert(OcrResultEntity(id, "e", "1", "en", "/ocr/$id.json", 0.9f, false, 1L))
        }

        suspend fun ids(status: String?) =
            dao.observeLibraryWindow(false, null, null, null, null, status, "NAME", false, 10, 0).first().map { it.id }

        assertEquals(listOf("read"), ids("DONE"))
        assertEquals(listOf("half", "queued"), ids("PENDING"))
        assertEquals(listOf("failed", "unreadable"), ids("NONE"))
        assertEquals(listOf("failed", "half", "queued", "read", "unreadable"), ids(null))
    }

    @Test
    fun library_queries_fit_the_budget_on_a_thousand_documents() = runBlocking {
        db.folderDao().insert(folder("f"))
        for (i in 0 until 1_000) {
            db.documentDao().upsert(
                document(
                    id = "d$i",
                    title = "Document ${(i * 37) % 1_000}",
                    folder = if (i % 2 == 0) "f" else null,
                    pinned = i % 97 == 0,
                    color = if (i % 5 == 0) "SAGE" else null,
                    updatedAt = (i * 7919 % 1_000).toLong(),
                    sizeBytes = (i * 31 % 5_000).toLong(),
                    docType = if (i % 4 == 0) "receipt" else "document",
                ),
            )
        }
        db.tagDao().insert(TagEntity(id = "t", name = "Tax", createdAt = 1L))
        db.tagDao().link((0 until 1_000 step 3).map { DocumentTagEntity("d$it", "t") })

        val nanos = measureNanoTime {
            repeat(10) {
                db.documentDao().observeLibraryWindow(false, null, null, null, null, null, "NAME", false, 120, 0).first()
                db.documentDao().observeLibraryWindow(true, null, "t", null, null, null, "MODIFIED", true, 120, 0).first()
                db.documentDao().observeLibraryWindow(false, "f", null, null, null, null, "SIZE", true, 120, 0).first()
                db.documentDao().observeLibraryCount(true, null, "t", null, null, null).first()
            }
        }

        // Forty statements, each a window of 120 rows or a count, over 1,000 documents. The budget is one statement at 50 ms.
        assertTrue(nanos / 1_000_000 < 40 * 50, "forty library statements took ${nanos / 1_000_000} ms")
    }
}
