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
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.core.domain.work.Workers
import java.util.concurrent.TimeUnit

/**
 * Purges trash entries whose 30-day retention has passed (FR-LIB-006).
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
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runCatching {
        actions.purgeExpired()
        Result.success()
    }.getOrElse {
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
         * resolver returns null while [DocumentActions] is unavailable, and null means "cannot build yet"
         * — WorkManager will not run the work, which is the correct answer for a purge that has nothing to
         * read yet. The alternative, throwing, would crash a background schedule on a device nobody is
         * looking at.
         */
        fun resolver(actions: () -> DocumentActions?): WorkerResolver = WorkerResolver { context, params ->
            actions()?.let { ready -> TrashPurgeWorker(context, params, ready) }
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
