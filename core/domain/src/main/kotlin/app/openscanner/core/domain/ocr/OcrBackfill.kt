// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.importing.PdfTextIndex
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.core.model.PageId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Reading the pages whose text is missing, old, or in the wrong language (M1 1.21-03).
 *
 * A page's text can be absent (the scan was made while text recognition was off, or the app was killed before it was read), or
 * made by an older engine (a new version reads better), or made in a language the person no longer uses (they added a language
 * pack, and the pages that were read as English can now be read as what they are). This finds those pages and reads them, one at
 * a time, in the background.
 *
 * **Resumable by construction.** The list of pages to read is a query, not a stored queue: a page read has current text and is no
 * longer in the list. Stopping at any point - the battery is low, the app is killed, the person turns the setting off - and
 * starting again simply asks the question again and carries on with what is left. Nothing is repeated, and nothing is lost.
 * A page a person has corrected is never in the list.
 */
class OcrBackfill(
    private val repository: DocumentRepository,
    private val ocr: OcrJob,
    private val dispatchers: AppDispatchers,
    /**
     * The imported PDFs with pages that have no text of their own (A9-D02, "OCR on charge"): read after the scans' pages, under the same
     * switch and the same charging rule, so a scanned PDF becomes searchable the way an old scan does. Null reads scans only.
     */
    private val pdfs: PdfTextIndex? = null,
    /**
     * The viewer's "a page on screen is waiting" signal (R4 FR1): before each page the reading gives way to it, for a bounded time, so
     * a PDF opened while pages are being read is drawn first. Only the start of the next page waits; what is read, and in what order,
     * is unchanged.
     */
    private val foreground: ForegroundRenders = ForegroundRenders.Shared,
    /** The longest the reading gives way before one page; a test shortens it. */
    private val giveWayMillis: Long = ForegroundRenders.MAX_GIVE_WAY_MILLIS,
) {
    /**
     * [shouldContinue], asked before each page, after first giving way to a page on screen that is waiting to be drawn. The wait ends
     * early when [shouldContinue] turns false, so a stop is never held up by it.
     */
    private fun givingWay(shouldContinue: () -> Boolean): () -> Boolean = {
        when {
            !shouldContinue() -> {
                false
            }

            // Asked once more only after a wait: a stop may have come while the reading waited.
            foreground.isWaiting -> {
                foreground.giveWay(giveWayMillis, stop = { !shouldContinue() })
                shouldContinue()
            }

            else -> {
                true
            }
        }
    }

    /** How many pages are waiting to be read, or 0 when this build has no recogniser or text recognition is switched off. */
    suspend fun pending(): Int {
        if (!ocr.isEnabled()) return 0
        val engine = ocr.engineVersion ?: return 0
        return repository.countPagesNeedingText(engine, ocr.languages()) + (pdfs?.pendingOcrPages() ?: 0)
    }

    /**
     * Reads the pages that need it, oldest id first, until none are left or [shouldContinue] says to stop.
     *
     * @param shouldContinue asked before each page: false stops cleanly after the page in hand (the worker's own stop, or a
     *   battery check). A page already started is finished, because half a read leaves nothing worth keeping.
     * @param onProgress called after each page with how many have been read in this run and how many were waiting when it began.
     * @return how many pages were read in this run.
     */
    suspend fun run(
        shouldContinue: () -> Boolean = { true },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(dispatchers.io) {
        val shouldContinue = givingWay(shouldContinue)
        // Switched off in Settings, nothing is read: the pages stay in the list for when it is switched on again.
        if (!ocr.isEnabled()) return@withContext 0
        val engine = ocr.engineVersion ?: return@withContext 0
        val languages = ocr.languages()
        val total = repository.countPagesNeedingText(engine, languages) + (pdfs?.pendingOcrPages() ?: 0)
        var done = 0
        var cursor = ""
        while (shouldContinue()) {
            val batch = repository.pagesNeedingText(cursor, engine, languages, BATCH)
            if (batch.isEmpty()) break
            for (id in batch) {
                if (!shouldContinue()) return@withContext done
                cursor = id.value
                val page = repository.page(id) ?: continue
                // A failure is this page's, not the run's: it keeps its place in the list for the next run (the cursor passes it
                // in this one), and the rest are read.
                if (ocr.recognize(page).isSuccess) {
                    done++
                    onProgress(done, total)
                }
            }
        }
        // Then the PDFs' pages without text: each is indexed as it is read, and taken off its document's list (A9-D02).
        if (shouldContinue()) {
            pdfs?.readPending(shouldContinue) {
                done++
                onProgress(done, total)
            }
        }
        done
    }

    /**
     * Reads only the pages of imported PDFs that came in without text (D3-015): a file the person just brought in is read now, as a
     * new scan is, and does not wait for the charger the way the catching up on old pages does. Returns how many pages were read.
     */
    suspend fun runFresh(
        shouldContinue: () -> Boolean = { true },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(dispatchers.io) {
        val shouldContinue = givingWay(shouldContinue)
        if (!ocr.isEnabled()) return@withContext 0
        val index = pdfs ?: return@withContext 0
        val total = index.pendingOcrPages()
        var done = 0
        index.readPending(shouldContinue) {
            done++
            onProgress(done, total)
        }
        done
    }

    private companion object {
        const val BATCH = 20
    }
}

/** Where a backfill stands, for a screen to say. */
data class BackfillStatus(val running: Boolean, val done: Int, val total: Int) {
    companion object {
        val Idle = BackfillStatus(running = false, done = 0, total = 0)
    }
}

/** Runs [OcrBackfill] as background work that survives the screen that asked for it. */
class OcrBackfillWorker(
    context: Context,
    params: WorkerParameters,
    private val backfill: OcrBackfill,
    /** True while the person wants background reading (Settings). Asked before each page, so turning it off takes effect now. */
    private val enabled: suspend () -> Boolean,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val fresh = inputData.getBoolean(KEY_FRESH, false)
        // The switch is for the catching up; a file just imported is read whenever text recognition is on, as a new scan is.
        if (!fresh && !enabled()) return Result.success()
        return try {
            val shouldContinue = { !isStopped }
            val onProgress: (Int, Int) -> Unit = { done, total -> setProgressAsync(progress(done, total)) }
            if (fresh) backfill.runFresh(shouldContinue, onProgress) else backfill.run(shouldContinue, onProgress)
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val UNIQUE_NAME = "openscanner-ocr-backfill"

        /** The prompt reading of a just-imported PDF's pages without text (D3-015), apart from the catching up so neither replaces the other. */
        const val FRESH_NAME = "openscanner-ocr-fresh"

        /** Input: true for the prompt reading of imported pages ([OcrBackfill.runFresh]), absent for the catching up. */
        const val KEY_FRESH = "fresh"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val MAX_ATTEMPTS = 3

        fun progress(done: Int, total: Int): Data = Data.Builder()
            .putInt(KEY_DONE, done)
            .putInt(KEY_TOTAL, total)
            // The same count under the ledger's keys, so the work chip shows a real number (Milestone R, P2).
            .putInt(WorkTags.KEY_DONE, done)
            .putInt(WorkTags.KEY_TOTAL, total)
            .build()

        fun resolver(backfill: () -> OcrBackfill?, enabled: suspend () -> Boolean): WorkerResolver =
            WorkerResolver { context, params ->
                backfill()?.let { ready -> OcrBackfillWorker(context, params, ready, enabled) }
            }
    }
}

/**
 * Asking for the backfill, and watching it (M1 1.21-03).
 *
 * The work asks the system to run it **when the battery is not low** and, being a long job over many pages, to be retried with a
 * back-off if it fails; one job runs at a time (asking again replaces the one that is queued or going, so a new language or
 * charging rule takes effect), and it is asked for at app start, when a language pack is installed, and when the languages change.
 */
class OcrBackfillScheduler(private val context: Context) {
    /** Queues the reading; [whileCharging] holds it until the phone is charging (the setting's default). */
    fun enqueue(whileCharging: Boolean = true) {
        val manager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(whileCharging)
            .build()
        val request = OneTimeWorkRequestBuilder<OcrBackfillWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            // The work chip's job for reading text (Milestone R, P2).
            .addTag(WorkTags.kindTag(WorkKind.READING_TEXT))
            .build()
        // REPLACE, so a new ask takes effect. A run reads its languages once, when it starts, and KEEP would drop a language pack
        // installed while a run is going until the next app start. The run is resumable (its pages are a query), so one replaced
        // part-way starts again where it stopped.
        manager.enqueueUniqueWork(OcrBackfillWorker.UNIQUE_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Queues the prompt reading of imported PDF pages that have no text (D3-015). No charging rule: only re-reading old pages waits
     * for the charger. It still waits while the battery is low. KEEP would miss a file imported while a run is going, so a new ask
     * replaces the run; the run is resumable, and the replacement carries on where it stopped.
     */
    fun enqueueFresh() {
        val manager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        val request = OneTimeWorkRequestBuilder<OcrBackfillWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInputData(Data.Builder().putBoolean(OcrBackfillWorker.KEY_FRESH, true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_MINUTES, TimeUnit.MINUTES)
            .addTag(WorkTags.kindTag(WorkKind.READING_TEXT))
            .build()
        manager.enqueueUniqueWork(OcrBackfillWorker.FRESH_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Stops the work now (the setting was turned off); the pages stay as they are and the next run starts where this one stopped.
     */
    fun cancel() {
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(OcrBackfillWorker.UNIQUE_NAME) }
    }

    /** The backfill's state as it changes: running with how far it is, or idle. */
    fun status(): Flow<BackfillStatus> {
        val manager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return flowOf(BackfillStatus.Idle)
        return manager.getWorkInfosForUniqueWorkFlow(OcrBackfillWorker.UNIQUE_NAME).map { infos ->
            val active = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
            if (active == null) {
                BackfillStatus.Idle
            } else {
                BackfillStatus(
                    running = true,
                    done = active.progress.getInt(OcrBackfillWorker.KEY_DONE, 0),
                    total = active.progress.getInt(OcrBackfillWorker.KEY_TOTAL, 0),
                )
            }
        }
    }

    private companion object {
        const val BACKOFF_MINUTES = 5L
    }
}
