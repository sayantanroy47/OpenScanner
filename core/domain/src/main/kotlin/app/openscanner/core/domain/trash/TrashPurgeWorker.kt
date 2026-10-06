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
import java.util.concurrent.TimeUnit

/**
 * Purges trash entries whose 30-day retention has passed (FR-LIB-006).
 *
 * The worker receives [DocumentActions] through its factory, which is set when WorkManager is
 * initialised on demand (ARD 9, 16: no startup content provider). Nothing in the app calls
 * WorkManager before the user actually deletes something.
 */
class TrashPurgeWorker(
    context: Context,
    params: WorkerParameters,
    private val actions: DocumentActions,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = runCatching {
        actions.purgeExpired()
        Result.success()
    }.getOrElse { throwable ->
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        private const val MAX_ATTEMPTS = 3
        const val UNIQUE_PERIODIC_NAME = "openscanner-trash-purge"
        const val UNIQUE_NOW_NAME = "openscanner-trash-purge-now"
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
    private val actions: DocumentActions,
) {
    /** Called once at startup; KEEP means re-launching the app never resets the schedule. */
    /**
     * Initialises WorkManager on demand (ARD 12.5).
     *
     * The manifest disables WorkManager's own startup initialiser, so a cold start that never needs
     * background work never pays for constructing its internals. `Configuration.Provider` on the
     * `Application` supplies the factory, and this call is what makes that legal.
     */
    fun ensureInitialised() {
        runCatching { androidx.work.WorkManager.getInstance(context) }
    }

    fun schedulePeriodic() {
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
        if (!TrashWorkerFactory.isReady) return
        val request = OneTimeWorkRequestBuilder<TrashPurgeWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            TrashPurgeWorker.UNIQUE_NOW_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}

/**
 * The bridge between the app's composition root and WorkManager.
 *
 * WorkManager builds a worker itself, so the worker's dependencies cannot come from a constructor
 * call the app makes. This factory is installed once with the real [DocumentActions], which keeps
 * `core:domain` free of any dependency on `app`.
 */
object TrashWorkerFactory {
    @Volatile
    private var actions: DocumentActions? = null

    val isReady: Boolean get() = actions != null

    fun install(actions: DocumentActions) {
        this.actions = actions
    }

    fun create(context: Context, params: WorkerParameters): TrashPurgeWorker {
        val installed = actions ?: error("TrashWorkerFactory.install must run before the worker")
        return TrashPurgeWorker(context, params, installed)
    }
}