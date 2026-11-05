// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.trash

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.core.domain.work.Workers
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Purges trash entries whose 30-day retention has passed (FR-LIB-006): documents, and since Milestone R (D3) every other
 * thing in the generic Trash, through its kind's handler.
 *
 * ## Why the actions arrive through a constructor
 *
 * This class used to read them from a static `TrashWorkerFactory`, because WorkManager builds a worker by
 * reflection and a three-argument constructor cannot be found — the failure was not at build time but a
 * `NoSuchMethodException` logged when the job first ran, on a screen the user had to reach to see.
 *
 * The constraint was real; the conclusion was not. `WorkerRegistry` in `core:domain` now supplies the
 * factory, so WorkManager asks the app for the worker instead of the worker reaching for a global, and
 * **this constructor's second parameter is the real one**. It is still not the constructor WorkManager
 * finds — the factory is what builds it — which is why `app/proguard-rules.pro` keeps worker names.
 */
class TrashPurgeWorker(
    context: Context,
    params: WorkerParameters,
    private val actions: DocumentActions,
    /**
     * The generic Trash (Milestone R D3): pages, rules, keys and the rest go after 30 days too, each through its kind's
     * handler. Null in a build without it, which purges documents alone, as before.
     */
    private val trash: TrashRepository? = null,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        purge(actions, trash)
        Result.success()
    } catch (cancelled: CancellationException) {
        // A cancelled run is not a failure to retry: the system stopped the work, so the cancellation goes up (library-organise #28).
        throw cancelled
    } catch (failure: Throwable) {
        // A failure that might be transient - a locked database, a file the OS has not released - is worth
        // retrying; a persistent one must not become an infinite retry loop that drains the user's battery.
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        private const val MAX_ATTEMPTS = 3
        const val UNIQUE_PERIODIC_NAME = "openscanner-trash-purge"
        const val UNIQUE_NOW_NAME = "openscanner-trash-purge-now"

        /**
         * How this worker joins the registry.
         *
         * Kept beside the worker rather than in the app's wiring so that adding a worker is one file. The
         * resolver returns null while [DocumentActions] is unavailable. The registry turns that into a retry
         * (WorkerRegistry), not a failure, so the purge runs once its dependency is ready, and nothing throws
         * in the meantime: a background schedule must not crash on a device nobody is looking at (A9c-023).
         */
        fun resolver(
            actions: () -> DocumentActions?,
            trash: () -> TrashRepository? = { null },
        ): WorkerResolver = WorkerResolver { context, params ->
            actions()?.let { ready -> TrashPurgeWorker(context, params, ready, trash()) }
        }

        /**
         * One purge: the documents whose 30 days have passed, then the generic items whose 30 days have passed. Both stores
         * run even when the first fails, so a document that cannot be removed does not keep a page in Trash forever; the
         * first failure is rethrown afterwards, so the worker still retries.
         *
         * @return how many things went, documents and items together.
         */
        suspend fun purge(actions: DocumentActions, trash: TrashRepository?, now: Instant = Clock.System.now()): Int {
            // A cancellation stops the purge at once, rather than being filed as a failure and the other store run past it.
            val documents = runCatching { actions.purgeExpired(now) }
                .onFailure { if (it is CancellationException) throw it }
            val items = runCatching { trash?.purgeExpiredItems(now) ?: 0 }
                .onFailure { if (it is CancellationException) throw it }
            documents.exceptionOrNull()?.let { throw it }
            items.exceptionOrNull()?.let { throw it }
            return documents.getOrDefault(0) + items.getOrDefault(0)
        }
    }
}

/**
 * Schedules the trash purge and runs it on demand.
 *
 * The periodic job is deliberately infrequent: the purge only exists so a deleted document does not
 * hold storage forever, and the user never waits for it.
 */
class TrashScheduler(
    private val context: Context,
) {
    /**
     * Initialises WorkManager on demand (ARD 12.5, 16).
     *
     * The manifest disables WorkManager's own startup initialiser, so a cold start that never needs
     * background work never constructs its internals. `Configuration.Provider` on the `Application`
     * supplies the factory, and this call is what makes that initialization happen — on demand rather
     * than at process start.
     *
     * `drain()` must have been called before this. If it has not, `Configuration.Provider` would build a
     * registry without this worker and the periodic job would enqueue work nothing can construct — which
     * is why the application registers its workers during `onCreate`, before any screen exists.
     */
    private fun ensureInitialised() {
        runCatching { WorkManager.getInstance(context) }
    }

    fun schedulePeriodic() {
        ensureInitialised()
        val request = PeriodicWorkRequestBuilder<TrashPurgeWorker>(1, TimeUnit.DAYS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            TrashPurgeWorker.UNIQUE_PERIODIC_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** Runs a purge now, e.g. right after the user empties the trash. */
    fun purgeNow() {
        ensureInitialised()
        val request = OneTimeWorkRequestBuilder<TrashPurgeWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            TrashPurgeWorker.UNIQUE_NOW_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
