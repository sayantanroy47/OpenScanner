// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import app.openscanner.core.common.EngineMemory
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkerRegistry
import app.openscanner.core.flags.BuildFlags
import app.openscanner.feature.applock.impl.observeProcessLifecycle
import app.openscanner.feature.automation.impl.AutomationHost
import app.openscanner.feature.automation.impl.AutomationService
import app.openscanner.feature.provider.impl.LibraryProviderHost
import app.openscanner.feature.provider.impl.LibraryReadService
import app.openscanner.feature.sendto.api.RecentShareControl
import app.openscanner.feature.sendto.impl.RecentShareHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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
class OpenScannerApplication : Application(), Configuration.Provider, AutomationHost, LibraryProviderHost, RecentShareHost {
    /**
     * The composition root, created on first use. Every accessor is reached from the main thread
     * during activity creation, so the cost is one-time and tiny.
     */
    val container: AppContainer by lazy { AppContainer(this) }

    /**
     * The dependency graph, built once per process on first use (1.1-19).
     *
     * **One instance, and that is a correctness requirement rather than an optimisation.** The graph holds
     * `@SingleIn(AppScope::class)` bindings — the navigator, the repositories, the capture state — so two
     * graphs would mean two of each: two navigators with one attached back stack, two views of the file
     * store. `LibraryEntries` would install against one and the shell would attach the other.
     *
     * Lazy, per ADR-0008: the graph is created when something first needs it, which keeps its cost off the
     * cold-start path (NFR-PERF-001).
     */
    val graph: AppGraph by lazy { createAppGraph(container).also(::startSendTo) }

    /**
     * Starts the send work that must run whenever the graph exists (phase 2.4): sends that had not finished are resumed, and
     * auto-export starts watching the library. It runs with the graph rather than at process start, so a process that never
     * reaches a screen still never builds a graph (ADR-0008). Both steps are idempotent.
     */
    private fun startSendTo(graph: AppGraph) {
        container.applicationScope.launch {
            // Held deletes an earlier process left in their undo window complete now (Milestone R D4).
            runCatching { graph.pendingDeletesAccessor.settle() }
            runCatching { graph.sendQueueAccessor.resumeUnfinished() }
            runCatching { graph.autoExportAccessor.start(container.applicationScope) }
            // The library in the system's search (M7 7.5, FR-INT-006) is started by MainActivity once the first screen is drawn, not here:
            // building its index on every process start would sit on the cold-start path.
            // The organisation's "email to myself" address, when the person has set none of their own (M7 7.6, FR-INT-004).
            runCatching {
                container.enterprisePolicy.value.defaultEmailRecipient?.let { address ->
                    graph.sendToSettingsAccessor.update { if (it.emailSelfAddress.isBlank()) it.copy(emailSelfAddress = address) else it }
                }
            }
        }
    }

    /** The automation API's receivers and scan activity reach the app through this (M7 7.5). */
    override val automationService: AutomationService get() = graph.automationService

    /** The chooser's report reaches the recent share targets through this (R.9). */
    override val recentShares: RecentShareControl get() = graph.recentShares

    /** The Files app's provider reads the library through this (M7 7.5, FR-INT-003). */
    override val libraryReadService: LibraryReadService get() = graph.libraryReadService

