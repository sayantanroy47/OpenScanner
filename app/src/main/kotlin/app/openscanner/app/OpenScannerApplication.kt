// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import androidx.work.Configuration
import app.openscanner.core.domain.work.WorkerRegistry
import app.openscanner.core.flags.BuildFlags

/**
 * The application object.
 *
 * It does four things and nothing else (ARD 16: nothing heavy in onCreate): it creates the composition
 * root, it registers the workers, it enables StrictMode in debug, and it primes the flag cache. No eager
 * work, no content-provider initializers except the profile installer.
 *
 * It implements [Configuration.Provider] because WorkManager's own startup initialiser is disabled in the
 * manifest (ARD 12.5): the app supplies the configuration when WorkManager is first *needed*, which is why
 * a cold start that runs no background work never constructs WorkManager at all.
 */
class OpenScannerApplication : Application(), Configuration.Provider {
    /**
     * The composition root, created on first use. Every accessor is reached from the main thread
     * during activity creation, so the cost is one-time and tiny.
     */
    val container: AppContainer by lazy { AppContainer(this) }

    /**
     * WorkManager's configuration, with a factory that can build the app's workers.
     *
     * Built from a snapshot taken at the time it is first asked for, which is **after** `onCreate`
     * registered everything: nothing calls `WorkManager.getInstance` before a screen needs work done, and
     * no screen exists during `onCreate`. Asserted in debug by [assertWorkersRegistered], because the
     * failure mode of getting this order wrong is a worker that silently never runs.
     */
    override val workManagerConfiguration: Configuration
        get() {
            val registry = container.workerRegistry
            if (BuildFlags.isDebug) assertWorkersRegistered(registry)
            return Configuration.Builder()
                .setWorkerFactory(registry)
                .setMinimumLoggingLevel(if (BuildFlags.isDebug) android.util.Log.DEBUG else android.util.Log.WARN)
                .build()
        }

    override fun onCreate() {
        super.onCreate()
        app.openscanner.core.flags.BuildFlags.init(this)
        // The platform's own answer about the network, rather than an assumption: the `foss` flavour
        // declares no INTERNET permission, so a request in it fails in the platform and the privacy
        // screen can say which situation the user is in.
        app.openscanner.core.security.EgressPermissions.init(
            declaresInternet = packageManager.checkPermission(
                android.Manifest.permission.INTERNET,
                packageName,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
        // Workers register before anything can reach WorkManager. `container` is created here rather than
        // lazily on first screen because its worker registration is a startup obligation, not a screen's.
        container
        if (app.openscanner.core.flags.BuildFlags.isDebug) enableStrictMode()
        container.prime()
    }

    /**
     * Fails loudly in debug when the registry is empty.
     *
     * An empty registry means WorkManager cannot build any of the app's workers, and its response is not an
     * exception — it logs and drops the work. On a release build that is a background job that quietly
     * never happens, so the check runs in debug where somebody will see it.
     */
    private fun assertWorkersRegistered(registry: app.openscanner.core.domain.work.WorkerRegistry) {
        check(registry.knownWorkerNames.isNotEmpty()) {
            "No workers registered. OpenScannerApplication.workManagerConfiguration built an empty " +
                "factory, so every enqueued job would be dropped without an error. " +
                "Registration must happen in AppContainer's init, before onCreate finishes."
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Engine sessions release their native resources here (ARD 9, 12.5).
        EngineSessions.onTrimMemory(level)
    }

    private fun enableStrictMode() {
        android.os.StrictMode.setThreadPolicy(
            android.os.StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build(),
        )
        android.os.StrictMode.setVmPolicy(
            android.os.StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectActivityLeaks()
                .penaltyLog()
                .build(),
        )
    }
}

/**
 * A registry of engine sessions that must be released under memory pressure (ARD 9, 12.5).
 *
 * An engine registers a release callback when it opens a session; the application calls them all on
 * onTrimMemory. It is a plain object so an engine module can join without depending on app.
 */
object EngineSessions {
    private val releasers = mutableListOf<(Int) -> Unit>()

    fun register(release: (Int) -> Unit) {
        synchronized(releasers) { releasers += release }
    }

    fun onTrimMemory(level: Int) {
        val snapshot = synchronized(releasers) { releasers.toList() }
        snapshot.forEach { releaser -> runCatching { releaser(level) } }
    }
}
