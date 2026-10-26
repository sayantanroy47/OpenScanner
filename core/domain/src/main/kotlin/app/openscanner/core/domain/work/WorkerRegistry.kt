// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.work

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import app.openscanner.core.common.OsLog

/**
 * Builds one worker, with whatever the app has that the worker needs.
 *
 * Returns null when the dependency is not ready yet. That is a real answer rather than a failure: a worker
 * can be woken by the system before the application has finished starting, and "cannot run yet" is
 * different from "ran and failed".
 */
fun interface WorkerResolver {
    fun create(context: Context, params: WorkerParameters): ListenableWorker?
}

/**
 * The registry that lets a worker be constructed with dependencies (ARD-0008).
 *
 * ## Why this exists instead of a static holder
 *
 * WorkManager constructs a worker itself, from the class name in its own database, so a worker's
 * dependencies cannot arrive through a constructor the app calls. The previous answer was
 * `TrashWorkerFactory`, a mutable `object` with `install(actions)` and `actionsOrNull()`: a global that
 * anything could overwrite, holding one specific dependency for one specific worker. Every new worker
 * would have added another field to it, and `core:domain` would have ended up knowing the concrete
 * dependency of every worker in the app.
 *
 * This keeps the same constraint — `core:domain` must not depend on `app` — but inverts the direction:
 * **`app` knows the workers, `core:domain` knows only how to look one up.** A feature module can register
 * its own worker without this module being edited, which is the same "add, don't edit" property
 * `EntryInstaller` and `SettingsSection` give the shell (ADR-0014).
 *
 * ## Why the name is the key, and why that is safe
 *
 * `workerClassName` is the persisted key, so the map is keyed by the name WorkManager will ask for. The
 * consequence is that **renaming a worker class is a data migration**: queued work in the user's database
 * refers to the old name, and it can never be built again. `app/proguard-rules.pro` keeps worker class
 * names for the same reason, and the two are one decision rather than two.
 */
class WorkerRegistry(
    private val resolvers: Map<String, WorkerResolver>,
) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? {
        // A name nothing registered is not this registry's to build: WorkManager reports it as it always has.
        val resolver = resolvers[workerClassName] ?: return null
        val name = workerClassName.substringAfterLast('.')
        // What ran, for the diagnostics log (M1 1.25-02): the worker's name, never what it was working on.
        resolver.create(appContext, workerParameters)?.let { worker ->
            OsLog.i("Work", "start $name")
            return worker
        }
        // A registered worker whose dependency is not ready yet is retried, not failed. Returning null would hand the job to WorkManager's
        // (Context, WorkerParameters) constructor, which these workers do not have, and the job would fail for good.
        OsLog.i("Work", "retry $name until its dependency is ready")
        return NotReadyWorker(appContext, workerParameters)
    }

    /** Every name this registry can build; for a test that asserts the app's workers are all wired. */
    val knownWorkerNames: Set<String> get() = resolvers.keys

    /**
     * Stands in for a worker whose dependency is not ready: it reports a retry, so the work runs once the app is ready. Public,
     * because WorkManager builds a worker by its class name if this one is ever persisted.
     */
    class NotReadyWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result = Result.retry()
    }

    companion object {
        /**
         * Builds a registry from a list of `(class, resolver)` pairs.
         *
         * Keys are qualified class names, because that is exactly what WorkManager passes to
         * [createWorker] — a simple name would compile and then never match.
         */
        fun of(vararg entries: Pair<Class<out ListenableWorker>, WorkerResolver>): WorkerRegistry =
            WorkerRegistry(entries.associate { (type, resolver) -> type.name to resolver })
    }
}

/**
 * The one place a module can contribute a worker, drained by the application at startup.
 *
 * The same shape as the other extension points (ADR-0008): a module calls [register] and does not need to
 * know who collects it. The application drains this exactly once, in `onCreate`, **before** anything can
 * touch WorkManager — which is guaranteed here because the first `WorkManager.getInstance` call is what
 * triggers `Configuration.Provider`, and that only happens once the app asks for work.
 *
 * Registrations are additive and must happen on the main thread before that first call. Doing it later
 * would be a race, which is why the collector takes a snapshot rather than the registry reading a live map.
 */
object Workers {
    private val resolvers = mutableMapOf<String, WorkerResolver>()

    /** Contributes a worker. Called from a module's wiring, never from a worker itself. */
    fun register(type: Class<out ListenableWorker>, resolver: WorkerResolver) {
        synchronized(resolvers) { resolvers[type.name] = resolver }
    }

    /**
     * A registry of everything registered so far.
     *
     * **Idempotent, deliberately.** An earlier version cleared the staging map after building the registry,
     * which would have made a second call return an empty one — and a second call is not hypothetical:
     * `Configuration.Provider` is consulted per process, and WorkManager supports running work in a
     * separate process where the application starts again. An empty registry there means silently
     * unbuildable work, which is exactly the class of failure this whole task exists to remove.
     *
     * Additive, and every registration must be complete before the first `WorkManager.getInstance` call.
     * The snapshot is taken under the lock so a registration landing mid-drain cannot produce a half-built
     * map.
     */
    fun drain(): WorkerRegistry = synchronized(resolvers) { WorkerRegistry(resolvers.toMap()) }

    /** The names registered so far. For the app's startup assertion and for tests. */
    val registeredNames: Set<String> get() = synchronized(resolvers) { resolvers.keys.toSet() }
}
