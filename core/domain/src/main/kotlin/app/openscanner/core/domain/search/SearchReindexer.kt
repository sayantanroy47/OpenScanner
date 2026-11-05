// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.SearchDao
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Clock

/**
 * Builds the search index from the text already on disk (M1 1.10-05).
 *
 * The index is a derived view: every page's recognised text is in its own `ocr.json`, so the index can always be made
 * again, and this is what makes it so. It runs after an upgrade that replaced the index tables, and whenever a page has
 * text but no row (a crash between the file and the row, a restore from backup).
 *
 * **Resumable by construction.** [SearchDao.unindexed] returns only pages that have no row yet, in id order, from a
 * cursor; a row written is a page skipped on the next run, so stopping the work at any point and starting it again
 * continues rather than repeating.
 *
 * **A page with no text gets an empty row** (A9d-019). Without one it would be read again on every launch, because it would
 * still have no row. The empty row is removed by whoever writes the page's text next (`OcrStore` and the document repository
 * unindex a page before they index it again), so a re-read page is searchable again. The count of pages with text ignores
 * empty rows.
 */
class SearchReindexer(
    private val dao: SearchDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val readText: (String) -> String? = { path -> runCatching { File(path).readText() }.getOrNull() },
    /** Told each page's text as it is indexed, so the semantic index can chunk it (M6 6.4). Optional for word search alone. */
    private val onIndexed: suspend (pageId: String, documentId: String, text: String) -> Unit = { _, _, _ -> },
) {
    /** True when at least one page has recognised text that is not yet searchable. */
    suspend fun hasWork(): Boolean = withContext(dispatchers.io) { dao.unindexed(START, 1).isNotEmpty() }

    /**
     * Indexes every page that is missing, returning how many pages with text were added. A page with no text is given an empty row
     * and is not counted.
     *
     * @param onBatch called after each batch with the running total, so a worker can report progress and a test can stop
     *   the run part-way.
     */
    suspend fun run(onBatch: (indexed: Int) -> Unit = {}): Int = withContext(dispatchers.io) {
        var cursor = START
        var indexed = 0
        while (true) {
            val batch = dao.unindexed(cursor, BATCH)
            if (batch.isEmpty()) break
            batch.forEach { row ->
                // No file yet (or it cannot be read): the page is left for the next run, which may find it.
                val file = readText(row.resultPath) ?: return@forEach
                // A file that does not decode holds no text, as a blank page does; it is not read again on every launch. Blank text is
                // stored as nothing, so the count of pages with text can tell it apart.
                val read = OcrDocumentCodec.decode(file)?.let { OcrText.of(it) }.orEmpty()
                val text = if (read.isBlank()) "" else read
                // The pipeline can index this page between the read of the batch and this insert. The page is then indexed already, so the
                // clash is skipped for that row; without that, one clash stops the whole run and the worker retries it (library-organise #27).
                val added = try {
                    dao.addPage(row.pageId, row.documentId, text, row.title, now())
                    true
                } catch (clash: SQLiteConstraintException) {
                    false
                }
                if (added && text.isNotBlank()) {
                    onIndexed(row.pageId, row.documentId, text)
                    indexed++
                }
            }
            cursor = batch.last().pageId
            onBatch(indexed)
        }
        indexed
    }

    private companion object {
        /** Smaller than a page's worth of memory times the batch, large enough that the query cost is not the work. */
        const val BATCH = 50

        /** Sorts before every page id. */
        const val START = ""
    }
}

/** Runs [SearchReindexer] in the background so it survives the screen that was open when the app started. */
class SearchReindexWorker(
    context: Context,
    params: WorkerParameters,
    private val reindexer: SearchReindexer,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        reindexer.run()
        Result.success()
    } catch (cancelled: CancellationException) {
        // The system stopped this run. That is not a failure to retry, and swallowing it would report a stopped run as one.
        throw cancelled
    } catch (failed: Throwable) {
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        const val UNIQUE_NAME = "openscanner-search-reindex"
        private const val MAX_ATTEMPTS = 3

        fun resolver(reindexer: () -> SearchReindexer?): WorkerResolver = WorkerResolver { context, params ->
            reindexer()?.let { ready -> SearchReindexWorker(context, params, ready) }
        }
    }
}

/** Asks for the index to be built; one job at a time. */
class SearchReindexScheduler(private val context: Context) {
    fun enqueue() {
        val manager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        // KEEP: asking while a run is queued or going must not start a second one over the same rows.
        manager.enqueueUniqueWork(
            SearchReindexWorker.UNIQUE_NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SearchReindexWorker>().build(),
        )
    }
}