    /**
     * The graph, or null when it cannot be built yet.
     *
     * For [app.openscanner.core.domain.work.WorkerRegistry]'s resolvers, which run while WorkManager is
     * constructing a worker — possibly before the app has finished starting, after a reboot or in a process
     * the user never opened. Null means "cannot build yet", and WorkManager then does not run the work,
     * which is the right answer for a purge with nothing to read.
     *
     * Swallowing the failure is deliberate here and only here: a worker waking in a half-started process
     * must not crash the process it just woke in. Nothing else in the app should take this shape — the
     * screens want a graph that works, and a silent null there would be a blank screen.
     */
    fun graphOrNull(): AppGraph? = runCatching { graph }.getOrNull()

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
        // The PDF parser runs in its own isolated process (FR-SEC-013), and that process runs this class too. It holds none of the
        // app's data, so it skips everything below: the graph, the crash reporter, the app lock and the flags stay in the app.
        if (app.openscanner.engine.pdf.isolated.PdfParseProcess.isWorkerProcess(currentProcessName()) || isIsolatedProcess()) return
        // A restore the person confirmed is swapped into place before anything opens the database (M7 7.3, FR-SND-013).
        app.openscanner.feature.backup.impl.PendingRestore.applyIfAny(this)
        app.openscanner.core.flags.BuildFlags.init(this)
        app.openscanner.core.common.OsLog.i("App", "started ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        // A crash leaves a scrubbed report on the phone only if the person turned that on (M1 1.25-03); nothing is ever sent.
        installCrashReporter()
        // The platform's own answer about the network, rather than an assumption. Every flavour holds
        // INTERNET for consented language-pack downloads (see the manifest), so the privacy screen reads
        // the grant instead of trusting a flavour name, and says which situation the user is in.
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
        // A restored library that opens is kept, and the one it replaced is forgotten (M7 7.3).
        container.applicationScope.launch {
            runCatching {
                app.openscanner.feature.backup.impl.PendingRestore.confirmStarted(this@OpenScannerApplication) { container.database }
            }
        }
        // The app lock follows the whole process going to the background and coming back (FR-SEC-004).
        container.appLockController.observeProcessLifecycle()
        // The graph is the largest cost of the first frame, and the shell would otherwise build it on the main thread while composing.
        // Building it here on a worker starts that work a frame earlier; the lazy property is synchronised, so a shell that asks while
        // the build is still running waits for the same instance rather than making a second one.
        // The time-zone rules are loaded first: the first ZoneId.systemDefault() in a process reads ICU's zone data, and the 2026-10-31
        // cold-start ANR caught the main thread doing exactly that inside a graph constructor (D3-001). Warm here, it is a cache hit there.
        container.applicationScope.launch(Dispatchers.Default) {
            runCatching { java.time.ZoneId.systemDefault() }
            // The public-suffix list is read by the first link or web import; read here, it is never read on the main thread (R14a-020).
            runCatching { app.openscanner.core.common.PublicSuffixes.isBundled }
            runCatching { graph }
        }
        // A consent page hands the person back here when it is done, and the connection is finished the next time the app comes
        // to the front (FR-SND-006, FR-SND-009). Off the main thread, because the graph may have to be built first; a destination
        // that fails stays unconnected rather than failing the start.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event != Lifecycle.Event.ON_START) return@LifecycleEventObserver
                container.applicationScope.launch(Dispatchers.IO) {
                    val destinations = graphOrNull()?.uploadDestinationsAccessor ?: return@launch
                    for (destination in destinations) {
                        try {
                            destination.finishConnect()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            OsLog.w("App", "a connection was not finished: ${failure.javaClass.simpleName}")
                        }
                    }
                }
            },
        )
    }

    /** True in any isolated process: it can reach no storage, so none of the app's startup can run there (API 28+). */
    private fun isIsolatedProcess(): Boolean =
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P && android.os.Process.isIsolated()

    /**
     * The name of the process this object runs in. `getProcessName()` is API 28; below that the name is the start of the kernel's command
     * line, which the process name prefixes.
     */
    private fun currentProcessName(): String? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            runCatching {
                java.io.File("/proc/self/cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)
            }.getOrNull()
        }

    private fun installCrashReporter() {
        val reporter = app.openscanner.core.common.CrashReporter(
            directory = app.openscanner.core.common.CrashReporter.directoryOf(this),
            consent = { app.openscanner.core.common.CrashConsent.isOn(this) },
            describe = {
                listOf(
                    "App: OpenScanner ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.BUILD_TYPE}",
                    "Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
                    "Phone: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                    "Tier: ${app.openscanner.core.common.DeviceTierDetector.detect(this)}",
                )
            },
        )
        reporter.install()
        // Native crashes and ANRs never reach the handler; Android says afterwards how the last process ended. Off the main
        // thread, because an ANR's trace is a file to read, and the consent is a preferences read that the first start pays for.
        Thread({
            val consent = app.openscanner.core.common.CrashConsent.isOn(this)
            app.openscanner.core.common.ExitReports.collect(this, reporter, consent)
        }, "exit-reports").start()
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
        // Engine sessions release their native resources here (ARD 9, 12.5). The registry lives in
        // `core:common` rather than here, because an engine module cannot depend on `app` — see
        // `EngineMemory`'s KDoc for why the version in this file could never be registered with.
        // The release waits for an inference that is still running, so it runs on a worker: the main thread must not wait on a model.
        kotlin.concurrent.thread(name = "engine-trim", isDaemon = true) { EngineMemory.onTrimMemory(level) }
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
