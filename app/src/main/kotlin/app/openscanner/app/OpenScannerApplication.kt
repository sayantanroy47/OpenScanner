package app.openscanner.app

import android.app.Application
import kotlinx.coroutines.launch

/**
 * The application object.
 *
 * It does three things and nothing else (ARD §16: nothing heavy in `onCreate`): it creates the
 * dependency graph, it enables StrictMode in debug, and it primes the flag cache. No eager work, no
 * content-provider initializers except the profile installer.
 */
class OpenScannerApplication : Application() {
    /**
     * The graph, created on first use. Every accessor runs on the main thread during activity
     * creation, so the cost is one-time and tiny.
     */
    val graph: AppGraph by lazy { createAppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        app.openscanner.core.flags.BuildFlags.init(this)
        if (app.openscanner.core.flags.BuildFlags.isDebug) enableStrictMode()
        // Flags are read on hot paths (camera analysis, filter switching) where a suspending
        // DataStore read is not an option, so the cache is primed once at startup.
        graph.applicationScope.launch { (graph.flagStore as? AppFlagStore)?.prime() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Engine sessions release their native resources here (ARD §9, §12.5).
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
 * A registry of engine sessions that must be released under memory pressure (ARD §9, §12.5).
 *
 * An engine registers a release callback when it opens a session; the application calls them all on
 * `onTrimMemory`. It is a plain object so an engine module can join without depending on `app`.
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
